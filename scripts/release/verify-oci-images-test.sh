#!/usr/bin/env bash
# verify-oci-images.sh の試験（ENT-AWS-P8d）。PATH の先頭に置いた偽の docker で動かす。docker・network は使わない。
# 偽の docker は、docker load の出力の形（名前の付いた image の「Loaded image: 名前」・名前の無い image の「Loaded image ID:」・GitHub の
# runner で出た、引けない名前の「Loaded image: latest:latest」など）と、読み込んだ image の ID の 2 つの形（containerd の store は
# manifest の digest、従来の store は設定の digest）を真似る。verify-oci-images.sh は出力の名前を使わず、digest で image を引く。
# 既存の image の検査（verify-release-image.sh など）は、渡された image の名前と引数を記録するだけの物に置き換える。
#   bash scripts/release/verify-oci-images-test.sh
set -euo pipefail
export LC_ALL=C

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
python=''
# Windows の python3 は、入っていなくても Microsoft Store へ案内する偽物のことがあるので、動くことまで確かめる
for candidate in python3 python; do
  if command -v "$candidate" > /dev/null 2>&1 \
    && "$candidate" -c 'import sys; sys.exit(0 if sys.version_info >= (3, 8) else 1)' > /dev/null 2>&1 < /dev/null; then
    python="$(command -v "$candidate")"
    break
  fi
done
if [ -z "$python" ]; then
  echo 'FAIL Python 3.8 以上が無い。verify-oci-images.sh の試験をせずに成功にしない' >&2
  exit 1
fi
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
export PYTHONDONTWRITEBYTECODE=1
cases=0
mismatched=0
ok() {
  echo "OK $1"
}
ng() {
  echo "NG $1"
  mismatched=$((mismatched + 1))
}

# ---- 試す script（repo の物を写す。既存の image の検査は、記録するだけの物に置き換える）
tools="$work/tools"
mkdir -p "$tools" "$work/bin"
cp "$here/verify-oci-images.sh" "$here/oci_layout.py" "$tools/"
for name in release migrator clamav; do
  cat > "$tools/verify-$name-image.sh" << 'CHECK'
#!/usr/bin/env bash
# 既存の image の検査の代わり: 渡された image の名前と引数を記録する
script="$(basename "$0")"
printf '%s %s %s\n' "$script" "${SES_VERIFY_PREBUILT_IMAGE:-none}" "$*" >> "$FAKE_DOCKER_STATE/checks.txt"
[ "${FAKE_CHECK_FAIL:-}" != "$script" ] || { echo "FAIL $script の検査に失敗した" >&2; exit 1; }
echo "$script PASS"
CHECK
done
# verify-oci-images.sh は python3 を呼ぶ。python3 が動かない機械（Windows）では、動く Python を python3 の名前で置く
if [ "$(basename "$python")" != python3 ]; then
  printf '#!/usr/bin/env bash\nexec "%s" "$@"\n' "$python" > "$work/bin/python3"
fi

