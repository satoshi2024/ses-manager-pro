#!/usr/bin/env bash
# 納品された image（images/ の OCI の形式の file）を、自社の置き場所（ECR）へ、1 byte も変えずに写す。
#
#   bash push-image.sh --account <AWS account の 12 桁> --region <region> --registry <20-registry の stack の名前> [--only app|migrator|clamav] [--check-only] [--allow-unsigned-trial]
#
# 要る物: bash 4 以上・AWS CLI v2・tar・sha256sum（CloudShell と Git Bash に入っている）。Docker は要らない。
# 何度実行してもよい（既にある部分は飛ばし、途中で止まった続きから写す）。--check-only は、確かめるだけで何も書かない。
# 写す前に、納品物が壊れていないこと、署名のある正式の納品物であること、接続している account・region・置き場所が指定と同じこと、
# 同じ名前（tag）の別の image が無いことを全て確かめ、1 つでも違えば何も書かずに止まる。写した後に、置き場所の digest が納品の一覧と
# 同じことを確かめる。署名が正しいことは、先に verify-delivery.sh で確かめておく。
# 署名の無い試しの一式（release-manifest.json の trial が true。tag の末尾が -trial）は、試しの置き場所へ写す時だけ
# --allow-unsigned-trial を付けて写せる（警告を出す）。付けなければ、何も書かずに止まる。
#
# 終了 code: 0=終わった、2=指定か道具の誤り、3=確かめた結果が違う（何も書いていない）、4=写す途中で失敗した（直して、もう一度実行できる）。
# password や token は扱わない（ECR への login もしない）。AWS CLI の error の全文は、秘密を含み得るため表示しない。
set -euo pipefail
export LC_ALL=C
# 画面の送りの program を挟まない。通信の一時的な失敗は AWS CLI がやり直す
export AWS_PAGER='' AWS_RETRY_MODE=standard AWS_MAX_ATTEMPTS=5
# Git Bash が、引数を Windows の path に書き換えないようにする
export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'

PART_MAX=$((20 * 1024 * 1024))
PART_MIN=$((5 * 1024 * 1024))

say() {
  printf '%s\n' "$*"
}
stop() {
  local code="$1"
  shift
  printf '\n中止: %s\n' "$*" >&2
  if [ "$writing" = yes ]; then
    printf '写した部分はそのまま使えます。原因を直して、同じ命令をもう一度実行してください。\n' >&2
  else
    printf '置き場所には何も書いていません。\n' >&2
  fi
  exit "$code"
}
usage() {
  sed -n '2,5p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//' >&2
}

writing=no
# 引数を読む前に確かめる（下の連想配列は bash 4 から）
[ "${BASH_VERSINFO[0]:-0}" -ge 4 ] || stop 2 'bash の version 4 以上が要ります（CloudShell と Git Bash は満たしています）。'
account=''
region=''
registry=''
only=''
check_only=no
allow_trial=no
while [ $# -gt 0 ]; do
  case "$1" in
    --account | --region | --registry | --only)
      [ $# -ge 2 ] || { usage; stop 2 "$1 には値が要ります。"; }
      case "$1" in
        --account) account="$2" ;;
        --region) region="$2" ;;
        --registry) registry="$2" ;;
        --only) only="$2" ;;
      esac
      shift 2
      ;;
    --check-only)
      check_only=yes
      shift
      ;;
    --allow-unsigned-trial)
      allow_trial=yes
      shift
      ;;
    *)
      usage
      stop 2 "知らない指定です: $1"
      ;;
  esac
done
[[ "$account" =~ ^[0-9]{12}$ ]] || { usage; stop 2 '--account に、自社の AWS account の番号（12 桁の数字）を書いてください。'; }
[[ "$region" =~ ^[a-z]{2}(-[a-z]+)+-[0-9]$ ]] || { usage; stop 2 '--region に、region の名前（例 ap-northeast-1）を書いてください。'; }
[[ "$registry" =~ ^[a-z][a-z0-9-]{0,39}$ ]] || { usage; stop 2 '--registry に、20-registry の stack の名前（例 ses-prod-registry）を書いてください。'; }
[[ "$only" =~ ^(app|migrator|clamav)?$ ]] || { usage; stop 2 '--only には app・migrator・clamav のどれかを書いてください。'; }

for tool in aws tar sha256sum dd sed grep sort cut tr wc mktemp; do
  command -v "$tool" > /dev/null 2>&1 || stop 2 "$tool が見つかりません。CloudShell で実行するか、$tool を入れてください。"
