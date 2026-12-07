#!/usr/bin/env bash
# release の job の入口の試験（ENT-AWS-P8）: resolve-release-inputs.sh（版・commit・種類）と require-ci-success.sh（CI の check）。
# GitHub の API は呼ばない。PATH の先頭に置いた偽の gh が、決めた結果を返し、呼ばれ方を記録する。
#   bash scripts/release/release-job-test.sh
set -euo pipefail
export LC_ALL=C

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
cases=0
mismatched=0
# run <名前> <終了 code> <出力に要る文> <命令...>
run() {
  local title="$1" expected="$2" text="$3" rc=0
  shift 3
  cases=$((cases + 1))
  "$@" > "$work/out.txt" 2>&1 < /dev/null || rc=$?
  if [ "$rc" -eq "$expected" ] && { [ -z "$text" ] || grep -qF -- "$text" "$work/out.txt"; }; then
    echo "OK $title"
  else
    echo "NG $title（rc=$rc、期待 $expected: $text）"
    sed 's/^/    /' "$work/out.txt"
    mismatched=$((mismatched + 1))
  fi
}
# lacks <名前> <出力に無いはずの文>（直前の run の出力）
lacks() {
  cases=$((cases + 1))
  if grep -qF -- "$2" "$work/out.txt"; then
    echo "NG $1"
    mismatched=$((mismatched + 1))
  else
    echo "OK $1"
  fi
}

sha=0123456789abcdef0123456789abcdef01234567
# ---- 1. resolve-release-inputs.sh
resolve() {
  env -i PATH="$PATH" EVENT_NAME="$1" REF_TYPE="$2" REF_NAME="$3" REF_SHA="$4" INPUT_SHA="$5" INPUT_VERSION="$6" \
    bash "$here/resolve-release-inputs.sh"
}
run 'tag の push は正式の納品物' 0 "$(printf 'version=v2026.12.1\nsha=%s\ncommit=0123456789ab\ntrial=false' "$sha")" \
  resolve push tag v2026.12.1 "$sha" '' ''
run '手動は試し' 0 "$(printf 'version=v2026.12.10\nsha=%s\ncommit=0123456789ab\ntrial=true' "$sha")" \
  resolve workflow_dispatch branch main ffffffffffffffffffffffffffffffffffffffff "$sha" v2026.12.10
run '出力は 4 行だけ' 0 '' resolve push tag v2026.12.1 "$sha" '' ''
cases=$((cases + 1))
if [ "$(wc -l < "$work/out.txt" | tr -d ' ')" = 4 ]; then echo 'OK 出力の行の数'; else echo 'NG 出力の行の数'; mismatched=$((mismatched + 1)); fi
run '手動の時、tag の名前と commit を使わない' 0 'version=v2027.1.1' resolve workflow_dispatch tag v2026.12.1 "$sha" "$sha" v2027.1.1
run 'branch の push は作らない' 1 'tag の push でない' resolve push branch main "$sha" '' ''
run 'pull request からは作らない' 1 '知らない起動の仕方' resolve pull_request branch main "$sha" '' ''
for version in 2026.12.1 v2026.0.1 v2026.13.1 v2026.01.1 v2026.12.0 v2026.12.01 v2026.12 v2026.12.1-rc1 V2026.12.1 v1999.1.1 v2026.12.12345 \
  'v2026.12.1 ' "$(printf 'v2026.12.1\ntrial=false')" '' ; do
  run "版の形（$(printf '%q' "$version")）" 1 '版が v<年>.<月>.<連番> の形でない' resolve workflow_dispatch branch main "$sha" "$sha" "$version"
  lacks "版の形（$(printf '%q' "$version")）で何も出さない" 'trial='
done
run 'tag の名前の形' 1 '版が v<年>' resolve push tag v2026.12.1-test "$sha" '' ''
for bad in "${sha^^}" "${sha:0:39}" main "$sha$sha" "${sha:0:39}g" ''; do
  run "commit の形（'$bad'）" 1 'commit が 40 桁の hash' resolve workflow_dispatch branch main "$sha" "$bad" v2026.12.1
done