# ---- 偽の docker。$FAKE_DOCKER_STATE に、呼出しの記録（calls.txt）と image（名前か ID から ID・ID から layout の名前と platform）を持つ
cat > "$work/bin/docker" << 'FAKE_DOCKER'
#!/usr/bin/env bash
# 偽の docker: FAKE_LOAD（unnamed・named・latest・two・none・short・fail）は docker load の出力の形（latest は、出した名前では引け
# ない）、FAKE_ID（manifest・config・other）は読み込んだ image の ID、FAKE_LOOKUP（other）は digest で引いた image の ID が別の物、
# FAKE_PLATFORM は platform、FAKE_TAG（fail・other）は名前を付ける時の誤り、FAKE_INSPECT（fail）は名前を調べる時の誤り。FAKE_ONLY に
# layout の名前（app・migrator・clamav）を書くと、その image だけに FAKE_* を使う。
set -euo pipefail
state="$FAKE_DOCKER_STATE"
printf '%s\n' "$*" >> "$state/calls.txt"
current=''
key() {
  printf '%s' "$1" | tr ':/@' '___'
}
knob() {
  if [ -z "${FAKE_ONLY:-}" ] || [ "$FAKE_ONLY" = "$current" ]; then
    printf '%s' "${!1:-$2}"
  else
    printf '%s' "$2"
  fi
}
resolve() {
  [ -f "$state/refs/$(key "$1")" ] || { echo "Error response from daemon: No such image: $1" >&2; exit 1; }
  cat "$state/refs/$(key "$1")"
}
unexpected() {
  echo "unexpected: $*" >&2
  exit 9
}
case "${1:-}" in
  info)
    [ $# -eq 1 ] || unexpected "$@"
    [ "${FAKE_NO_DOCKER:-}" != 1 ] || { echo 'Cannot connect to the Docker daemon at unix:///var/run/docker.sock' >&2; exit 1; }
    echo 'Server Version: fake'
    ;;
  load)
    [ "${2:-}" = -i ] && [ $# -eq 3 ] || unexpected "$@"
    current="$(basename "$3" .oci.tar)"
    [ "$(knob FAKE_LOAD unnamed)" != fail ] || { echo 'Error processing tar file(exit status 1): unexpected EOF' >&2; exit 1; }
    digests="$("$FAKE_PYTHON" - "$3" << 'PYTHON'
import json, sys, tarfile
with tarfile.open(sys.argv[1]) as archive:
    index = json.load(archive.extractfile("index.json"))
    digest = index["manifests"][0]["digest"]
    manifest = json.load(archive.extractfile("blobs/sha256/" + digest.split(":")[1]))
sys.stdout.buffer.write(("%s %s\n" % (digest, manifest["config"]["digest"])).encode("ascii"))
PYTHON
)"
    case "$(knob FAKE_ID manifest)" in
      manifest) id="${digests%% *}" ;;
      config) id="${digests#* }" ;;
      other) id="sha256:$(printf '%064d' 7)" ;;
    esac
    printf '%s\n' "$current" > "$state/names/$(key "$id")"
    knob FAKE_PLATFORM linux/amd64 > "$state/platforms/$(key "$id")"
    printf '%s\n' "$id" > "$state/refs/$(key "$id")"
    named="ses-fixture-$current:1.0"
    case "$(knob FAKE_LOAD unnamed)" in
      unnamed) echo "Loaded image ID: $id" ;;
      named) printf '%s\n' "$id" > "$state/refs/$(key "$named")"; echo "Loaded image: $named" ;;
      # GitHub の runner（containerd の store）の形: ref.name「latest」を出すが、その名前では引けない
      latest) echo 'Loaded image: latest:latest' ;;
      two)
        printf '%s\n' "$id" > "$state/refs/$(key "$named")"
        printf '%s\n' "$id" > "$state/refs/$(key "$named-extra")"
        printf 'Loaded image: %s\nLoaded image: %s\n' "$named" "$named-extra"
        ;;
      none) echo 'The image was loaded.' ;;
      short) echo "Loaded image ID: ${id:0:19}" ;;
    esac
    ;;
  image)
    case "${2:-}" in
      inspect)
        [ "${3:-}" = --format ] && [ $# -eq 5 ] || unexpected "$@"
        id="$(resolve "$5")"
        current="$(cat "$state/names/$(key "$id")")"
        case "$5" in sha256:*) ;; *) [ "$(knob FAKE_INSPECT ok)" != fail ] || { echo "Error: No such object: $5" >&2; exit 1; } ;; esac
        case "$5" in sha256:*) [ "$(knob FAKE_LOOKUP ok)" != other ] || id="sha256:$(printf '%064d' 8)" ;; esac
        case "$4" in
          '{{.Id}}') printf '%s\n' "$id" ;;
          '{{.Os}}/{{.Architecture}}') cat "$state/platforms/$(key "$id")" ;;
          *) unexpected "$@" ;;
        esac
        ;;
      rm)
        [ $# -eq 3 ] || unexpected "$@"
        printf '%s\n' "$3" >> "$state/removed.txt"
        ;;
      *) unexpected "$@" ;;
    esac
    ;;
  tag)
    [ $# -eq 3 ] || unexpected "$@"
    id="$(resolve "$2")"
    current="$(cat "$state/names/$(key "$id")")"
    case "$(knob FAKE_TAG ok)" in
      fail) echo 'Error response from daemon: tag failed' >&2; exit 1 ;;
      # 名前が、既にある別の image を指したままになる
      other)
        other="sha256:$(printf '%064d' 9)"
        printf '%s\n' "$current" > "$state/names/$(key "$other")"
        printf '%s\n' "$other" > "$state/refs/$(key "$3")"
        ;;
      *) printf '%s\n' "$id" > "$state/refs/$(key "$3")" ;;
    esac
    ;;
  *) unexpected "$@" ;;
esac
FAKE_DOCKER
chmod +x "$work/bin/"*
export FAKE_DOCKER_STATE="$work/state" FAKE_PYTHON="$python"