done
aws_version="$(aws --version 2>&1 | head -n 1 | tr -d '\r' || true)"
[[ "$aws_version" == aws-cli/2.* ]] || stop 2 'AWS CLI の version 2 が要ります（aws --version で確かめられます）。'

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
work="$(mktemp -d)" || stop 2 '一時的な directory を作れません。空きと権限を確かめてください（場所は TMPDIR で変えられます）。'
trap 'rm -rf "$work"' EXIT
trap 'exit 130' INT TERM

# ---- AWS の呼出し。成功なら AWS_OUT に出力（CR と末尾の改行を除く）、失敗なら AWS_ERROR に error の種類（名前だけ）

AWS_OUT=''
AWS_ERROR=''
call() {
  local rc=0
  AWS_OUT="$(cd "$work" && aws "$@" --region "$region" --output text 2> error.txt | tr -d '\r')" || rc=$?
  AWS_ERROR=''
  if [ "$rc" -ne 0 ]; then
    AWS_ERROR="$(sed -n 's/.*An error occurred (\([A-Za-z0-9.]\{1,80\}\)).*/\1/p' "$work/error.txt" | head -n 1)"
    if [ -z "$AWS_ERROR" ]; then
      if grep -Eqi 'unable to locate credentials|no credentials|sso session|token has expired|expired' "$work/error.txt"; then
        AWS_ERROR='NoCredentials'
      elif grep -Eqi 'could not connect|endpoint url|timed out|timeout|connection (was )?(closed|reset)|name or service not known' "$work/error.txt"; then
        AWS_ERROR='NoConnection'
      else
        AWS_ERROR="Unknown(rc=$rc)"
      fi
    fi
    rm -f "$work/error.txt"
    return 1
  fi
  rm -f "$work/error.txt"
}
# explain <していたこと>: AWS_ERROR の種類を、企業の担当者に分かる文にする
explain() {
  case "$AWS_ERROR" in
    AccessDenied | AccessDeniedException | UnauthorizedOperation | KmsException)
      printf '%s権限がありません（%s）。この操作に要る権限を、AWS の管理者に確かめてください（README の 4 章に一覧があります）。' "$1" "$AWS_ERROR" ;;
    NoCredentials | ExpiredToken | ExpiredTokenException | InvalidClientTokenId | UnrecognizedClientException | InvalidSignatureException | SignatureDoesNotMatch | RequestExpired)
      printf '%sAWS に sign in できていないか、期限が切れています（%s）。sign in し直してから実行してください。' "$1" "$AWS_ERROR" ;;
    NoConnection)
      printf '%sAWS に接続できません。network（proxy の設定を含む）と、region の名前を確かめてください。' "$1" ;;
    RepositoryNotFoundException)
      printf '%s置き場所がありません。20-registry の stack を先に作り、--registry にその stack の名前を、--region にその region を書いてください。' "$1" ;;
    ThrottlingException | TooManyRequestsException | LimitExceededException | ServerException | InternalFailure | ServiceUnavailable | RequestTimeout | RequestTimeoutException)
      printf '%sAWS の側が混んでいるか、一時的に応答できません（%s）。少し待って実行し直してください。' "$1" "$AWS_ERROR" ;;
    *)
      printf '%sAWS が拒みました（%s）。同じ error が続く時は、この行を製品の提供元へ送ってください。' "$1" "$AWS_ERROR" ;;
  esac
}

# ---- 1. 納品物（一覧と image の file）を確かめる。AWS には接続しない

sha_of() {
  sha256sum < "$1" | cut -d' ' -f1
}
size_of() {
  wc -c < "$1" | tr -d ' '
}
[ -f "$here/SHA256SUMS" ] && [ -f "$here/images/images.txt" ] || stop 3 '納品物の一式がそろっていません。zip を展開した directory の中の push-image.sh を実行してください。'
# listed_sha <file>: SHA256SUMS の値（1 行だけであること）
listed_sha() {
  sed -n "s#^\([0-9a-f]\{64\}\)  $(printf '%s' "$1" | sed 's/[.]/[.]/g')\$#\1#p" "$here/SHA256SUMS"
}
check_listed() {
  local expected
  expected="$(listed_sha "$1")"
  [[ "$expected" =~ ^[0-9a-f]{64}$ ]] || stop 3 "SHA256SUMS に $1 の行がありません。納品物を展開し直してください。"
  [ -f "$here/$1" ] || stop 3 "$1 がありません。納品物を展開し直してください。"
  [ "$(sha_of "$here/$1")" = "$expected" ] || stop 3 "$1 が壊れています（SHA256SUMS と違います）。納品物を受け取り直してください。"
}
# blob <image の tar> <64 桁> <出力の file>: tar の中の blob を 1 つ取り出す
blob() {
  tar -xOf - "blobs/sha256/$2" < "$1" > "$3" 2> /dev/null
}

