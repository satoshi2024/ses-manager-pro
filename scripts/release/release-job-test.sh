#!/usr/bin/env bash
# release の job の入口の試験（ENT-AWS-P8）: resolve-release-inputs.sh（版・commit・種類）と require-ci-success.sh（CI の check）。
# GitHub の API は呼ばない。PATH の先頭に置いた偽の gh が、API の形の JSON を本物の jq で --jq の式に通して返し、呼ばれ方を記録する。
# jq が無い環境では、試験をせずに成功にせず、理由を出して失敗する（CI の ubuntu には jq がある）。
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

# ---- 2. require-ci-success.sh（偽の gh。GitHub の API の JSON を、本物の jq で --jq の式に通す）
# gh の --jq の式そのものを試すため、jq が無い環境では試験をせずに成功にしない
if ! command -v jq > /dev/null 2>&1 || ! printf '{"a":["x"]}' | jq -r '.a[]' 2> /dev/null | grep -qx x; then
  echo 'FAIL jq が無い。require-ci-success.sh の gh の --jq の式を、本物の jq で試せない（Linux は apt の jq、Windows は jq を PATH に置く）'
  exit 1
fi
mkdir -p "$work/bin" "$work/api"
cat > "$work/bin/gh" << 'FAKE_GH'
#!/usr/bin/env bash
# 偽の gh: 引数を記録し、API の path に当たる JSON（$FAKE_API の下）を、本物の jq で --jq の式に通して返す
printf '%s\n' "$*" >> "$FAKE_LOG"
[ "${1:-}" = api ] || { echo "unexpected: $*" >&2; exit 2; }
shift
[ "${1:-}" != --paginate ] || shift
endpoint="$1"
[ "${2:-}" = --jq ] && [ $# -eq 3 ] || { echo "unexpected: $*" >&2; exit 2; }
case "$endpoint" in
  */actions/workflows/ci.yml) file=workflow.json; [ "${FAKE_FAIL:-}" != workflow ] || { echo 'HTTP 404: Not Found' >&2; exit 1; } ;;
  # 読んだ workflow の番号の実行だけを返す（違う番号で読めば、file が無く 404 になる）
  */actions/workflows/*/runs\?head_sha=*)
    file="runs-$(printf '%s' "$endpoint" | sed 's#.*/actions/workflows/\([^/]*\)/runs.*#\1#').json"
    [ "${FAKE_FAIL:-}" != runs ] || { echo 'HTTP 403: Resource not accessible by integration' >&2; exit 1; }
    ;;
  */actions/runs/*/jobs\?per_page=100)
    file="jobs-$(printf '%s' "$endpoint" | sed 's#.*/actions/runs/\([0-9]*\)/jobs.*#\1#').json"
    [ "${FAKE_FAIL:-}" != jobs ] || { echo 'HTTP 404: Not Found' >&2; exit 1; }
    ;;
  */compare/*) file=compare.json; [ "${FAKE_FAIL:-}" != compare ] || { echo 'HTTP 404: Not Found' >&2; exit 1; } ;;
  *) echo "unexpected: $endpoint" >&2; exit 2 ;;
esac
[ -f "$FAKE_API/$file" ] || { echo "HTTP 404: Not Found ($file)" >&2; exit 1; }
# Windows の gh は CRLF で出すことがある
jq -r "$3" < "$FAKE_API/$file" | sed 's/$/\r/'
FAKE_GH
chmod +x "$work/bin/gh"
export FAKE_LOG="$work/gh.log" FAKE_API="$work/api"
required=()
while IFS= read -r line || [ -n "$line" ]; do
  case "$line" in '' | \#*) continue ;; esac
  required+=("$line")
done < "$here/required-checks.txt"
repo=owner/repository
first="${required[0]}"
# ci.yml の workflow の番号（/actions/workflows/ci.yml の応答）と、別の workflow の番号
workflow_id=161803
other_workflow_id=271828
workflow() {
  printf '{"id": %s, "node_id": "W_x", "name": "CI", "path": ".github/workflows/ci.yml", "state": "active"}\n' "$1" > "$FAKE_API/workflow.json"
}
# run_json <番号> <起動の仕方> <branch> <状態> <結果> [path] [repository] [workflow の番号]: workflow の実行の 1 件（API の形）
run_json() {
  local conclusion='null'
  [ "$5" = null ] || conclusion="\"$5\""
  printf '{"id": %s, "name": "CI", "workflow_id": %s, "path": "%s", "event": "%s", "head_branch": "%s", "head_sha": "%s", "status": "%s", "conclusion": %s, "run_attempt": 1, "head_repository": {"full_name": "%s"}}' \
    "$1" "${8:-$workflow_id}" "${6:-.github/workflows/ci.yml}" "$2" "$3" "$sha" "$4" "$conclusion" "${7:-$repo}"
}
# runs <実行の JSON...>: ci.yml の workflow の /actions/workflows/<番号>/runs?head_sha= の応答
runs() {
  local IFS=,
  printf '{"total_count": %d, "workflow_runs": [%s]}\n' "$#" "$*" > "$FAKE_API/runs-$workflow_id.json"
}
# jobs <実行の番号> [名前=状態/結果 ...]: 必須の job を全て success で書き、引数で足すか置き換える（-名前 で除く）
jobs() {
  local id="$1" name items=() conclusion
  shift
  declare -A rows=()
  for name in "${required[@]}"; do rows["$name"]="completed/success"; done
  for name in "$@"; do
    case "$name" in
      -*) unset 'rows[${name#-}]' ;;
      *) rows["${name%%=*}"]="${name#*=}" ;;
    esac
  done
  for name in "${!rows[@]}"; do
    conclusion="${rows[$name]#*/}"
    [ "$conclusion" = null ] || conclusion="\"$conclusion\""
    items+=("$(printf '{"id": %d, "run_id": %s, "name": "%s", "status": "%s", "conclusion": %s}' "${#items[@]}" "$id" "$name" "${rows[$name]%%/*}" "$conclusion")")
  done
  local IFS=,
  printf '{"total_count": %d, "jobs": [%s]}\n' "${#items[@]}" "${items[*]}" > "$FAKE_API/jobs-$id.json"
}
compare() {
  printf '{"status": "%s", "ahead_by": 0, "behind_by": 0}\n' "$1" > "$FAKE_API/compare.json"
}
ci() {
  PATH="$work/bin:$PATH" GH_TOKEN=token-value-for-test bash "$here/require-ci-success.sh" "$@"
}
standard() {
  rm -f "$FAKE_API"/*.json
  workflow "$workflow_id"
  runs "$(run_json 501 push main completed success)"
  jobs 501
  compare ahead
}

standard
: > "$FAKE_LOG"
run '全ての必須の check が success' 0 "CI checks PASS（.github/workflows/ci.yml の実行 501・${#required[@]} 件の必須の check）" ci "$repo" "$sha"
lacks 'token を出さない' token-value-for-test
run 'main に入っている' 0 'main に入っている' ci "$repo" "$sha" --on-main
cases=$((cases + 1))
if grep -vE '^api (repos/owner/repository/actions/workflows/ci\.yml --jq \.id \| tostring|--paginate repos/owner/repository/actions/workflows/161803/runs\?head_sha=[0-9a-f]{40}&per_page=100 --jq .+|--paginate repos/owner/repository/actions/runs/[0-9]+/jobs\?per_page=100 --jq .+|repos/owner/repository/compare/[0-9a-f]{40}\.\.\.main --jq \.status)$' "$FAKE_LOG"; then
  echo 'NG gh は読むだけ（決めた 4 つの API の GET だけ）'
  mismatched=$((mismatched + 1))
else
  echo 'OK gh は読むだけ（決めた 4 つの API の GET だけ）'
fi
cases=$((cases + 1))
if grep -q '^api repos/owner/repository/actions/workflows/ci\.yml ' "$FAKE_LOG" \
  && grep -q '^api --paginate repos/owner/repository/actions/workflows/161803/runs?head_sha=' "$FAKE_LOG" \
  && ! grep -q 'actions/runs?head_sha=' "$FAKE_LOG"; then
  echo 'OK 実行は、読んだ workflow の番号で選ぶ（全ての workflow の実行の一覧を読まない）'
else
  echo 'NG 実行は、読んだ workflow の番号で選ぶ（全ての workflow の実行の一覧を読まない）'
  mismatched=$((mismatched + 1))
fi

# job の結果
standard; jobs 501 "-$first"
run '必須の check が無い' 1 "check が無い: $first" ci "$repo" "$sha"
standard; jobs 501 "$first=completed/failure"
run '必須の check が失敗' 1 "check が success でない: $first" ci "$repo" "$sha"
standard; jobs 501 "$first=completed/skipped"
run '必須の check が skipped' 1 "check が success でない: $first" ci "$repo" "$sha"
standard; jobs 501 "$first=in_progress/null"
run '必須の check が終わっていない' 1 "check が success でない: $first" ci "$repo" "$sha"
standard; jobs 501 'job added later=completed/failure'
run '同じ CI の実行の、一覧に無い job が失敗' 1 '同じ CI の実行に、success でない job がある: job added later' ci "$repo" "$sha"
standard; jobs 501 'job added later=completed/skipped'
run '同じ CI の実行の、一覧に無い job が skipped' 1 '同じ CI の実行に、success でない job がある' ci "$repo" "$sha"
standard; jobs 501 'job added later=completed/success'
run '一覧に無い job が success なら通る' 0 'CI checks PASS' ci "$repo" "$sha"
standard
jq --arg name "$first" '.jobs += [{"id": 99, "run_id": 501, "name": $name, "status": "completed", "conclusion": "failure"}] | .total_count += 1' \
  "$FAKE_API/jobs-501.json" > "$work/jobs.json" && mv "$work/jobs.json" "$FAKE_API/jobs-501.json"
run '同じ名前の job の 1 つが失敗' 1 "check が success でない: $first" ci "$repo" "$sha"
standard; printf '{"total_count": 0, "jobs": []}\n' > "$FAKE_API/jobs-501.json"
run 'job が 1 つも無い' 1 '実行 501 に job が無い' ci "$repo" "$sha"

# 実行の選び方
standard; runs "$(run_json 501 push main in_progress null)"
run 'ci.yml の実行が終わっていない' 1 '実行 501 が終わっていない（in_progress）。CI の完了を待ってから re-run する' ci "$repo" "$sha"
standard; runs "$(run_json 501 push main completed failure)"
run 'ci.yml の実行が失敗' 1 '実行 501 が success でない（failure）' ci "$repo" "$sha"
standard; runs "$(run_json 501 push main completed cancelled)"
run 'ci.yml の実行が取り消された' 1 '実行 501 が success でない（cancelled）' ci "$repo" "$sha"
standard; runs "$(run_json 600 push main completed success .github/workflows/release.yml "$repo" "$other_workflow_id")"
run '別の workflow の番号の実行だけ（ci.yml の物が無い）' 1 'この commit に .github/workflows/ci.yml の実行が無い' ci "$repo" "$sha"
standard; runs "$(run_json 600 push main completed success .github/workflows/ci.yml "$repo" "$other_workflow_id")"
run 'path が ci.yml でも、別の workflow の番号の実行は使わない' 1 'この commit に .github/workflows/ci.yml の実行が無い' ci "$repo" "$sha"
standard; runs "$(run_json 501 push main completed success)" "$(run_json 600 push main completed failure .github/workflows/release.yml "$repo" "$other_workflow_id")"
run '別の workflow の番号の、新しい実行の失敗は見ない' 0 'CI checks PASS（.github/workflows/ci.yml の実行 501' ci "$repo" "$sha"
standard; runs "$(run_json 501 push main completed success .github/workflows/ci.yml@refs/heads/main)"; jobs 501
run 'path に @ と ref が付いた形でも、workflow の番号で選ぶ' 0 'CI checks PASS（.github/workflows/ci.yml の実行 501' ci "$repo" "$sha" --on-main
standard; runs "$(run_json 501 push main completed success .github/workflows/ci.yml@0123456789abcdef0123456789abcdef01234567)"
run 'path に @ と commit が付いた形でも、workflow の番号で選ぶ' 0 'CI checks PASS' ci "$repo" "$sha"
standard; workflow "$other_workflow_id"
run '実行の一覧は、読んだ workflow の番号で読む（番号を決め打ちしない）' 1 'CI の実行を読めない' ci "$repo" "$sha"
standard; : > "$FAKE_LOG"
FAKE_FAIL=workflow run 'ci.yml の workflow を読めない' 1 '.github/workflows/ci.yml の workflow を読めない（token の権限 actions: read と、default の branch に ci.yml があることを確かめる）' ci "$repo" "$sha"
cases=$((cases + 1))
if grep -q '/runs' "$FAKE_LOG"; then
  echo 'NG workflow を読めない時は、実行の一覧を読まない'
  mismatched=$((mismatched + 1))
else
  echo 'OK workflow を読めない時は、実行の一覧を読まない'
fi
for bad in null '"ci"' 0 -5 1.5; do
  standard; printf '{"id": %s, "path": ".github/workflows/ci.yml"}\n' "$bad" > "$FAKE_API/workflow.json"
  run "workflow の番号の形（$bad）" 1 '.github/workflows/ci.yml の workflow の番号が読めない' ci "$repo" "$sha"
done
standard; printf '{"message": "Not Found"}\n' > "$FAKE_API/workflow.json"
run 'workflow の応答に番号が無い' 1 'workflow の番号が読めない（null）' ci "$repo" "$sha"
standard; runs "$(run_json 501 pull_request feature completed success .github/workflows/ci.yml someone/fork)"
run 'fork の実行は使わない' 1 'この commit に .github/workflows/ci.yml の実行が無い' ci "$repo" "$sha"
standard; runs "$(run_json 501 push main completed success)" "$(run_json 502 push main completed failure)"; jobs 502
run '新しい実行が失敗していれば、古い実行の成功では通さない' 1 '実行 502 が success でない' ci "$repo" "$sha"
standard; runs "$(run_json 502 push main completed failure)" "$(run_json 1001 push main completed success)"; jobs 1001
run '新しい実行（番号で比べる）が成功' 0 'CI checks PASS（.github/workflows/ci.yml の実行 1001' ci "$repo" "$sha"
standard; runs "$(run_json 701 pull_request feature completed success)"; jobs 701
run '手動の試しは pull request の実行でもよい' 0 'CI checks PASS（.github/workflows/ci.yml の実行 701' ci "$repo" "$sha"
run '正式の版は main への push の実行だけ' 1 'main への push で動いた .github/workflows/ci.yml の実行が無い' ci "$repo" "$sha" --on-main
standard; runs "$(run_json 501 push main completed success)" "$(run_json 702 pull_request feature completed failure)"; jobs 702
run '正式の版は、pull request の実行を見ない' 0 'CI checks PASS（.github/workflows/ci.yml の実行 501' ci "$repo" "$sha" --on-main
standard; runs "$(run_json 501 push feature completed success)"
run 'main でない branch への push は、正式の版に使わない' 1 'main への push で動いた' ci "$repo" "$sha" --on-main
standard; runs
run '実行が 1 つも無い' 1 'この commit に .github/workflows/ci.yml の実行が無い' ci "$repo" "$sha"

# main との関係
for status in identical:0:'main に入っている' diverged:1:'main に入っていない commit（diverged）' behind:1:'main に入っていない commit（behind）'; do
  standard; compare "${status%%:*}"
  rest="${status#*:}"
  run "main との関係（${status%%:*}）" "${rest%%:*}" "${rest#*:}" ci "$repo" "$sha" --on-main
done

# 読めない・指定の誤り
standard; FAKE_FAIL=compare run 'main との関係を読めない' 1 'main との関係を読めない' ci "$repo" "$sha" --on-main
standard; FAKE_FAIL=runs run '実行を読めない（権限）' 1 'CI の実行を読めない（commit と token の権限 actions: read を確かめる）' ci "$repo" "$sha"
standard; FAKE_FAIL=jobs run 'job を読めない' 1 '実行 501 の job を読めない' ci "$repo" "$sha"
standard
run '知らない指定' 1 '知らない指定' ci "$repo" "$sha" --force
run '指定が多い' 1 '知らない指定' ci "$repo" "$sha" --on-main extra
run 'repository の形' 1 'repository の指定が違う' ci 'owner/repo;x' "$sha"
run 'commit の形' 1 'commit が 40 桁の hash でない' ci "$repo" "${sha:0:12}"

echo "release job self-test: $cases cases, $mismatched mismatched"
[ "$mismatched" -eq 0 ]
