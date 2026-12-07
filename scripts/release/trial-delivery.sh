#!/usr/bin/env bash
# CI の試しの一式（ENT-AWS-P8。ci.yml の release-artifact-guard が呼ぶ）。
# 本物の release の JAR と、本物でない印（ses.placeholder）を付けた image 3 つで、納品物の一式を組み立て、固め、検査し、展開した一式を
# 企業と同じ手順（verify-delivery.sh）で確かめる。署名はしない（試し。名前の末尾が -TRIAL-UNSIGNED）。
# docker・network・署名の鍵は使わない。本物の image の build と署名は release.yml だけが行う。PowerShell 7（pwsh）が要る（7 の照合）。
#
#   bash scripts/release/trial-delivery.sh <release の JAR> <版> <commit の 12 桁> <出力先（無いか空の directory）> [--forbid <文字列>]...
#
# 1. JAR の中身と commit（release-artifact-guard.sh）
# 2. 版と、repo の中の納品物の元（assemble_delivery.py preflight --trial）
# 3. 本物でない印の image 3 つ（release_fixture.py。app・移行用は本物の JAR を入れる）
# 4. SBOM と THIRD-PARTY-NOTICES（generate_sbom.py --trial。本物の JAR の library と license を読む。license の不足は報告だけ）
# 5. 一式（assemble_delivery.py assemble --trial）と、署名の前の照合（verify-stage --trial。同じ道具で作り直して byte で比べる）と zip
# 6. zip の検査（inspect_delivery.py --trial）と、展開した一式の確認（verify-delivery.sh --allow-unsigned-trial）
# 7. 展開した一式の中の照合の script を、Template の形（値を入れる前の雛形）で動かす。app の雛形 2 つと、移行用の task の
#    Application・Admin・Ops。Journal・JournalAdmin は雛形が Application・Admin と共通で、業務の DB の secret を持つため Template の形では
#    通らない（企業が値を入れた JSON を -Mode Actual で確かめる。README.template.md に書く）。
# license の分からない物・全文を含めていない物は、出力先の sbom/license-gaps.json に残す（報告のため。一式には入れない）。
set -euo pipefail
export LC_ALL=C

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
fail() {
  printf 'FAIL %s\n' "$*" >&2
  exit 1
}
[ $# -ge 4 ] || {
  echo '使い方: trial-delivery.sh <release の JAR> <版> <commit の 12 桁> <出力先> [--forbid <文字列>]...' >&2
  exit 2
}
jar="$1"
version="$2"
commit="$3"
out="$4"
shift 4
forbid=()
while [ $# -gt 0 ]; do
  case "$1" in
    --forbid)
      [ $# -ge 2 ] && [ -n "$2" ] || fail '--forbid には空でない値が要る'
      forbid+=(--forbid "$2")
      shift 2
      ;;
    *) fail "知らない指定: $1" ;;
  esac
done
[ -f "$jar" ] || fail "release の JAR が無い: $jar"
[[ "$commit" =~ ^[0-9a-f]{12}$ ]] || fail "commit が 12 桁の hash でない: $commit"
if [ -e "$out" ] && [ -n "$(ls -A "$out" 2> /dev/null)" ]; then fail "出力先が空でない: $out"; fi
mkdir -p "$out"
out="$(cd "$out" && pwd)"

python=''
# Windows の python3 は、入っていなくても Microsoft Store へ案内する偽物のことがあるので、動くことまで確かめる
for candidate in python3 python; do
  if command -v "$candidate" > /dev/null 2>&1 \
    && "$candidate" -c 'import sys; sys.exit(0 if sys.version_info >= (3, 8) else 1)' > /dev/null 2>&1 < /dev/null; then
    python="$candidate"
    break
  fi
done
[ -n "$python" ] || fail 'Python 3.8 以上が無い。試しの一式を作らずに成功にしない'
command -v pwsh > /dev/null 2>&1 || fail 'PowerShell 7（pwsh）が無い。一式の照合の script を試さずに成功にしない'
py() {
  # __pycache__ を repo に残さない
  PYTHONDONTWRITEBYTECODE=1 PYTHONIOENCODING=utf-8 "$python" "$@"
}
step() {
  printf '\n== %s\n' "$*"
}

# 一式の作成の時刻は commit の時刻（UTC）にする（同じ commit からは同じ一式になる。release.yml と同じ）
timestamp="$(TZ=UTC0 git -C "$root" log -1 --format=%cd --date=format-local:%Y-%m-%dT%H:%M:%SZ "$commit")" \
  || fail "commit の時刻を読めない: $commit"

step '1. JAR の中身と commit'
bash "$here/release-artifact-guard.sh" "$jar" --commit "$commit"

step '2. 版と、repo の中の納品物の元'
py "$here/assemble_delivery.py" preflight --version "$version" --trial

step '3. 本物でない印の image（app・移行用は本物の JAR を入れる）'
images=()
for name in app migrator clamav; do
  py "$here/release_fixture.py" layout --name "$name" --version "$version" --commit "$commit" --out "$out/images/$name" \
    --jar "$jar" --placeholder > /dev/null
  images+=(--image "$name=$out/images/$name")
done

step '4. SBOM と THIRD-PARTY-NOTICES'
py "$here/generate_sbom.py" --jar "$jar" --version "$version" --commit "$commit" "${images[@]}" --timestamp "$timestamp" --out "$out/sbom" \
  --trial

step '5. 一式と zip（試し。署名なし）'
stage="$(py "$here/assemble_delivery.py" assemble --version "$version" --commit "$commit" --jar "$jar" --images "$out/images" \
  --sbom "$out/sbom" --timestamp "$timestamp" --out "$out/stage" --trial --placeholder app --placeholder migrator --placeholder clamav \
  | tail -n 1)"
[ -d "$stage" ] || fail "一式の directory が無い: $stage"
# 作業の directory の名前は短くする（Windows の path の長さの上限 260 文字に、作り直した一式の深い file が掛からないように）
py "$here/assemble_delivery.py" verify-stage --stage "$stage" --version "$version" --commit "$commit" --timestamp "$timestamp" \
  --work "$out/vs" --trial
py "$here/assemble_delivery.py" pack --stage "$stage" --out "$out/zip"
package="$(basename "$stage")"
zip="$out/zip/$package.zip"

step '6. zip の検査と、展開した一式の確認'
py "$here/inspect_delivery.py" "$zip" --version "$version" --commit "$commit" --trial "${forbid[@]}"
py -c 'import sys, zipfile; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])' "$zip" "$out/extracted"
bash "$out/extracted/$package/verify-delivery.sh" --allow-unsigned-trial

step '7. 展開した一式の照合の script（Template の形）'
delivered="$out/extracted/$package/task-definitions"
validate() {
  timeout 600 pwsh -NoProfile -NonInteractive -File "$@" || fail "照合の script が失敗した: $(basename "$1") ${*:2}"
}
validate "$delivered/offline/validate-task-definition.ps1" -Mode Template -EvidenceRoot "$out/evidence/single-sign-on"
validate "$delivered/offline/validate-task-definition.ps1" -Mode Template -TaskDefinitionPath "$delivered/task-definition.prod.local-login.json" \
  -EvidenceRoot "$out/evidence/local-login"
for purpose in Application Admin Ops; do
  validate "$delivered/offline/validate-migrator-task-definition.ps1" -Mode Template -Purpose "$purpose"
done

printf '\ntrial delivery PASS: %s（%s）\n' "$package.zip" "$(wc -c < "$zip" | tr -d ' ') byte"