# 正式の納品物か、署名の無い試しか（release-manifest.json の trial）。試しは明示した時だけ写す
check_listed release-manifest.json
case "$(grep -oE '"trial"[[:space:]]*:[[:space:]]*(true|false)' "$here/release-manifest.json" | grep -oE '(true|false)$' | tr '\n' ' ')" in
  'true ') trial=yes ;;
  'false ') trial=no ;;
  *) stop 3 'release-manifest.json の試しの印（trial）を読めません。納品物を展開し直してください。' ;;
esac
if [ "$trial" = no ]; then
  [ -f "$here/SHA256SUMS.sig" ] || stop 3 '署名（SHA256SUMS.sig）がありません。正式の納品物は署名と一緒に届きます。受け取り直し、verify-delivery.sh で確かめてから実行してください。'
  [ "$allow_trial" = no ] || stop 2 '正式の納品物には --allow-unsigned-trial を付けないでください。'
else
  [ ! -e "$here/SHA256SUMS.sig" ] || stop 3 '試しの一式なのに署名の file があります。納品物を受け取り直してください。'
  [ "$allow_trial" = yes ] || stop 3 'これは署名の無い試しの一式です。本番の置き場所へは写しません。試しの置き場所へ写す時だけ、--allow-unsigned-trial を付けてください。'
  printf '\n警告: 署名の無い試しの一式を写します（--allow-unsigned-trial）。本番には使わないでください。\n\n' >&2
fi

names=()
declare -A file digest media tag
check_listed images/images.txt
pattern='^[a-z]+	images/[a-z]+\.oci\.tar	sha256:[0-9a-f]{64}	application/[a-z0-9.+-]+	[0-9]+	[A-Za-z0-9._-]{1,128}$'
while IFS='	' read -r name path value type size label || [ -n "${name:-}" ]; do
  label="${label%$'\r'}"
  [[ "$name	$path	$value	$type	$size	$label" =~ $pattern ]] || stop 3 'images/images.txt の形が違います。納品物を展開し直してください。'
  [ -z "${file[$name]:-}" ] || stop 3 'images/images.txt に同じ image が 2 回あります。'
  # 試しの image の tag は末尾が -trial（正式の版の tag を、試しの image が先に取らない）
  if [ "$trial" = yes ]; then
    [[ "$label" == *-trial ]] || stop 3 "試しの一式なのに、$name の image の tag（$label）の末尾が -trial ではありません。"
  else
    [[ "$label" != *-trial ]] || stop 3 "正式の納品物なのに、$name の image の tag（$label）の末尾が -trial です。"
  fi
  names+=("$name")
  file[$name]="$path"
  digest[$name]="$value"
  media[$name]="$type"
  tag[$name]="$label"
done < "$here/images/images.txt"
[ "${names[*]}" = 'app migrator clamav' ] || stop 3 'images/images.txt の image が、app・migrator・clamav の 3 つではありません。'
if [ -n "$only" ]; then names=("$only"); fi

say '1. 納品物の image を確かめます（数分かかります）。'
for name in "${names[@]}"; do
  check_listed "${file[$name]}"
  tarball="$here/${file[$name]}"
  blob "$tarball" "${digest[$name]#sha256:}" "$work/manifest-$name.json" || stop 3 "$name の image の中に、一覧の digest の物がありません。納品物を受け取り直してください。"
  [ "sha256:$(sha_of "$work/manifest-$name.json")" = "${digest[$name]}" ] || stop 3 "$name の image の digest が一覧と違います。納品物を受け取り直してください。"
  # manifest が指す部分（設定と層）の digest。manifest そのものの digest は含まれない
  grep -oE '"digest"[[:space:]]*:[[:space:]]*"sha256:[0-9a-f]{64}"' "$work/manifest-$name.json" | grep -oE '[0-9a-f]{64}' | sort -u > "$work/blobs-$name.txt" || true
  [ -s "$work/blobs-$name.txt" ] || stop 3 "$name の image の中身の一覧を読めません。納品物を受け取り直してください。"
  while read -r hex; do
    actual="$(tar -xOf - "blobs/sha256/$hex" < "$tarball" 2> /dev/null | sha256sum | cut -d' ' -f1)" || stop 3 "$name の image に足りない部分があります。納品物を受け取り直してください。"
    [ "$actual" = "$hex" ] || stop 3 "$name の image の一部が壊れています。納品物を受け取り直してください。"
  done < "$work/blobs-$name.txt"
  say "   $name: ${digest[$name]}（$(wc -l < "$work/blobs-$name.txt" | tr -d ' ') 個の部分）"
