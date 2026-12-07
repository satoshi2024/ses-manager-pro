#!/usr/bin/env bash
# delivery/push-image.sh の試験（ENT-AWS-P8）。PATH の先頭に置いた偽の aws（ECR の決まりを真似る）で動かす。AWS・docker・network は使わない。
#   bash scripts/release/push-image-test.sh
set -euo pipefail
export LC_ALL=C

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
account=123456789012
region=ap-northeast-1
registry=ses-prod-registry

# ---- 偽の aws。$FAKE に状態（blob・image・呼出しの記録）を持つ
mkdir -p "$work/bin"
cat > "$work/bin/aws" << 'FAKE_AWS'
#!/usr/bin/env bash
set -euo pipefail
if [ "${1:-}" = --version ]; then
  printf '%s\n' "${FAKE_VERSION:-aws-cli/2.17.9 Python/3.11.8 Linux/6.1 exe/x86_64}"
  exit 0
fi
service="$1" operation="$2"
shift 2
declare -A option
layers=()
while [ $# -gt 0 ]; do
  case "$1" in
    --layer-digests)
      shift
      while [ $# -gt 0 ] && [[ "$1" != --* ]]; do layers+=("$1"); shift; done
      ;;
    *) option["$1"]="$2"; shift 2 ;;
  esac
done
repository="${option[--repository-name]:-${option[--repository-names]:-}}"
error() {
  # 本物の error の文には、鍵や token が混じることがある
  printf '\nAn error occurred (%s) when calling the %s operation: AWS_SECRET_ACCESS_KEY=SECRET-VALUE-1 AKIAABCDEFGHIJKLMNOP token=SECRET-VALUE-2\n' "$1" "$operation" >&2
  exit 254
}
printf '%s %s %s\n' "$operation" "${repository:--}" "${option[--part-first-byte]:-}${option[--part-last-byte]:+-${option[--part-last-byte]}}" >> "$FAKE/calls.txt"
[ "${option[--region]}" = "$FAKE_REGION" ] || { echo 'Could not connect to the endpoint URL: "https://x"' >&2; exit 255; }
[ "${option[--output]}" = text ] || exit 252
# FAKE_FAIL="<操作>:<何回目>:<error の種類>"
if [ -n "${FAKE_FAIL:-}" ] && [ "${FAKE_FAIL%%:*}" = "$operation" ]; then
  rest="${FAKE_FAIL#*:}"
  if [ "$(grep -c "^$operation " "$FAKE/calls.txt")" = "${rest%%:*}" ]; then
    case "${rest#*:}" in
      credentials) echo 'Unable to locate credentials. SECRET-VALUE-1' >&2; exit 253 ;;
      network) echo 'Could not connect to the endpoint URL: "https://api.ecr/?token=SECRET-VALUE-2"' >&2; exit 255 ;;
      odd) echo 'SECRET-VALUE-1 something odd' >&2; exit 1 ;;
      *) error "${rest#*:}" ;;
    esac
  fi
