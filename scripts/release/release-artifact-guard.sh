#!/usr/bin/env bash
# 納品する JAR（mvn -Prelease package）の中身を開いて確かめる（ENT-AWS-P01。CI の release-artifact-guard）。
#
#   bash scripts/release/release-artifact-guard.sh <jar> [--commit <MANIFEST に期待する commit の短い hash>]
#
# 1. 開発用の資産（denylist）が1つも入っていない。設定 file は許可の一覧と一致する。
# 2. release の JAR の印・製品の版・commit が MANIFEST にある。
# 3. 納品に要る資産は残っている（除外の指定が広すぎないこと）。
# 4. 内部の文字列（.kiro/・C:\Users・dev-only-change-this）が、許可表（release-artifact-allowlist.txt の「種類・件数・path」）と一致する。
#    増えても減っても失敗する: 増えたら取り除くか理由を付けて表に足し、減ったら表を直す（緩んだままにしない）。
#
# 必要なもの: bash・unzip・grep・find（docker・network は使わない）。自己検査は release-artifact-guard-test.sh。
set -euo pipefail
# class は任意の byte 列なので、文字の符号化に左右されずに数える
export LC_ALL=C

DENYLIST=(
  '(^|/)db/migration-dev/'
  '(^|/)META-INF/maven/'
  '(^|/)h2-[^/]*\.jar$'
  '(^|/)spring-boot-devtools[^/]*\.jar$'
  '(^|/)lombok-[^/]*\.jar$'
  '(^|/)\.kiro(/|$)'
  '\.map$'
)

# Spring が読む設定 file。開発・試験の設定や config/ の下の設定を、名前を挙げずに拒む
CONFIGURATION_PATTERN='(^|/)(application|bootstrap)[^/]*\.(yml|yaml|properties)$'
CONFIGURATION_ALLOWED='BOOT-INF/classes/application-prod.yml
BOOT-INF/classes/application.yml'

REQUIRED=(
  'BOOT-INF/classes/messages.properties'
  'BOOT-INF/classes/db/migration/V1__create_tables.sql'
  'BOOT-INF/classes/db/migration-prod/R__update_admin_password_bcrypt.sql'
  'BOOT-INF/classes/com/ses/SesManagerApplication.class'
  'BOOT-INF/classes/com/ses/config/ReleaseArtifactProfileGuard.class'
  'META-INF/spring.factories'
)

failures=0
fail() {
  echo "FAIL $*"
  failures=$((failures + 1))
}
ok() {
  echo "OK   $*"
}

jar_file="${1:-}"
[ $# -gt 0 ] && shift
expected_commit=''
allowlist="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/release-artifact-allowlist.txt"
while [ $# -gt 0 ]; do
  case "$1" in
    --commit)
      expected_commit="${2:?--commit には値が要る}"
      shift 2
      ;;
    --allowlist)
      # 自己検査だけが使う
      allowlist="${2:?--allowlist には値が要る}"
      shift 2
      ;;
    *)
      echo "不明な引数: $1" >&2
      exit 2
      ;;
  esac
done
if [ -z "$jar_file" ] || [ ! -f "$jar_file" ]; then
  echo "使い方: release-artifact-guard.sh <jar> [--commit <hash>]（JAR が無い: '$jar_file'）" >&2
  exit 2
fi
if [ ! -f "$allowlist" ]; then
  echo "許可表が無い: $allowlist" >&2
  exit 2
fi

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
unzip -Z1 "$jar_file" | sort > "$work/entries.txt"
echo "release の JAR: $jar_file（$(wc -l < "$work/entries.txt" | tr -d ' ') 件）"

# 1. denylist と設定 file の許可の一覧
for pattern in "${DENYLIST[@]}"; do
  if grep -E -- "$pattern" "$work/entries.txt" > "$work/hit.txt"; then
    fail "納品する JAR に入れてはいけない資産（$pattern）: $(head -5 "$work/hit.txt" | tr '\n' ' ')"
  else
    ok "denylist $pattern は0件"
  fi
done
configurations="$(grep -E -- "$CONFIGURATION_PATTERN" "$work/entries.txt" || true)"
if [ "$configurations" = "$CONFIGURATION_ALLOWED" ]; then
  ok "設定 file は許可した2つだけ"
else
  fail "設定 file が許可の一覧と違う: $(printf '%s' "$configurations" | tr '\n' ' ')"
fi

# 2. MANIFEST（java の jar は CRLF で書く）
unzip -p "$jar_file" META-INF/MANIFEST.MF | tr -d '\r' > "$work/manifest.txt"
attribute() {
  sed -n "s/^$1: //p" "$work/manifest.txt" | head -1
}
if [ "$(attribute SES-Release-Artifact)" = 'true' ]; then
  ok "MANIFEST SES-Release-Artifact: true"
else
  fail "MANIFEST に release の JAR の印（SES-Release-Artifact: true）が無い（mvn -Prelease で作る）"
fi
version="$(attribute SES-Product-Version)"
if [ -n "$version" ] && ! printf '%s' "$version" | grep -q '[$]{'; then
  ok "MANIFEST SES-Product-Version: $version"