# ---- 納品する image の OCI layout（release_fixture.py の小さい image）と JAR
jar="$work/target/ses-manager-pro.jar"
mkdir -p "$work/target"
printf 'PK fixture jar\n' > "$jar"
images="$work/images"
for name in app migrator clamav; do
  if [ "$name" = clamav ]; then
    "$python" "$here/release_fixture.py" layout --name "$name" --version 2026.12.1 --commit 0123456789ab --out "$images/$name" > /dev/null
  else
    "$python" "$here/release_fixture.py" layout --name "$name" --version 2026.12.1 --commit 0123456789ab --out "$images/$name" --jar "$jar" > /dev/null
  fi
done
# digest <名前> <manifest|config>: その layout の digest
digest() {
  "$python" - "$images/$1" "$2" << 'PYTHON'
import json, os, sys
with open(os.path.join(sys.argv[1], "index.json"), encoding="utf-8") as stream:
    digest = json.load(stream)["manifests"][0]["digest"]
if sys.argv[2] == "config":
    with open(os.path.join(sys.argv[1], "blobs", "sha256", digest.split(":")[1]), encoding="utf-8") as stream:
        digest = json.load(stream)["config"]["digest"]
sys.stdout.buffer.write((digest + "\n").encode("ascii"))
PYTHON
}

# verify <layout の親の directory> [引数...]: 偽の docker を PATH の先頭に置いて verify-oci-images.sh を動かす（状態は毎回空から）
verify() {
  local layouts="$1"
  shift
  rm -rf "$FAKE_DOCKER_STATE"
  mkdir -p "$FAKE_DOCKER_STATE/refs" "$FAKE_DOCKER_STATE/names" "$FAKE_DOCKER_STATE/platforms"
  : > "$FAKE_DOCKER_STATE/calls.txt"
  : > "$FAKE_DOCKER_STATE/checks.txt"
  : > "$FAKE_DOCKER_STATE/removed.txt"
  PATH="$work/bin:$PATH" bash "$tools/verify-oci-images.sh" "$jar" "$layouts" "$@"
}
# run <名前> <終了 code> <出力に要る文> <命令...>
run() {
  local title="$1" expected="$2" text="$3" rc=0
  shift 3
  cases=$((cases + 1))
  "$@" > "$work/out.txt" 2>&1 < /dev/null || rc=$?
  if [ "$rc" -eq "$expected" ] && { [ -z "$text" ] || grep -qF -- "$text" "$work/out.txt"; }; then
    ok "$title"
  else
    ng "$title（rc=$rc、期待 $expected: $text）"
    sed 's/^/    /' "$work/out.txt"
  fi
}
# checked <名前> <検査の数>: 既存の検査が、その数だけ、決めた順・決めた引数・読み込んだ image の名前で動いた
checked() {
  local title="$1" count="$2" expected actual line script image rest name id
  cases=$((cases + 1))
  expected="$(printf 'verify-release-image.sh app %s\nverify-migrator-image.sh migrator %s\nverify-clamav-image.sh clamav \n' "$jar" "$jar" | head -n "$count")"
  actual=''
  while IFS= read -r line; do
    script="${line%% *}"
    rest="${line#* }"
    image="${rest%% *}"
    # 検査に渡した名前は ses-release-oci-<名前>:verify-<番号> で、偽の docker の中でその layout の image を指す
    id="$(cat "$FAKE_DOCKER_STATE/refs/$(printf '%s' "$image" | tr ':/@' '___')" 2> /dev/null || echo none)"
    name="$(cat "$FAKE_DOCKER_STATE/names/$(printf '%s' "$id" | tr ':/@' '___')" 2> /dev/null || echo none)"
    [[ "$image" =~ ^ses-release-oci-$name:verify-[0-9]+$ ]] || name="wrong-name:$image"
    [ "$(digest "$name" manifest 2> /dev/null)" = "$id" ] || [ "$(digest "$name" config 2> /dev/null)" = "$id" ] || name="wrong-image:$id"
    actual+="$script $name ${rest#* }"$'\n'
  done < "$FAKE_DOCKER_STATE/checks.txt"
  if [ "${actual%$'\n'}" = "$expected" ]; then
    ok "$title"
  else
    ng "$title"
    printf '    期待:\n%s\n    実際:\n%s\n' "$expected" "${actual%$'\n'}" | sed 's/^/    /'
  fi
}
# loaded <名前> <layout の名前...>: docker load を、その layout の分だけ呼んだ
loaded() {
  local title="$1" expected actual
  shift
  cases=$((cases + 1))
  expected="$(printf '%s\n' "$@")"
  actual="$(sed -n 's#^load -i .*/\([a-z]*\)\.oci\.tar$#\1#p' "$FAKE_DOCKER_STATE/calls.txt")"
  if [ "$actual" = "$expected" ]; then ok "$title"; else ng "$title（読み込んだ物: $(printf '%s' "$actual" | tr '\n' ' ')）"; fi
}
# cleaned <名前>: 終わる時に、検査用の 3 つの名前を全て消す
cleaned() {
  cases=$((cases + 1))
  if [ "$(grep -cE '^ses-release-oci-(app|migrator|clamav):verify-[0-9]+$' "$FAKE_DOCKER_STATE/removed.txt")" -eq 3 ] \
    && [ "$(sed 's/:.*//' "$FAKE_DOCKER_STATE/removed.txt" | sort -u | wc -l)" -eq 3 ]; then
    ok "$1"
  else
    ng "$1（消した物: $(tr '\n' ' ' < "$FAKE_DOCKER_STATE/removed.txt")）"
  fi
}
# no_docker <名前>: docker を 1 度も呼んでいない
no_docker() {
  cases=$((cases + 1))
  if [ -s "$FAKE_DOCKER_STATE/calls.txt" ]; then ng "$1（$(head -n 1 "$FAKE_DOCKER_STATE/calls.txt")）"; else ok "$1"; fi
}