fi
line() {
  # Windows の AWS CLI は CRLF で出す
  printf '%s\r\n' "$1"
}
if [ "$service" = sts ]; then line "$FAKE_ACCOUNT"; exit 0; fi
[ "${option[--registry-id]}" = "$FAKE_ACCOUNT" ] || error AccessDeniedException
[ -d "$FAKE/repositories/$repository" ] || error RepositoryNotFoundException
blobs="$FAKE/repositories/$repository/blobs"
tags="$FAKE/repositories/$repository/tags"
case "$operation" in
  describe-repositories)
    line "${FAKE_URI:-$FAKE_ACCOUNT.dkr.ecr.$FAKE_REGION.amazonaws.com/$repository}	$(cat "$FAKE/repositories/$repository/mutability")"
    ;;
  batch-get-image)
    tag="${option[--image-ids]#imageTag=}"
    found=None
    [ ! -f "$tags/$tag" ] || found="$(cat "$tags/$tag")"
    if [[ "${option[--query]}" == *failures* ]]; then
      if [ "$found" = None ]; then line "None	ImageNotFound"; else line "$found	None"; fi
    else
      line "${FAKE_FINAL_DIGEST:-$found}"
    fi
    ;;
  batch-check-layer-availability)
    for digest in "${layers[@]}"; do
      if [ -f "$blobs/${digest#sha256:}" ]; then line "$digest	AVAILABLE"; else line "$digest	UNAVAILABLE"; fi
    done
    ;;
  initiate-layer-upload)
    : > "$FAKE/upload.bin"
    line "upload-$RANDOM-abc	${FAKE_PART_SIZE:-20971520}"
    ;;
  upload-layer-part)
    [ "${option[--layer-part-blob]}" = fileb://part.bin ] || error InvalidLayerPartException
    size="$(wc -c < part.bin | tr -d ' ')"
    received="$(wc -c < "$FAKE/upload.bin" | tr -d ' ')"
    # ECR の決まり: 続きの byte から、20 MiB まで
    [ "${option[--part-first-byte]}" = "$received" ] || error InvalidLayerPartException
    [ $((option[--part-last-byte] - option[--part-first-byte] + 1)) = "$size" ] || error InvalidLayerPartException
    [ "$size" -le 20971520 ] || error InvalidLayerPartException
    cat part.bin >> "$FAKE/upload.bin"
    printf '%s\n' "$size" >> "$FAKE/parts.txt"
    line "${FAKE_LAST_BYTE:-${option[--part-last-byte]}}"
    ;;
  complete-layer-upload)
    # 最後のほかの部分は 5 MiB 以上
    if [ -f "$FAKE/parts.txt" ] && head -n -1 "$FAKE/parts.txt" | awk '$1 < 5242880 { bad = 1 } END { exit !bad }'; then error LayerPartTooSmallException; fi
    mv "$FAKE/parts.txt" "$FAKE/last-parts.txt"
    actual="$(sha256sum < "$FAKE/upload.bin" | cut -d' ' -f1)"
    [ "sha256:$actual" = "${layers[0]}" ] || error InvalidLayerException
    cp "$FAKE/upload.bin" "$blobs/$actual"
    [ "${FAKE_ALREADY:-}" != yes ] || error LayerAlreadyExistsException
    line "${layers[0]}"
    ;;
  put-image)
    [ "${option[--image-manifest]}" = "file://manifest-${repository##*/}.json" ] || error InvalidParameterException
    [ "${option[--image-manifest-media-type]}" = application/vnd.oci.image.manifest.v1+json ] || error InvalidParameterException
    manifest="manifest-${repository##*/}.json"
    actual="sha256:$(sha256sum < "$manifest" | cut -d' ' -f1)"
    [ "$actual" = "${option[--image-digest]}" ] || error ImageDigestDoesNotMatchException
    grep -oE '"digest": *"sha256:[0-9a-f]{64}"' "$manifest" | grep -oE '[0-9a-f]{64}' | while read -r hex; do
      [ -f "$blobs/$hex" ] || exit 9
    done || error LayersNotFoundException
    [ ! -f "$tags/${option[--image-tag]}" ] || error ImageTagAlreadyExistsException
    printf '%s' "$actual" > "$tags/${option[--image-tag]}"
    cp "$manifest" "$FAKE/repositories/$repository/manifest.json"
    line "${FAKE_PUT_DIGEST:-$actual}"
    ;;
  *) exit 252 ;;
esac
FAKE_AWS
chmod +x "$work/bin/aws"