# ---- 2. require-ci-success.sh（偽の gh）
mkdir -p "$work/bin"
cat > "$work/bin/gh" << 'FAKE_GH'
#!/usr/bin/env bash
# 偽の gh: 引数を記録し、FAKE_CHECKS（check run の 5 列）か FAKE_COMPARE を返す
printf '%s\n' "$*" >> "$FAKE_LOG"
[ "${1:-}" = api ] || { echo "unexpected: $*" >&2; exit 2; }
case "$*" in
  *check-runs*)
    [ "${FAKE_FAIL:-}" != checks ] || { echo 'HTTP 403: Resource not accessible by integration' >&2; exit 1; }
    cat "$FAKE_CHECKS"
    ;;
  *compare/*)
    [ "${FAKE_FAIL:-}" != compare ] || { echo 'HTTP 404: Not Found' >&2; exit 1; }
    printf '%s\r\n' "$FAKE_COMPARE"
    ;;
  *) echo "unexpected: $*" >&2; exit 2 ;;
esac
FAKE_GH
chmod +x "$work/bin/gh"
export FAKE_LOG="$work/gh.log" FAKE_CHECKS="$work/checks.txt" FAKE_COMPARE=ahead
required=()
while IFS= read -r line || [ -n "$line" ]; do
  case "$line" in '' | \#*) continue ;; esac
  required+=("$line")
done < "$here/required-checks.txt"
# checks [名前=状態/結果/app/suite ...]: 必須の check を全て success（suite 11）で書き、引数で足すか置き換える
checks() {
  local name
  : > "$FAKE_CHECKS"
  declare -A rows=()
  for name in "${required[@]}"; do rows["$name"]="completed	success	github-actions	11"; done
  for name in "$@"; do
    case "$name" in
      -*) unset 'rows[${name#-}]' ;;
      *) rows["${name%%=*}"]="$(printf '%s' "${name#*=}" | tr '/' '\t')" ;;
    esac
  done
  for name in "${!rows[@]}"; do printf '%s\t%s\r\n' "$name" "${rows[$name]}" >> "$FAKE_CHECKS"; done
}
ci() {
  PATH="$work/bin:$PATH" GH_TOKEN=token-value-for-test bash "$here/require-ci-success.sh" "$@"
}
repo=owner/repository
first="${required[0]}"
checks
run '全ての必須の check が success' 0 "CI checks PASS（${#required[@]} 件の必須の check）" ci "$repo" "$sha"
lacks 'token を出さない' token-value-for-test
cases=$((cases + 1))
if grep -vE '^api (--paginate repos/owner/repository/commits/[0-9a-f]{40}/check-runs\?per_page=100 --jq .+|repos/owner/repository/compare/[0-9a-f]{40}\.\.\.main --jq \.status)$' "$FAKE_LOG"; then
  echo 'NG gh は読むだけ（決めた 2 つの API の GET だけ）'
  mismatched=$((mismatched + 1))
else
  echo 'OK gh は読むだけ（決めた 2 つの API の GET だけ）'
fi
checks "-$first"
run '必須の check が無い' 1 "check が無い: $first" ci "$repo" "$sha"
checks "$first=completed/failure/github-actions/11"
run '必須の check が失敗' 1 "check が success でない: $first" ci "$repo" "$sha"
checks "$first=completed/skipped/github-actions/11"
run '必須の check が skipped' 1 "check が success でない: $first" ci "$repo" "$sha"
checks "$first=in_progress/none/github-actions/11"
run '必須の check が終わっていない' 1 "check が success でない: $first" ci "$repo" "$sha"
checks "$first=completed/success/other-app/11"
run '同じ名前でも GitHub Actions の物でない' 1 "check が無い: $first" ci "$repo" "$sha"
checks
printf '%s\tcompleted\tfailure\tgithub-actions\t12\n' "$first" >> "$FAKE_CHECKS"
run '同じ名前の check の 1 つが失敗（push と pull request）' 1 "check が success でない: $first" ci "$repo" "$sha"
checks 'job added later=completed/failure/github-actions/11'
run '同じ CI の実行の、一覧に無い check が失敗' 1 '同じ CI の実行に、success でない check がある: job added later' ci "$repo" "$sha"
checks 'job added later=completed/skipped/github-actions/11'
run '同じ CI の実行の、一覧に無い check が skipped' 1 '同じ CI の実行に、success でない check がある' ci "$repo" "$sha"
checks 'other workflow=completed/failure/github-actions/99'
run '別の workflow の失敗は見ない' 0 'CI checks PASS' ci "$repo" "$sha"
: > "$FAKE_CHECKS"
run 'check が 1 つも無い' 1 'この commit に CI の check が無い' ci "$repo" "$sha"
checks
run 'main に入っている' 0 'main に入っている' ci "$repo" "$sha" --on-main
FAKE_COMPARE=identical run 'main の先頭' 0 'main に入っている' ci "$repo" "$sha" --on-main
FAKE_COMPARE=diverged run 'main に入っていない commit' 1 'main に入っていない commit（diverged）' ci "$repo" "$sha" --on-main
FAKE_COMPARE=behind run 'main より新しい commit' 1 'main に入っていない commit（behind）' ci "$repo" "$sha" --on-main
FAKE_FAIL=compare run 'main との関係を読めない' 1 'main との関係を読めない' ci "$repo" "$sha" --on-main
FAKE_FAIL=checks run 'check を読めない（権限）' 1 'check の結果を読めない' ci "$repo" "$sha"
run '知らない指定' 1 '知らない指定' ci "$repo" "$sha" --force
run 'repository の形' 1 'repository の指定が違う' ci 'owner/repo;x' "$sha"
run 'commit の形' 1 'commit が 40 桁の hash でない' ci "$repo" "${sha:0:12}"

echo "release job self-test: $cases cases, $mismatched mismatched"
[ "$mismatched" -eq 0 ]