# ---- 1. 読み込みの形と ID の形（全て通る）
run '名前の無い load・ID は manifest の digest（containerd の store）' 0 'OCI images verify PASS（app・migrator・clamav。納品する image そのもの）' verify "$images"
grep -qF "OK   app: 納品する image を読み込んだ（$(digest app manifest)）" "$work/out.txt" && ok '読み込んだ ID を出す' || ng '読み込んだ ID を出す'
cases=$((cases + 1))
checked '既存の 3 つの検査を、読み込んだ image の名前と JAR で、app・migrator・clamav の順に動かす' 3
loaded 'app・migrator・clamav の 3 つを読み込む' app migrator clamav
cleaned '終わる時に、検査用の 3 つの名前を消す'
cases=$((cases + 1))
if grep -vE '^(info|load -i .*/(app|migrator|clamav)\.oci\.tar|image inspect --format \{\{\.Id\}\} (sha256:[0-9a-f]{64}|ses-release-oci-(app|migrator|clamav):verify-[0-9]+)|image inspect --format \{\{\.Os\}\}/\{\{\.Architecture\}\} ses-release-oci-(app|migrator|clamav):verify-[0-9]+|tag sha256:[0-9a-f]{64} ses-release-oci-(app|migrator|clamav):verify-[0-9]+|image rm ses-release-oci-(app|migrator|clamav):verify-[0-9]+)$' "$FAKE_DOCKER_STATE/calls.txt"; then
  ng 'docker は決めた呼出しだけ（info・load・image inspect・tag・image rm。push・pull・build・run をしない）'
else
  ok 'docker は決めた呼出しだけ（info・load・image inspect・tag・image rm。push・pull・build・run をしない）'
fi
cases=$((cases + 1))
if [ "$(grep -c '^tag sha256:' "$FAKE_DOCKER_STATE/calls.txt")" -eq 3 ] && ! grep -q '^tag ses-fixture' "$FAKE_DOCKER_STATE/calls.txt"; then
  ok '検査用の名前は、確かめた ID に付ける'
else
  ng '検査用の名前は、確かめた ID に付ける'
fi
cases=$((cases + 1))
if [ "$(grep -c '^image inspect --format {{.Id}} sha256:' "$FAKE_DOCKER_STATE/calls.txt")" -eq 3 ]; then
  ok 'manifest の digest で引ければ、設定の digest は引かない'
else
  ng 'manifest の digest で引ければ、設定の digest は引かない'
fi
FAKE_ID=config run '名前の無い load・ID は設定の digest（従来の store）' 0 'OCI images verify PASS' verify "$images"
checked '従来の store でも、3 つの検査を読み込んだ image で動かす' 3
cases=$((cases + 1))
if [ "$(grep '^image inspect --format {{.Id}} sha256:' "$FAKE_DOCKER_STATE/calls.txt" | head -n 2 | sed 's/.* //')" = "$(digest app manifest; digest app config)" ]; then
  ok '従来の store では、manifest の digest で引けず、次に設定の digest で引く'