# ---- 納品物の一式（image 3 つ。app だけ 45 MiB の層を持つ）。directory の名前に空白を入れる
package="$work/delivery dir/package"
mkdir -p "$package/images"
cp "$here/delivery/push-image.sh" "$package/push-image.sh"
tag=v2026.12.1-0123456789ab
put_blob() {
  local hex
  hex="$(sha256sum < "$1" | cut -d' ' -f1)"
  mkdir -p "$2/blobs/sha256"
  cp "$1" "$2/blobs/sha256/$hex"
  printf '{"mediaType":"%s","digest":"sha256:%s","size":%s}' "$3" "$hex" "$(wc -c < "$1" | tr -d ' ')"
}
make_image() {
  local name="$1" layer_size="$2" layout="$work/layout-$1" config layers manifest hex
  mkdir -p "$layout"
  printf '{"architecture":"amd64","os":"linux","config":{},"name":"%s"}' "$name" > "$work/blob"
  config="$(put_blob "$work/blob" "$layout" application/vnd.oci.image.config.v1+json)"
  printf 'base layer of %s' "$name" > "$work/blob"
  layers="$(put_blob "$work/blob" "$layout" application/vnd.oci.image.layer.v1.tar+gzip)"
  { printf 'layer of %s' "$name"; head -c "$layer_size" /dev/zero; } > "$work/blob"
  layers="$layers,$(put_blob "$work/blob" "$layout" application/vnd.oci.image.layer.v1.tar+gzip)"
  manifest='application/vnd.oci.image.manifest.v1+json'
  # buildx と同じく、改行と空白のある JSON で、末尾に改行が無い
  printf '{\n  "schemaVersion": 2,\n  "mediaType": "%s",\n  "config": %s,\n  "layers": [%s]\n}' "$manifest" "$config" "$layers" > "$work/blob"
  hex="$(sha256sum < "$work/blob" | cut -d' ' -f1)"
  put_blob "$work/blob" "$layout" "$manifest" > "$work/descriptor"
  printf '{"imageLayoutVersion":"1.0.0"}' > "$layout/oci-layout"
  printf '{"schemaVersion":2,"manifests":[%s]}' "$(cat "$work/descriptor")" > "$layout/index.json"
  (cd "$layout" && tar -cf - blobs index.json oci-layout) > "$package/images/$name.oci.tar"
  printf '%s\timages/%s.oci.tar\tsha256:%s\t%s\t%s\t%s\n' "$name" "$name" "$hex" "$manifest" "$(wc -c < "$package/images/$name.oci.tar" | tr -d ' ')" "$tag" >> "$package/images/images.txt"
}
make_image app $((45 * 1024 * 1024))
make_image migrator 1000
make_image clamav 2000
# 正式の納品物（署名あり）。署名の中身は verify-delivery.sh が確かめるので、ここでは file があることだけを使う
printf '{\n  "product": "ses-manager-pro",\n  "version": "v2026.12.1",\n  "trial": false,\n  "images": []\n}\n' > "$package/release-manifest.json"
head -c 64 /dev/zero > "$package/SHA256SUMS.sig"
sums() {
  (cd "$package" && sha256sum images/app.oci.tar images/clamav.oci.tar images/images.txt images/migrator.oci.tar push-image.sh release-manifest.json | sed 's/ \*/  /') > "$package/SHA256SUMS"
}
sums
digest_of() {
  awk -F'\t' -v name="$1" '$1 == name { print $3 }' "$package/images/images.txt"
}

export FAKE="$work/fake" FAKE_ACCOUNT="$account" FAKE_REGION="$region" TMPDIR="$work/tmp"
reset() {
  local name
  rm -rf "$FAKE" "$TMPDIR"
  mkdir -p "$FAKE" "$TMPDIR"
  : > "$FAKE/calls.txt"
  for name in app migrator clamav; do
    mkdir -p "$FAKE/repositories/$registry/$name/blobs" "$FAKE/repositories/$registry/$name/tags"
    echo IMMUTABLE > "$FAKE/repositories/$registry/$name/mutability"
  done
}
cases=0
mismatched=0
ng() {
  echo "NG $1: $2"
  sed 's/^/    /' "$work/out.txt" | tail -30
  mismatched=$((mismatched + 1))
}
# run <終了 code> <出力に要る文> [push-image.sh の引数...]。title は変数で渡す
run() {
  local expected="$1" text="$2" rc=0
  shift 2
  cases=$((cases + 1))
  # AWS の鍵が環境にあっても、出力に出ない
  AWS_SECRET_ACCESS_KEY=SECRET-VALUE-3 AWS_SESSION_TOKEN=SECRET-VALUE-4 PATH="$work/bin:$PATH" \
    bash "$package/push-image.sh" "$@" > "$work/out.txt" 2>&1 || rc=$?
  if [ "$rc" -ne "$expected" ]; then ng "$title" "終了 code $rc（期待 $expected）"; return; fi
  if ! grep -qF -- "$text" "$work/out.txt"; then ng "$title" "文が無い: $text"; return; fi
  if grep -qE 'SECRET-VALUE|AKIA' "$work/out.txt"; then ng "$title" '秘密が出力に出ている'; return; fi
  if [ -n "$(ls -A "$TMPDIR")" ]; then ng "$title" '一時的な file が残っている'; return; fi
  echo "OK $title"
}
standard=(--account "$account" --region "$region" --registry "$registry")
writes() {
  grep -cE '^(initiate-layer-upload|upload-layer-part|complete-layer-upload|put-image) ' "$FAKE/calls.txt" || true
}
expect() {
  cases=$((cases + 1))
  if [ "$2" = "$3" ]; then echo "OK $1"; else : > "$work/out.txt"; ng "$1" "'$2'（期待 '$3'）"; fi
}