done

# ---- 2. 接続先を確かめる（読むだけ）

say "2. 接続先（account $account・$region・$registry）を確かめます。"
call sts get-caller-identity --query Account || stop 3 "$(explain '')"
[ "$AWS_OUT" = "$account" ] || stop 3 "sign in している AWS account（$AWS_OUT）が、--account（$account）と違います。"
suffix=amazonaws.com
case "$region" in cn-*) suffix=amazonaws.com.cn ;; esac
declare -A present
for name in "${names[@]}"; do
  repository="$registry/$name"
  call ecr describe-repositories --registry-id "$account" --repository-names "$repository" \
    --query 'repositories[0].[repositoryUri,imageTagMutability]' || stop 3 "$(explain "$repository: ")"
  read -r uri mutability <<< "$AWS_OUT" || true
  [ "${uri:-}" = "$account.dkr.ecr.$region.$suffix/$repository" ] || stop 3 "置き場所 $repository が、指定した account・region の物ではありません。"
  [ "${mutability:-}" = IMMUTABLE ] || stop 3 "置き場所 $repository の tag が、上書きできる設定になっています。20-registry の stack が作った設定（IMMUTABLE）に戻してください。"
  # 同じ tag の image。無ければ写す。同じ digest なら既に写し終わっている。違う digest なら、別の物なので触らない
  call ecr batch-get-image --registry-id "$account" --repository-name "$repository" --image-ids "imageTag=${tag[$name]}" \
    --accepted-media-types "${media[$name]}" --query '[images[0].imageId.imageDigest, failures[0].failureCode]' || stop 3 "$(explain "$repository: ")"
  read -r found failure <<< "$AWS_OUT" || true
  if [ "${found:-}" = "${digest[$name]}" ]; then
    present[$name]=yes
    say "   $repository: 既に写し終わっています。"
  elif [ "${found:-}" = None ] && [ "${failure:-}" = ImageNotFound ]; then
    present[$name]=no
    say "   $repository: これから写します。"
  else
    stop 3 "置き場所 $repository に、同じ名前（${tag[$name]}）の別の image があります。上書きはしません。誰がいつ写した物かを確かめ、分からない時は製品の提供元へ連絡してください。"
  fi
done
if [ "$check_only" = yes ]; then
  say ''
  say '確かめ終わりました（--check-only なので、何も書いていません）。'
  exit 0
fi

# ---- 3. 写す

# missing <image の名前>: 置き場所に無い部分の一覧を作る
missing() {
  local name="$1" query=() hex
  while read -r hex; do query+=("sha256:$hex"); done < "$work/blobs-$name.txt"
  call ecr batch-check-layer-availability --registry-id "$account" --repository-name "$registry/$name" --layer-digests "${query[@]}" \
    --query 'layers[].[layerDigest,layerAvailability]' || return 1
  printf '%s\n' "$AWS_OUT" > "$work/availability.txt"
  : > "$work/missing.txt"
  while read -r hex; do
    grep -Eq "^sha256:$hex[[:space:]]+AVAILABLE\$" "$work/availability.txt" || printf '%s\n' "$hex" >> "$work/missing.txt"
  done < "$work/blobs-$name.txt"
}
# upload <image の名前> <64 桁>: 1 つの部分を、20 MiB までに分けて送る
upload() {
  local name="$1" hex="$2" repository="$registry/$1" id part first=0 last index=0 total
  blob "$here/${file[$name]}" "$hex" "$work/blob.bin" || stop 4 "$name の image から部分を取り出せません。一時的な directory の空きを確かめてください。"
  [ "$(sha_of "$work/blob.bin")" = "$hex" ] || stop 4 "$name の image の一部が、確かめた時と変わっています。納品物を展開し直してください。"
  total="$(size_of "$work/blob.bin")"
  call ecr initiate-layer-upload --registry-id "$account" --repository-name "$repository" --query '[uploadId,partSize]' || stop 4 "$(explain "$repository: ")"
  read -r id part <<< "$AWS_OUT" || true
  [[ "${id:-}" =~ ^[A-Za-z0-9-]{1,100}$ ]] && [[ "${part:-}" =~ ^[0-9]{1,12}$ ]] || stop 4 "$repository: 送信の準備の応答を読めません。"
  # 1 回に送るのは、AWS が示した大きさまで。20 MiB を超えず、最後のほかは 5 MiB を下回らない（AWS の決まり）
  [ "$part" -le "$PART_MAX" ] || part="$PART_MAX"
  [ "$part" -ge "$PART_MIN" ] || part="$PART_MIN"
  while [ "$first" -lt "$total" ]; do
    last=$((first + part - 1))
    [ "$last" -lt "$total" ] || last=$((total - 1))
    dd if="$work/blob.bin" of="$work/part.bin" bs="$part" skip="$index" count=1 2> /dev/null || stop 4 '一時的な directory に書けません。空きを確かめてください。'
    [ "$(size_of "$work/part.bin")" -eq $((last - first + 1)) ] || stop 4 '一時的な directory に書けません。空きを確かめてください。'
    call ecr upload-layer-part --registry-id "$account" --repository-name "$repository" --upload-id "$id" \
      --part-first-byte "$first" --part-last-byte "$last" --layer-part-blob fileb://part.bin --query lastByteReceived || stop 4 "$(explain "$repository: ")"
    [ "$AWS_OUT" = "$last" ] || stop 4 "$repository: AWS が受け取った位置（$AWS_OUT）が、送った部分の終わり（$last）と違います。もう一度実行してください。"
    first=$((last + 1))
    index=$((index + 1))
  done
  if call ecr complete-layer-upload --registry-id "$account" --repository-name "$repository" --upload-id "$id" \
    --layer-digests "sha256:$hex" --query layerDigest; then
    [ "$AWS_OUT" = "sha256:$hex" ] || stop 4 "$repository: 送った部分の digest が違います（$AWS_OUT）。"
  elif [ "$AWS_ERROR" != LayerAlreadyExistsException ]; then
    stop 4 "$(explain "$repository: ")"
  fi
  rm -f "$work/blob.bin" "$work/part.bin"
}