else
  ng '従来の store では、manifest の digest で引けず、次に設定の digest で引く'
fi
# load の出力の形は store と docker の版で変わる（GitHub の runner は、引けない名前の「Loaded image: latest:latest」を出した）。
# どの形でも出力の名前は使わず、digest で引いて通す
for form in named latest two none short; do
  FAKE_LOAD="$form" run "load の出力が $form の形でも通る" 0 'OCI images verify PASS' verify "$images"
  checked "load の出力が $form の形でも、3 つの検査を読み込んだ image で動かす" 3
  cases=$((cases + 1))
  if grep -qE '^(image inspect|tag) .*(ses-fixture|latest)' "$FAKE_DOCKER_STATE/calls.txt"; then
    ng "load の出力が $form の形の時、出力の名前では引かない"
  else
    ok "load の出力が $form の形の時、出力の名前では引かない"
  fi
done
FAKE_LOAD=latest run 'runner の形の load（引けない名前）' 0 'OCI images verify PASS' verify "$images"
cases=$((cases + 1))
if grep -qF '     docker load: Loaded image: latest:latest' "$work/out.txt"; then ok 'load の出力を記録に出す'; else ng 'load の出力を記録に出す'; fi
FAKE_LOAD=named FAKE_ID=config run '名前の付いた load・ID は設定の digest' 0 'OCI images verify PASS' verify "$images"
checked '名前の付いた load・設定の digest でも、3 つの検査を読み込んだ image で動かす' 3
FAKE_ONLY=migrator FAKE_LOAD=latest FAKE_ID=config run '1 つだけ形が違っても、それぞれの形で確かめる' 0 'OCI images verify PASS' verify "$images"
checked '1 つだけ形が違っても、3 つの検査を読み込んだ image で動かす' 3

# ---- 2. digest の image が無い・別の ID（検査を動かさずに止める）
FAKE_ID=other run '読み込んだ後に、manifest・設定のどちらの digest の image も無い' 1 'app: 読み込んだ後に、OCI layout の manifest・設定の digest を ID に持つ image が無い' verify "$images"
cases=$((cases + 1))
if grep -qF "No such image: $(digest app manifest)" "$work/out.txt" && grep -qF "No such image: $(digest app config)" "$work/out.txt"; then
  ok '引けなかった理由（2 つの digest）を出す'
else
  ng '引けなかった理由（2 つの digest）を出す'
fi
checked 'digest の image が無い時は、検査を動かさない' 0
cleaned '止まった時も、検査用の 3 つの名前を消す'
cases=$((cases + 1))
if grep -q '^tag ' "$FAKE_DOCKER_STATE/calls.txt"; then ng 'digest の image が無い時は、名前を付けない'; else ok 'digest の image が無い時は、名前を付けない'; fi
FAKE_LOAD=latest FAKE_ID=other run 'runner の形の load で、digest の image が無い' 1 'app: 読み込んだ後に、OCI layout の manifest・設定の digest を ID に持つ image が無い' verify "$images"
FAKE_LOOKUP=other run 'digest で引いた image の ID が、その digest と違う' 1 'app: 読み込んだ後に、OCI layout の manifest・設定の digest を ID に持つ image が無い' verify "$images"
cases=$((cases + 1))
if grep -qF "$(digest app manifest) で引いた image の ID が sha256:$(printf '%064d' 8)" "$work/out.txt"; then
  ok '引いた image の ID が違う時は、その ID を出す'
else
  ng '引いた image の ID が違う時は、その ID を出す'
fi
checked '引いた image の ID が違う時は、検査を動かさない' 0
FAKE_ONLY=clamav FAKE_ID=other run '3 つ目だけ digest の image が無い' 1 'clamav: 読み込んだ後に' verify "$images"
checked '3 つ目だけ digest の image が無い時は、前の 2 つの検査だけが動く' 2
FAKE_INSPECT=fail run '検査用の名前を調べられない' 1 'app: 検査用の名前が、読み込んだ image を指していない' verify "$images"
checked '検査用の名前を調べられない時は、検査を動かさない' 0