# ---- 1. 初めて写す
reset
title='3 つの image を写す'
run 0 "AppImageDigest      = $(digest_of app)" "${standard[@]}"
expect '呼出しの順（確かめるのが全て先）' "$(awk '!/^(batch-check|upload-layer|complete|initiate)/ { print $1, $2 }' "$FAKE/calls.txt" | tr '\n' ';')" \
  "get-caller-identity -;describe-repositories $registry/app;batch-get-image $registry/app;describe-repositories $registry/migrator;batch-get-image $registry/migrator;describe-repositories $registry/clamav;batch-get-image $registry/clamav;put-image $registry/app;batch-get-image $registry/app;put-image $registry/migrator;batch-get-image $registry/migrator;put-image $registry/clamav;batch-get-image $registry/clamav;"
expect '1 つの部分の送り方の順' "$(grep -E "^(initiate|upload|complete).* $registry/clamav" "$FAKE/calls.txt" | cut -d' ' -f1 | tr '\n' ' ')" \
  'initiate-layer-upload upload-layer-part complete-layer-upload initiate-layer-upload upload-layer-part complete-layer-upload initiate-layer-upload upload-layer-part complete-layer-upload '
expect '45 MiB の層は 20 MiB までに分ける' "$(grep -E "^upload-layer-part $registry/app (20971520|41943040)-" "$FAKE/calls.txt" | cut -d' ' -f3 | tr '\n' ' ')" '20971520-41943039 41943040-47185931 '
for name in app migrator clamav; do
  expect "$name の manifest の byte 列が変わらない" "sha256:$(sha256sum < "$FAKE/repositories/$registry/$name/manifest.json" | cut -d' ' -f1)" "$(digest_of "$name")"
done
expect '4 つの部分が全て写っている' "$(find "$FAKE/repositories/$registry/app/blobs" -type f | wc -l | tr -d ' ')" 3

# ---- 2. もう一度実行する（何も書かない）
: > "$FAKE/calls.txt"
title='もう一度実行しても成功する'
run 0 '既に写し終わっています' "${standard[@]}"
expect 'もう一度実行しても何も書かない' "$(writes)" 0

# ---- 3. 途中で失敗し、続きから写す
reset
title='途中の失敗（AWS が混んでいる）'
FAKE_FAIL=upload-layer-part:4:ThrottlingException run 4 'もう一度実行してください' "${standard[@]}" --only app
done_blobs="$(find "$FAKE/repositories/$registry/app/blobs" -type f | wc -l | tr -d ' ')"
expect '失敗した時点で、終わった部分だけがある' "$([ "$done_blobs" -gt 0 ] && [ "$done_blobs" -lt 3 ] && echo yes)" yes
: > "$FAKE/calls.txt"
title='続きから写す'
run 0 '置き場所の digest は一覧と同じです' "${standard[@]}" --only app
expect '終わった部分は送り直さない' "$(grep -c '^initiate-layer-upload' "$FAKE/calls.txt")" "$((3 - done_blobs))"
reset
title='全ての部分を送った後、登録で失敗'
FAKE_FAIL=put-image:1:ServerException run 4 '一時的に応答できません' "${standard[@]}" --only clamav
: > "$FAKE/calls.txt"
title='登録だけをやり直す'
run 0 '置き場所の digest は一覧と同じです' "${standard[@]}" --only clamav
expect '部分は 1 つも送り直さない' "$(grep -c '^initiate-layer-upload' "$FAKE/calls.txt" || true)" 0
reset
title='他の人が同時に送った部分（LayerAlreadyExists）でも続ける'
FAKE_ALREADY=yes run 0 '置き場所の digest は一覧と同じです' "${standard[@]}" --only clamav

# ---- 4. 送る大きさ
reset
title='AWS が 20 MiB を超える大きさを示しても、20 MiB までで送る'
FAKE_PART_SIZE=104857600 run 0 '終わりました' "${standard[@]}" --only app
expect '20 MiB を超える部分が無い' "$(awk '$1 == "upload-layer-part" { split($3, range, "-"); if (range[2] - range[1] + 1 > 20971520) bad++ } END { print bad + 0 }' "$FAKE/calls.txt")" 0
reset
title='AWS が 5 MiB を示した時は 5 MiB で送る'
FAKE_PART_SIZE=5242880 run 0 '終わりました' "${standard[@]}" --only app
expect '10 個に分けて送る' "$(grep -c "^upload-layer-part $registry/app" "$FAKE/calls.txt")" 12