say '3. 写します。'
writing=yes
for name in "${names[@]}"; do
  repository="$registry/$name"
  if [ "${present[$name]}" = no ]; then
    missing "$name" || stop 4 "$(explain "$repository: ")"
    cp "$work/missing.txt" "$work/queue.txt"
    count="$(wc -l < "$work/queue.txt" | tr -d ' ')"
    number=0
    while read -r hex <&3; do
      number=$((number + 1))
      say "   $repository: $number / $count 個目の部分を送っています。"
      upload "$name" "$hex"
    done 3< "$work/queue.txt"
    missing "$name" || stop 4 "$(explain "$repository: ")"
    [ ! -s "$work/missing.txt" ] || stop 4 "$repository: 送った部分が置き場所にありません。もう一度実行してください。"
    # 一覧の digest と違えば、AWS が受け取りを拒む（--image-digest）。manifest の byte 列はそのまま送る
    if call ecr put-image --registry-id "$account" --repository-name "$repository" --image-tag "${tag[$name]}" --image-digest "${digest[$name]}" \
      --image-manifest "file://manifest-$name.json" --image-manifest-media-type "${media[$name]}" --query 'image.imageId.imageDigest'; then
      [ "$AWS_OUT" = "${digest[$name]}" ] || stop 4 "$repository: 登録された digest が一覧と違います（$AWS_OUT）。この image は使わず、製品の提供元へ連絡してください。"
    elif [ "$AWS_ERROR" = ImageTagAlreadyExistsException ]; then
      stop 4 "$repository: 写している間に、同じ名前（${tag[$name]}）の別の image が登録されました。誰が写したかを確かめてください。"
    elif [ "$AWS_ERROR" = ImageDigestDoesNotMatchException ]; then
      stop 4 "$repository: 送った image の digest が一覧と違うため、AWS が登録を拒みました。納品物を受け取り直してください。"
    elif [ "$AWS_ERROR" != ImageAlreadyExistsException ]; then
      stop 4 "$(explain "$repository: ")"
    fi
  fi
  call ecr batch-get-image --registry-id "$account" --repository-name "$repository" --image-ids "imageTag=${tag[$name]}" \
    --accepted-media-types "${media[$name]}" --query 'images[0].imageId.imageDigest' || stop 4 "$(explain "$repository: ")"
  [ "$AWS_OUT" = "${digest[$name]}" ] || stop 4 "$repository: 置き場所の digest が一覧と違います（$AWS_OUT）。この image は使わず、製品の提供元へ連絡してください。"
  say "   $repository: 置き場所の digest は一覧と同じです。"
done

say ''
say '終わりました。次の値を、30-app の stack の parameter に写してください。'
for name in "${names[@]}"; do
  case "$name" in
    app) say "   AppImageDigest      = ${digest[$name]}" ;;
    migrator) say "   MigratorImageDigest = ${digest[$name]}" ;;
    clamav) say "   ClamavImageDigest   = ${digest[$name]}" ;;
  esac
done