else
  fail "MANIFEST の SES-Product-Version が無いか展開されていない: '$version'"
fi
commit="$(attribute SES-Product-Commit)"
if ! printf '%s' "$commit" | grep -Eq '^[0-9a-f]{7,40}$'; then
  fail "MANIFEST の SES-Product-Commit が commit の hash でない: '$commit'（-Drelease.commit で渡す）"
elif [ -n "$expected_commit" ] && [ "$commit" != "$expected_commit" ]; then
  fail "MANIFEST の SES-Product-Commit が期待と違う: $commit（期待 $expected_commit）"
else
  ok "MANIFEST SES-Product-Commit: $commit"
fi

# 3. 納品に要る資産
for entry in "${REQUIRED[@]}"; do
  if grep -Fxq -- "$entry" "$work/entries.txt"; then
    ok "必要な資産 $entry"
  else
    fail "納品に要る資産が無い: $entry"
  fi
done

# 4. 内部の文字列。library（BOOT-INF/lib。第三者の JAR）を除く全ての file を数える（class・yml・messages・html・js・sql・json 等）。
# unzip の `*` が directory の区切りに当たるかは build によって違うため、BOOT-INF/classes/* では取り出さない（1件も数えずに通って
# しまう）。1階層の library だけを除いて取り出し、file の数を JAR の一覧と照合する。
mkdir "$work/files"
unzip -qq -o "$jar_file" -x 'BOOT-INF/lib/*' -d "$work/files"
extracted="$(find "$work/files" -type f | wc -l | tr -d ' ')"
listed="$(grep -cvE '^BOOT-INF/lib/|/$' "$work/entries.txt" || true)"
if [ "$extracted" -gt 0 ] && [ "$extracted" = "$listed" ]; then
  ok "文字列を数える file: $extracted 件（JAR の一覧と一致）"
else
  fail "文字列を数える file が JAR の一覧と違う: $extracted 件（一覧 $listed 件）"
fi

# occurrences <出力の file> <文字列>...: 「件数 path」。grep の終了 code は 0=あり・1=なし・2以上=失敗で、失敗を0件と取り違えない
occurrences() {
  local out="$1" rc=0 text patterns=()
  shift
  for text in "$@"; do patterns+=(-e "$text"); done
  (cd "$work/files" && grep -raoFZ "${patterns[@]}" .) > "$work/matches.bin" || rc=$?
  if [ "$rc" -gt 1 ]; then
    fail "文字列を数えられない（grep の終了 code $rc）: $*"
  fi
  tr '\0' '\t' < "$work/matches.bin" | cut -f1 | sed 's#^\./##' | sort | uniq -c | awk '{ print $1, $2 }' > "$out"
}
# canary: 必ずある文字列を同じ方法で数え、数え方が壊れていないことを確かめる（class と yml）
for canary in 'SesManagerApplication|BOOT-INF/classes/com/ses/SesManagerApplication.class' 'spring:|BOOT-INF/classes/application.yml'; do
  occurrences "$work/canary.txt" "${canary%%|*}"
  if grep -qE "^[1-9][0-9]* ${canary#*|}$" "$work/canary.txt"; then
    ok "canary「${canary%%|*}」を ${canary#*|} で数えられる"
  else
    fail "canary「${canary%%|*}」を ${canary#*|} で数えられない（数え方が壊れている）"
  fi
done

: > "$work/actual.txt"
record() {
  local key="$1"
  shift
  occurrences "$work/found.txt" "$@"
  awk -v key="$key" '{ print key, $1, $2 }' "$work/found.txt" >> "$work/actual.txt"
}
record kiro '.kiro/'
record users 'C:\Users' 'C:\\Users' 'C:/Users'
record dev-only 'dev-only-change-this'
sort -o "$work/actual.txt" "$work/actual.txt"
tr -d '\r' < "$allowlist" | sed -e 's/[[:space:]]*#.*$//' -e '/^[[:space:]]*$/d' | sort > "$work/allowed.txt"
for key in kiro users dev-only; do
  awk -v key="$key" '$1 == key { sum += $2; files++ } END { printf "     内部の文字列（%s）: %d 件（%d file）\n", key, sum, files }' "$work/actual.txt"
done
comm -13 "$work/allowed.txt" "$work/actual.txt" > "$work/added.txt"
comm -23 "$work/allowed.txt" "$work/actual.txt" > "$work/removed.txt"
if [ ! -s "$work/added.txt" ] && [ ! -s "$work/removed.txt" ]; then
  ok "内部の文字列は許可表と一致"
else
  [ ! -s "$work/added.txt" ] || fail "内部の文字列が許可表に無い（種類 件数 path）: $(tr '\n' ';' < "$work/added.txt")"
  [ ! -s "$work/removed.txt" ] || fail "許可表の行が実際と違う。減ったなら表を直す（種類 件数 path）: $(tr '\n' ';' < "$work/removed.txt")"
fi

if [ "$failures" -gt 0 ]; then
  echo "release artifact guard FAIL（$failures 件）"
  exit 1
fi
echo "release artifact guard PASS"