# ---- 5. 指定や接続先が違えば、何も書かない（1 つ目の image も書かない）
refused() {
  expect "$1 では何も書かない" "$(writes)" 0
}
reset
title='別の account に sign in している'
FAKE_ACCOUNT=210987654321 run 3 'sign in している AWS account（210987654321）が、--account（123456789012）と違います' "${standard[@]}"
refused "$title"
reset
title='region が違う（接続できない）'
run 3 'AWS に接続できません' --account "$account" --region us-east-1 --registry "$registry"
refused "$title"
reset
title='置き場所が別の region の物'
FAKE_URI="$account.dkr.ecr.us-east-1.amazonaws.com/$registry/app" run 3 '指定した account・region の物ではありません' "${standard[@]}"
refused "$title"
reset
title='stack の名前が違う'
run 3 '置き場所がありません' --account "$account" --region "$region" --registry other-registry
refused "$title"
reset
rm -rf "$FAKE/repositories/$registry/clamav"
title='3 つ目の置き場所だけが無い'
run 3 "$registry/clamav: 置き場所がありません" "${standard[@]}"
refused "$title"
reset
echo MUTABLE > "$FAKE/repositories/$registry/migrator/mutability"
title='tag を上書きできる置き場所'
run 3 '上書きできる設定' "${standard[@]}"
refused "$title"
reset
printf 'sha256:%064d' 7 > "$FAKE/repositories/$registry/clamav/tags/$tag"
title='同じ名前の別の image がある'
run 3 '別の image があります' "${standard[@]}"
refused "$title"
for failure in credentials:'AWS に sign in できていない' network:'AWS に接続できません' ExpiredToken:'AWS に sign in できていない' \
  AccessDeniedException:'権限がありません（AccessDeniedException）' odd:'AWS が拒みました（Unknown(rc=1)）' WeirdThing:'AWS が拒みました（WeirdThing）'; do
  reset
  title="最初の呼出しの失敗: ${failure%%:*}"
  FAKE_FAIL="get-caller-identity:1:${failure%%:*}" run 3 "${failure#*:}" "${standard[@]}" --only clamav
  expect "$title では 1 回しか呼ばない" "$(wc -l < "$FAKE/calls.txt" | tr -d ' ')" 1
done
reset
title='読む権限が無い'
FAKE_FAIL=batch-get-image:1:AccessDeniedException run 3 '権限がありません' "${standard[@]}" --only clamav
refused "$title"

# ---- 6. 写す途中・写した後の食い違い
for operation in batch-check-layer-availability initiate-layer-upload upload-layer-part complete-layer-upload put-image; do
  reset
  title="$operation の権限が無い"
  FAKE_FAIL="$operation:1:AccessDeniedException" run 4 '権限がありません（AccessDeniedException）' "${standard[@]}" --only clamav
done
reset
title='登録された digest が一覧と違う'
FAKE_PUT_DIGEST="sha256:$(printf '%064d' 5)" run 4 '登録された digest が一覧と違います' "${standard[@]}" --only clamav
reset
title='写した後の digest が一覧と違う'
FAKE_FINAL_DIGEST="sha256:$(printf '%064d' 6)" run 4 '置き場所の digest が一覧と違います' "${standard[@]}" --only clamav
reset
title='AWS が digest の不一致で登録を拒む'
FAKE_FAIL=put-image:1:ImageDigestDoesNotMatchException run 4 'AWS が登録を拒みました' "${standard[@]}" --only clamav
reset
title='写している間に別の image が登録された'
FAKE_FAIL=put-image:1:ImageTagAlreadyExistsException run 4 '別の image が登録されました' "${standard[@]}" --only clamav

# ---- 7. --check-only は何も書かない
reset
title='--check-only'
run 0 '何も書いていません' "${standard[@]}" --check-only
refused "$title"

