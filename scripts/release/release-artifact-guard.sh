#!/usr/bin/env bash
# 納品する JAR（mvn -Prelease package）の中身を開いて確かめる（ENT-AWS-P01。CI の release-artifact-guard）。
#
#   bash scripts/release/release-artifact-guard.sh <jar> [--commit <MANIFEST に期待する commit の短い hash>]
#
# 1. 開発用の資産（denylist）が1つも入っていない。
# 2. release の JAR の印・製品の版・commit が MANIFEST にある。
# 3. 納品に要る資産は残っている（除外の指定が広すぎないこと）。
# 4. class・yml・messages に残る内部の文字列（.kiro/・C:\Users・dev-only-change-this）が今の数より増えていない。減らした時は
#    上限も下げる（増やさないための守りで、今の数が正しいという意味ではない）。
#
# 必要なもの: bash・unzip・grep・find（docker・network は使わない）。自己検査は release-artifact-guard-test.sh。
set -euo pipefail
# class は任意の byte 列なので、文字の符号化に左右されずに数える
export LC_ALL=C

# 4 の上限（2026-11-29 の main 84ac3953＋ENT-AWS-P01 の release の JAR で数えた値）。環境変数での上書きは自己検査だけが使う。
LIMIT_KIRO="${RELEASE_GUARD_LIMIT_KIRO:-13}"
LIMIT_USERS="${RELEASE_GUARD_LIMIT_USERS:-0}"
LIMIT_DEV_ONLY="${RELEASE_GUARD_LIMIT_DEV_ONLY:-11}"

DENYLIST=(
  '(^|/)db/migration-dev/'
  '(^|/)application-dev\.yml$'
  '(^|/)application-test\.yml$'
  '(^|/)META-INF/maven/'
  '(^|/)h2-[^/]*\.jar$'
  '(^|/)spring-boot-devtools[^/]*\.jar$'
  '(^|/)lombok-[^/]*\.jar$'
  '(^|/)\.kiro(/|$)'
  '\.map$'
)

REQUIRED=(
  'BOOT-INF/classes/application.yml'
  'BOOT-INF/classes/application-prod.yml'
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
while [ $# -gt 0 ]; do
  case "$1" in
    --commit)
      expected_commit="${2:?--commit には値が要る}"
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

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
unzip -Z1 "$jar_file" > "$work/entries.txt"
echo "release の JAR: $jar_file（$(wc -l < "$work/entries.txt" | tr -d ' ') 件）"

# 1. denylist
for pattern in "${DENYLIST[@]}"; do
  if grep -E -- "$pattern" "$work/entries.txt" > "$work/hit.txt"; then
    fail "納品する JAR に入れてはいけない資産（$pattern）: $(head -5 "$work/hit.txt" | tr '\n' ' ')"
  else
    ok "denylist $pattern は0件"
  fi
done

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

# 4. 内部の文字列
# unzip の `*` が directory の区切りに当たるかは build によって違うため、BOOT-INF/classes/* では取り出さない（class を1件も数えずに
# 通ってしまう）。library（1階層）だけを除いて取り出し、数えた file の数を JAR の一覧と照合する。
mkdir "$work/classes"
unzip -qq -o "$jar_file" -x 'BOOT-INF/lib/*' -d "$work/classes"
find "$work/classes/BOOT-INF/classes" -type f \( -name '*.class' -o -name '*.yml' -o -name 'messages*.properties' \) -print0 > "$work/targets.bin"
targets="$(tr -cd '\0' < "$work/targets.bin" | wc -c | tr -d ' ')"
listed="$(grep -cE '^BOOT-INF/classes/(.*/)?([^/]+\.class|[^/]+\.yml|messages[^/]*\.properties)$' "$work/entries.txt" || true)"
if [ "$targets" -gt 0 ] && [ "$targets" = "$listed" ]; then
  ok "文字列を数える file: $targets 件（JAR の一覧と一致）"
else
  fail "文字列を数える file が JAR の一覧と違う: $targets 件（一覧 $listed 件）"
fi
count() {
  # grep は1件も無ければ1で終わる（xargs では 123）
  { xargs -0 grep -aohF -e "$1" < "$work/targets.bin" || true; } | wc -l | tr -d ' '
}
limited() {
  local text="$1" limit="$2" found
  found="$(count "$text")"
  if [ "$found" -gt "$limit" ]; then
    fail "内部の文字列「$text」が増えた: $found 件（上限 $limit）"
    xargs -0 grep -alF -e "$text" < "$work/targets.bin" | sed "s#^$work/classes/#  #" | head -20 || true
  else
    ok "内部の文字列「$text」は $found 件（上限 $limit）"
    if [ "$found" -lt "$limit" ]; then
      echo "     上限を $found に下げられる（release-artifact-guard.sh）"
    fi
  fi
}
limited '.kiro/' "$LIMIT_KIRO"
limited 'C:\Users' "$LIMIT_USERS"
limited 'dev-only-change-this' "$LIMIT_DEV_ONLY"

if [ "$failures" -gt 0 ]; then
  echo "release artifact guard FAIL（$failures 件）"
  exit 1
fi
echo "release artifact guard PASS"
