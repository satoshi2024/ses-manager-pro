#!/usr/bin/env bash
# 納品物を作る commit で、CI（.github/workflows/ci.yml の実行）が全て success であることを確かめる（ENT-AWS-P8・P8c）。
# GitHub の API を gh で読むだけで、何も書かない（release.yml の build の job の permissions は contents: read と actions: read）。
#
#   GH_TOKEN=<読むだけの token> bash scripts/release/require-ci-success.sh <owner/repository> <40 桁の commit> [--on-main]
#
# 1. ci.yml の workflow の番号を /actions/workflows/ci.yml から読み、その workflow の、その commit の実行
#    （/actions/workflows/<番号>/runs?head_sha=）から、この repository の物（fork でない物）を選ぶ。実行の path の書き方
#    （@ と ref が付くか）には依らない。応答に別の workflow の番号の実行が混ざっても使わない。--on-main の時は、main への push で
#    動いた物だけを選ぶ。複数あれば一番新しい物（re-run は同じ実行の次の試行なので、その結果が使われる）。その実行が完了し、
#    success でなければ失敗する。
# 2. その実行の job（/actions/runs/<id>/jobs。最後の試行の物）に、scripts/release/required-checks.txt の名前が全てあり、completed・
#    success である。同じ名前が複数あれば全て success でなければならない。一覧に無い job（CI に後から足された物）も、completed・success
#    でなければ失敗する（skipped も拒む）。
# 3. --on-main: この commit が main に入っている（正式の納品物は、main に入った commit からだけ作る）。
# CI がまだ終わっていない時も失敗する。その時は CI の完了を待ってから、release の実行を re-run する。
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
[ $# -le 3 ] || fail "知らない指定: $4"
required="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/required-checks.txt"
[ -f "$required" ] || fail '必須の check の一覧が無い'
workflow=.github/workflows/ci.yml
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# ---- 1. ci.yml の workflow の番号と、その workflow の実行（番号・起動の仕方・branch・repository・状態・結果。tab 区切り。
#         空の欄を作らない）
workflow_id="$(gh api "repos/$repository/actions/workflows/${workflow##*/}" --jq '.id | tostring' | tr -d '\r')" \
  || fail "$workflow の workflow を読めない（token の権限 actions: read と、default の branch に ci.yml があることを確かめる）"
[[ "$workflow_id" =~ ^[1-9][0-9]*$ ]] || fail "$workflow の workflow の番号が読めない（${workflow_id:-空}）"
gh api --paginate "repos/$repository/actions/workflows/$workflow_id/runs?head_sha=$sha&per_page=100" \
  --jq ".workflow_runs[] | select(.workflow_id == $workflow_id) | [(.id | tostring), .event, (.head_branch // \"none\"), (.head_repository.full_name // \"none\"), .status, (.conclusion // \"none\")] | join(\"\\t\")" \
  > "$work/runs.txt" || fail 'CI の実行を読めない（commit と token の権限 actions: read を確かめる）'
tr -d '\r' < "$work/runs.txt" | awk -F'\t' -v repository="$repository" -v main="$on_main" \
  'NF == 6 && $1 ~ /^[0-9]+$/ && $4 == repository && (main == "no" || ($2 == "push" && $3 == "main"))' | sort -t'	' -k1,1n > "$work/candidates.txt"
if [ ! -s "$work/candidates.txt" ]; then
  if [ "$on_main" = yes ]; then
    fail "この commit に、main への push で動いた $workflow の実行が無い（main の CI が始まる前か、main に入っていない commit）"
  fi
  fail "この commit に $workflow の実行が無い"
fi
IFS='	' read -r run event branch _ status conclusion < <(tail -n 1 "$work/candidates.txt")
echo "OK   $workflow の実行 $run（$event・$branch）"
[ "$status" = completed ] || fail "$workflow の実行 $run が終わっていない（$status）。CI の完了を待ってから re-run する"
[ "$conclusion" = success ] || fail "$workflow の実行 $run が success でない（$conclusion）"

# ---- 2. その実行の job（名前・状態・結果）
gh api --paginate "repos/$repository/actions/runs/$run/jobs?per_page=100" \
  --jq '.jobs[] | [.name, .status, (.conclusion // "none")] | join("\t")' \
  > "$work/jobs.txt" || fail "$workflow の実行 $run の job を読めない"
tr -d '\r' < "$work/jobs.txt" | awk -F'\t' 'NF == 3' > "$work/rows-all.txt"
[ -s "$work/rows-all.txt" ] || fail "$workflow の実行 $run に job が無い"

failures=0
count=0
: > "$work/names.txt"
while IFS= read -r name || [ -n "$name" ]; do
  name="${name%$'\r'}"
  case "$name" in '' | \#*) continue ;; esac
  count=$((count + 1))
  printf '%s\n' "$name" >> "$work/names.txt"
  awk -F'\t' -v name="$name" '$1 == name' "$work/rows-all.txt" > "$work/rows.txt"
  if [ ! -s "$work/rows.txt" ]; then
    echo "FAIL check が無い: $name" >&2
    failures=$((failures + 1))
  elif awk -F'\t' '!($2 == "completed" && $3 == "success") { bad = 1 } END { exit !bad }' "$work/rows.txt"; then
    echo "FAIL check が success でない: $name（$(cut -f2,3 "$work/rows.txt" | tr '\t\n' '/ ')）" >&2
    failures=$((failures + 1))
  else
    echo "OK   $name"
  fi
done < "$required"
[ "$count" -gt 0 ] || fail '必須の check の一覧が空'
awk -F'\t' 'NR == FNR { listed[$0] = 1; next } !($1 in listed) && !($2 == "completed" && $3 == "success")' "$work/names.txt" "$work/rows-all.txt" > "$work/others.txt"
if [ -s "$work/others.txt" ]; then
  echo "FAIL 同じ CI の実行に、success でない job がある: $(cut -f1 "$work/others.txt" | sort -u | tr '\n' ';')" >&2
  failures=$((failures + 1))
fi
[ "$failures" -eq 0 ] || fail "CI が全て成功した commit ではない（$failures 件）"

# ---- 3. main に入っている
if [ "$on_main" = yes ]; then
  status="$(gh api "repos/$repository/compare/$sha...main" --jq .status | tr -d '\r')" || fail 'main との関係を読めない'
  case "$status" in
    ahead | identical) echo 'OK   main に入っている' ;;
    *) fail "main に入っていない commit（$status）。正式の納品物は main の commit から作る" ;;
  esac
fi
echo "CI checks PASS（$workflow の実行 $run・$count 件の必須の check）"