# ---- 8. 納品物が壊れている（AWS を 1 回も呼ばない）
broken() {
  expect "$1 では AWS を呼ばない" "$(wc -l < "$FAKE/calls.txt" | tr -d ' ')" 0
}
keep() {
  rm -rf "$work/keep"
  cp -r "$package/images" "$work/keep"
  cp "$package/SHA256SUMS" "$work/keep-sums"
  cp "$package/release-manifest.json" "$work/keep-manifest"
}
restore() {
  rm -rf "$package/images"
  cp -r "$work/keep" "$package/images"
  cp "$work/keep-sums" "$package/SHA256SUMS"
  cp "$work/keep-manifest" "$package/release-manifest.json"
  head -c 64 /dev/zero > "$package/SHA256SUMS.sig"
}
keep
reset
printf x >> "$package/images/clamav.oci.tar"
title='image の file が変わった'
run 3 'images/clamav.oci.tar が壊れています' "${standard[@]}" --only clamav
broken "$title"
restore
reset
sed -i 's/images\/clamav/images\/other/' "$package/images/images.txt"
title='image の一覧が変わった'
run 3 'images/images.txt が壊れています' "${standard[@]}"
broken "$title"
restore
reset
rm "$package/SHA256SUMS"
title='一式がそろっていない'
run 3 '一式がそろっていません' "${standard[@]}"
broken "$title"
restore
# SHA256SUMS も合わせて変えた一式（署名の確認で見つかる物）でも、digest の食い違いは写す前に止める
reset
sed -i "s/$(digest_of clamav)/$(digest_of migrator)/" "$package/images/images.txt"
sums
title='一覧の digest が image と違う'
run 3 '一覧の digest の物がありません' "${standard[@]}" --only clamav
broken "$title"
restore
reset
layout="$work/layout-clamav"
hex="$(digest_of clamav)"
grep -oE '[0-9a-f]{64}' "$layout/blobs/sha256/${hex#sha256:}" | head -1 > "$work/victim"
cp -r "$layout" "$work/broken-layout"
printf 'changed' > "$work/broken-layout/blobs/sha256/$(cat "$work/victim")"
(cd "$work/broken-layout" && tar -cf - blobs index.json oci-layout) > "$package/images/clamav.oci.tar"
sums
title='image の一部が変わった'
run 3 'image の一部が壊れています' "${standard[@]}" --only clamav
broken "$title"
rm "$work/broken-layout/blobs/sha256/$(cat "$work/victim")"
(cd "$work/broken-layout" && tar -cf - blobs index.json oci-layout) > "$package/images/clamav.oci.tar"
sums
title='image の一部が足りない'
run 3 'image に足りない部分があります' "${standard[@]}" --only clamav
broken "$title"
restore
for line in 'other	images/app.oci.tar' 'app	../app.oci.tar'; do
  reset
  { printf '%s\tsha256:%064d\tapplication/vnd.oci.image.manifest.v1+json\t1\t%s\n' "$line" 1 "$tag"; cat "$package/images/images.txt"; } > "$work/list"
  cp "$work/list" "$package/images/images.txt"
  sums
  title="image の一覧の形が違う（${line%%	*}）"
  run 3 'images/images.txt' "${standard[@]}"
  broken "$title"
  restore
done

