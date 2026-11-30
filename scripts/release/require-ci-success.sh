#!/usr/bin/env bash
# 納品物を作る commit で、CI の check が全て success であることを確かめる（ENT-AWS-P8）。GitHub の API を gh で読むだけで、何も書かない。
#
#   GH_TOKEN=<読むだけの token> bash scripts/release/require-ci-success.sh <owner/repository> <40 桁の commit> [--on-main]
#
# 1. scripts/release/required-checks.txt の check が全て、GitHub Actions の物として、この commit にあり、success である。同じ名前の check が
#    複数ある時（push と pull request の両方で動いた等）は、全て success でなければならない。
# 2. それらと同じ workflow の実行（check suite）の、ほかの check も全て success である（CI に後から足された job も見る。skipped は拒む）。
# 3. --on-main: この commit が main に入っている（正式の納品物は、main に入った commit からだけ作る）。
set -euo pipefail
export LC_ALL=C

fail() {
  echo "FAIL $*" >&2
  exit 1
}
repository="${1:-}"
sha="${2:-}"
[[ "$repository" =~ ^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$ ]] || fail 'repository の指定が違う'
[[ "$sha" =~ ^[0-9a-f]{40}$ ]] || fail 'commit が 40 桁の hash でない'
on_main=no
case "${3:-}" in
  '') ;;
  --on-main) on_main=yes ;;
  *) fail "知らない指定: $3" ;;
esac
required="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/required-checks.txt"
[ -f "$required" ] || fail '必須の check の一覧が無い'
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# 名前・状態・結果・app・check suite の番号（tab 区切り。空の欄を作らない）
gh api --paginate "repos/$repository/commits/$sha/check-runs?per_page=100" \
  --jq '.check_runs[] | [.name, .status, (.conclusion // "none"), (.app.slug // "none"), (.check_suite.id | tostring)] | join("\t")' \
  > "$work/checks.txt" || fail 'check の結果を読めない（commit と token の権限を確かめる）'
tr -d '\r' < "$work/checks.txt" | awk -F'\t' 'NF == 5 && $4 == "github-actions"' > "$work/actions.txt"
[ -s "$work/actions.txt" ] || fail 'この commit に CI の check が無い'

failures=0
count=0
: > "$work/suites.txt"
while IFS= read -r name || [ -n "$name" ]; do
  name="${name%$'\r'}"
  case "$name" in '' | \#*) continue ;; esac
  count=$((count + 1))
  awk -F'\t' -v name="$name" '$1 == name' "$work/actions.txt" > "$work/rows.txt"
  if [ ! -s "$work/rows.txt" ]; then
    echo "FAIL check が無い: $name" >&2
    failures=$((failures + 1))
  elif awk -F'\t' '!($2 == "completed" && $3 == "success") { bad = 1 } END { exit !bad }' "$work/rows.txt"; then
    echo "FAIL check が success でない: $name（$(cut -f2,3 "$work/rows.txt" | tr '\t\n' '/ ')）" >&2
    failures=$((failures + 1))
  else
    echo "OK   $name"
  fi
  cut -f5 "$work/rows.txt" >> "$work/suites.txt"
done < "$required"
[ "$count" -gt 0 ] || fail '必須の check の一覧が空'
awk -F'\t' 'NR == FNR { suites[$1] = 1; next } ($5 in suites) && !($2 == "completed" && $3 == "success")' "$work/suites.txt" "$work/actions.txt" > "$work/others.txt"
if [ -s "$work/others.txt" ]; then
  echo "FAIL 同じ CI の実行に、success でない check がある: $(cut -f1 "$work/others.txt" | sort -u | tr '\n' ';')" >&2
  failures=$((failures + 1))
fi
[ "$failures" -eq 0 ] || fail "CI が全て成功した commit ではない（$failures 件）"

if [ "$on_main" = yes ]; then
  status="$(gh api "repos/$repository/compare/$sha...main" --jq .status | tr -d '\r')" || fail 'main との関係を読めない'
  case "$status" in
    ahead | identical) echo 'OK   main に入っている' ;;
    *) fail "main に入っていない commit（$status）。正式の納品物は main の commit から作る" ;;
  esac
fi
echo "CI checks PASS（$count 件の必須の check）"