# ---- 3. platform・名前を付ける時の誤り
FAKE_PLATFORM=linux/arm64 run 'platform が linux/arm64' 1 'app: platform が linux/amd64 でない' verify "$images"
checked 'platform が違う時は、検査を動かさない' 0
FAKE_ONLY=migrator FAKE_PLATFORM=windows/amd64 run '2 つ目だけ platform が違う' 1 'migrator: platform が linux/amd64 でない' verify "$images"
checked '2 つ目だけ platform が違う時は、1 つ目の検査だけが動く' 1
loaded '2 つ目で止まれば、3 つ目を読み込まない' app migrator
FAKE_TAG=fail run '検査用の名前を付けられない' 1 'app: 検査用の名前を付けられない' verify "$images"
FAKE_TAG=other run '検査用の名前が、読み込んだ image を指していない' 1 'app: 検査用の名前が、読み込んだ image を指していない' verify "$images"
checked '名前が別の image を指す時は、検査を動かさない' 0

# ---- 4. 既存の検査・docker・layout・指定
FAKE_CHECK_FAIL=verify-migrator-image.sh run '既存の検査が失敗すれば止まる' 1 'verify-migrator-image.sh の検査に失敗した' verify "$images"
loaded '検査が失敗すれば、次を読み込まない' app migrator
cleaned '検査が失敗した時も、検査用の 3 つの名前を消す'
FAKE_LOAD=fail run 'docker load が失敗' 1 'app の image を docker に読み込めない' verify "$images"
FAKE_NO_DOCKER=1 run 'Docker が無い' 1 'Docker が無い。納品する image の確認を省いて成功にしない' verify "$images"
cases=$((cases + 1))
if grep -qv '^info$' "$FAKE_DOCKER_STATE/calls.txt"; then ng 'Docker が無い時は、info の他を呼ばない'; else ok 'Docker が無い時は、info の他を呼ばない'; fi
mkdir -p "$work/partial"
cp -r "$images/app" "$images/migrator" "$work/partial/"
run 'OCI layout が 1 つ無い' 1 "OCI layout が無い: $work/partial/clamav" verify "$work/partial"
no_docker 'OCI layout が無い時は、docker を呼ばない'
mkdir -p "$work/broken"
cp -r "$images/app" "$images/migrator" "$images/clamav" "$work/broken/"
# app の最初の層の byte を 1 つ変える（大きさは同じ）
"$python" - "$work/broken/app" << 'PYTHON'
import json, os, sys
root = sys.argv[1]
with open(os.path.join(root, "index.json"), encoding="utf-8") as stream:
    manifest_digest = json.load(stream)["manifests"][0]["digest"]
with open(os.path.join(root, "blobs", "sha256", manifest_digest.split(":")[1]), encoding="utf-8") as stream:
    layer = json.load(stream)["layers"][0]["digest"]
path = os.path.join(root, "blobs", "sha256", layer.split(":")[1])
with open(path, "rb") as stream:
    body = bytearray(stream.read())
body[-1] ^= 0xFF
with open(path, "wb") as stream:
    stream.write(bytes(body))
PYTHON
run '層の byte が違う layout' 1 'app の OCI layout を読めない' verify "$work/broken"
cases=$((cases + 1))
if grep -q '^load ' "$FAKE_DOCKER_STATE/calls.txt"; then ng '読めない layout は、docker に読み込まない'; else ok '読めない layout は、docker に読み込まない'; fi
mkdir -p "$work/two-images"
cp -r "$images/app" "$images/migrator" "$images/clamav" "$work/two-images/"
"$python" - "$work/two-images/migrator/index.json" << 'PYTHON'
import json, sys
with open(sys.argv[1], encoding="utf-8") as stream:
    index = json.load(stream)
index["manifests"].append(dict(index["manifests"][0], platform={"architecture": "arm64", "os": "linux"}))
with open(sys.argv[1], "w", encoding="utf-8", newline="\n") as stream:
    json.dump(index, stream)
PYTHON
run 'index.json に 2 つの image がある layout' 1 'migrator の OCI layout を読めない' verify "$work/two-images"
loaded '2 つ目の layout が読めなければ、1 つ目の後で止まる' app
run '指定が多い' 2 '使い方: verify-oci-images.sh' verify "$images" extra
no_docker '指定が多い時は、docker を呼ばない'
cases=$((cases + 1))
rc=0
PATH="$work/bin:$PATH" bash "$tools/verify-oci-images.sh" "$jar" > "$work/out.txt" 2>&1 < /dev/null || rc=$?
if [ "$rc" -ne 0 ] && grep -qF '使い方: verify-oci-images.sh' "$work/out.txt"; then ok '指定が足りない'; else ng "指定が足りない（rc=$rc）"; fi

echo "verify-oci-images self-test: $cases cases, $mismatched mismatched"
[ "$mismatched" -eq 0 ]