# ---- 8b. 署名の無い一式・試しの一式（AWS を 1 回も呼ばない。--allow-unsigned-trial を付けた試しだけ写す）
# trial_package: 試しの一式にする（一覧の trial を true、tag の末尾を -trial、署名なし）
trial_package() {
  sed -i 's/"trial": false/"trial": true/' "$package/release-manifest.json"
  sed -i "s/\t$tag\$/\t$tag-trial/" "$package/images/images.txt"
  rm -f "$package/SHA256SUMS.sig"
  sums
}
reset
rm "$package/SHA256SUMS.sig"
title='正式の納品物に署名が無い'
run 3 '署名（SHA256SUMS.sig）がありません' "${standard[@]}"
broken "$title"
title='正式の納品物に署名が無い（--allow-unsigned-trial を付けても写さない）'
run 3 '署名（SHA256SUMS.sig）がありません' "${standard[@]}" --allow-unsigned-trial
broken "$title"
restore
reset
title='正式の納品物に --allow-unsigned-trial を付けた'
run 2 '--allow-unsigned-trial を付けないでください' "${standard[@]}" --allow-unsigned-trial
broken "$title"
reset
trial_package
title='試しの一式は --allow-unsigned-trial が無ければ写さない'
run 3 'これは署名の無い試しの一式です' "${standard[@]}"
broken "$title"
title='試しの一式は --check-only でも --allow-unsigned-trial が要る'
run 3 'これは署名の無い試しの一式です' "${standard[@]}" --check-only
broken "$title"
title='試しの一式を --allow-unsigned-trial で写す（警告を出す）'
run 0 '警告: 署名の無い試しの一式を写します' "${standard[@]}" --allow-unsigned-trial --only clamav
expect '試しの image は -trial の tag で登録する' "$(ls "$FAKE/repositories/$registry/clamav/tags")" "$tag-trial"
restore
reset
trial_package
head -c 64 /dev/zero > "$package/SHA256SUMS.sig"
title='試しの一式に署名の file がある'
run 3 '試しの一式なのに署名の file があります' "${standard[@]}" --allow-unsigned-trial
broken "$title"
restore
reset
trial_package
sed -i "s/\t$tag-trial\$/\t$tag/" "$package/images/images.txt"
sums
title='試しの一式の tag の末尾が -trial でない'
run 3 "app の image の tag（$tag）の末尾が -trial ではありません" "${standard[@]}" --allow-unsigned-trial --only migrator
broken "$title"
restore
reset
sed -i "s/\t$tag\$/\t$tag-trial/" "$package/images/images.txt"
sums
title='正式の納品物の tag の末尾が -trial'
run 3 '正式の納品物なのに、app の image の tag' "${standard[@]}"
broken "$title"
restore
reset
printf '{"trial": false, "trial": true}\n' > "$package/release-manifest.json"
sums
title='一覧の試しの印を 1 つに読めない'
run 3 '試しの印（trial）を読めません' "${standard[@]}"
broken "$title"
restore
reset
sed -i 's/"trial": false/"trial": true/' "$package/release-manifest.json"
title='一覧が SHA256SUMS と違う（試しに書き換えた）'
run 3 'release-manifest.json が壊れています' "${standard[@]}" --allow-unsigned-trial
broken "$title"
restore

# ---- 8c. AWS が受け取った位置が、送った部分の終わりと違う
reset
title='lastByteReceived が送った部分の終わりと違う'
FAKE_LAST_BYTE=17 run 4 'AWS が受け取った位置（17）が、送った部分の終わり' "${standard[@]}" --only clamav
expect 'lastByteReceived が違えば、登録まで進まない' "$(grep -c '^put-image ' "$FAKE/calls.txt" || true)" 0

# ---- 9. 指定と道具の誤り
reset
for arguments in '' '--account 12345 --region ap-northeast-1 --registry a' '--account 123456789012 --region tokyo --registry a' \
  '--account 123456789012 --region ap-northeast-1 --registry ../x' '--account 123456789012 --region ap-northeast-1 --registry a --only all' \
  '--account 123456789012 --region ap-northeast-1 --registry a --force' '--account'; do
  title="指定の誤り（$arguments）"
  # shellcheck disable=SC2086
  run 2 '置き場所には何も書いていません' $arguments
done
broken '指定の誤り'
title='AWS CLI の version 1'
FAKE_VERSION='aws-cli/1.32.0 Python/3.8' run 2 'AWS CLI の version 2 が要ります' "${standard[@]}"
broken "$title"
# bash の版は、引数を読む前に確かめる（古い bash では、引数の読み方そのものが動かないため）
cases=$((cases + 1))
version_line="$(grep -n 'BASH_VERSINFO' "$package/push-image.sh" | head -n 1 | cut -d: -f1)"
parse_line="$(grep -n '^while \[ \$# -gt 0 \]' "$package/push-image.sh" | head -n 1 | cut -d: -f1)"
if [ -n "$version_line" ] && [ -n "$parse_line" ] && [ "$version_line" -lt "$parse_line" ]; then
  echo 'OK bash の版の確認は、引数の解析より前'
else
  : > "$work/out.txt"
  ng 'bash の版の確認の位置' "版の確認 ${version_line:-無し} 行・引数の解析 ${parse_line:-無し} 行"
fi

# ---- 10. script の中身: 秘密を扱わず、使う道具は bash・AWS CLI・coreutils・tar だけ
cases=$((cases + 1))
if grep -nE '(^|[^a-z])(docker|crane|skopeo|jq|python|curl|wget|get-login|get-authorization-token)([^a-z-]|$)|set -x' "$package/push-image.sh" | grep -vE '^[0-9]+:#'; then
  ng 'script の中身' '使わないはずの道具がある'
else
  echo 'OK script は bash・AWS CLI・coreutils・tar だけを使う'
fi

echo "push-image self-test: $cases cases, $mismatched mismatched"
[ "$mismatched" -eq 0 ]
