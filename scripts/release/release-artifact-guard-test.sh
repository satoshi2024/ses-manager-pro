#!/usr/bin/env bash
# release-artifact-guard.sh の自己検査（ENT-AWS-P01）。JDK の jar で小さい JAR を作り、欠陥ごとに FAIL になることを確かめる。
# docker・network・maven は使わない。
#   bash scripts/release/release-artifact-guard-test.sh
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
guard="$here/release-artifact-guard.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# JDK（Windows では native）へ渡す path
native() {
  if command -v cygpath > /dev/null 2>&1; then cygpath -m "$1"; else printf '%s' "$1"; fi
}

manifest_ok='Manifest-Version: 1.0
SES-Release-Artifact: true
SES-Product-Version: 1.0.0-TEST
SES-Product-Commit: 0123456789ab
'

tree="$work/tree"
classes="$tree/BOOT-INF/classes"
allowlist="$work/allowlist.txt"

# 正しい release の JAR の中身と、それに合う許可表
new_tree() {
  rm -rf "$tree"
  mkdir -p "$classes/db/migration" "$classes/db/migration-prod" "$tree/BOOT-INF/lib" "$classes/com/ses/config" "$tree/META-INF"
  printf 'spring:\n  a: 1 # .kiro/specs\n' > "$classes/application.yml"
  echo 'b: 1' > "$classes/application-prod.yml"
  echo 'c=1' > "$classes/messages.properties"
  echo 'select 1;' > "$classes/db/migration/V1__create_tables.sql"
  echo 'select 1;' > "$classes/db/migration-prod/R__update_admin_password_bcrypt.sql"
  printf '\312\376com/ses/SesManagerApplication\000' > "$classes/com/ses/SesManagerApplication.class"
  echo x > "$classes/com/ses/config/ReleaseArtifactProfileGuard.class"
  echo x > "$tree/META-INF/spring.factories"
  echo x > "$tree/BOOT-INF/lib/mysql-connector-j-8.3.0.jar"
  printf '%s' "$manifest_ok" > "$work/manifest.txt"
  printf '# 自己検査の許可表\nkiro 1 BOOT-INF/classes/application.yml  # 行末の comment\n' > "$allowlist"
}

pack() {
  rm -f "$work/app.jar"
  jar --create --no-compress --file "$(native "$work/app.jar")" --manifest "$(native "$work/manifest.txt")" -C "$(native "$tree")" .
}

cases=0
mismatched=0
# run <名前> <PASS|FAIL の行に要る文言> [guard の引数...]
run() {
  local name="$1" expect="$2" rc=0
  shift 2
  cases=$((cases + 1))
  pack
  PATH="${STUB_PATH:+$STUB_PATH:}$PATH" bash "$guard" "$work/app.jar" --allowlist "$allowlist" "$@" > "$work/out.txt" 2>&1 || rc=$?
  if [ "$expect" = PASS ]; then
    if [ "$rc" -eq 0 ] && grep -q 'release artifact guard PASS' "$work/out.txt"; then echo "OK [positive] $name"; return; fi
  elif [ "$rc" -eq 1 ] && grep -F 'FAIL ' "$work/out.txt" | grep -qF -- "$expect"; then
    echo "OK [negative] $name"
    return
  fi
  echo "NG $name (rc=$rc, expect=$expect)"
  sed 's/^/    /' "$work/out.txt"
  mismatched=$((mismatched + 1))
}

new_tree; run '正しい release の JAR' PASS
new_tree; run '期待した commit' PASS --commit 0123456789ab

# 1. 開発用の資産と設定 file
new_tree; mkdir "$classes/db/migration-dev"; echo x > "$classes/db/migration-dev/V100__seed.sql"; run '開発の seed の SQL' 'db/migration-dev/'
new_tree; mkdir -p "$tree/META-INF/maven/com.ses"; echo x > "$tree/META-INF/maven/com.ses/pom.xml"; run 'pom.xml' 'META-INF/maven/'
new_tree; echo x > "$tree/BOOT-INF/lib/h2-2.2.224.jar"; run 'H2' 'h2-'
new_tree; echo x > "$tree/BOOT-INF/lib/httpcore5-h2-5.2.5.jar"; run 'HTTP/2 の library（H2 ではない）' PASS
new_tree; echo x > "$tree/BOOT-INF/lib/spring-boot-devtools-3.3.5.jar"; run 'devtools' 'spring-boot-devtools'
new_tree; echo x > "$tree/BOOT-INF/lib/lombok-1.18.34.jar"; run 'lombok' 'lombok-'
new_tree; mkdir -p "$classes/.kiro/specs"; echo x > "$classes/.kiro/specs/a.md"; run '内部の文書' '資産（(^|/)\.kiro(/|$)）'
new_tree; mkdir -p "$classes/static/lib"; echo '{}' > "$classes/static/lib/app.js.map"; run 'source map' '資産（\.map$）'
for configuration in application-dev.yml application-test.yml application-local.yaml application.properties bootstrap.yml config/application.yml; do
  new_tree; mkdir -p "$classes/config"; echo x > "$classes/$configuration"; run "許可していない設定 $configuration" '設定 file が許可の一覧と違う'
done
for configuration in application.yml application-prod.yml; do
  new_tree; rm "$classes/$configuration"; run "設定 $configuration が無い" '設定 file が許可の一覧と違う'
done

# 2. MANIFEST
new_tree; printf '%s' "$manifest_ok" | grep -v SES-Release-Artifact > "$work/manifest.txt"
run '印が無い（既定の package）' 'release の JAR の印'
new_tree; printf '%s' "$manifest_ok" | sed 's/Artifact: true/Artifact: false/' > "$work/manifest.txt"
run '印が false' 'release の JAR の印'
new_tree; printf '%s' "$manifest_ok" | grep -v SES-Product-Version > "$work/manifest.txt"
run '版が無い' 'SES-Product-Version'
new_tree; printf '%s' "$manifest_ok" | sed 's/1.0.0-TEST/${revision}/' > "$work/manifest.txt"
run '版が展開されていない' 'SES-Product-Version'
new_tree; printf '%s' "$manifest_ok" | sed 's/0123456789ab/unknown/' > "$work/manifest.txt"
run 'commit が unknown のまま' 'SES-Product-Commit が commit の hash でない'
new_tree; run '期待と違う commit' 'SES-Product-Commit が期待と違う' --commit fedcba987654

# 3. 納品に要る資産
for missing in messages.properties db/migration/V1__create_tables.sql db/migration-prod/R__update_admin_password_bcrypt.sql \
  com/ses/SesManagerApplication.class com/ses/config/ReleaseArtifactProfileGuard.class; do
  new_tree; rm "$classes/$missing"; run "必要な資産 $missing が無い" "納品に要る資産が無い: BOOT-INF/classes/$missing"
done
new_tree; rm "$tree/META-INF/spring.factories"
run '必要な資産 spring.factories が無い（起動の守りが登録されない）' '納品に要る資産が無い: META-INF/spring.factories'

# 4. 内部の文字列（許可表）
added='許可表に無い（種類 件数 path）: '
removed='減ったなら表を直す（種類 件数 path）: '
new_tree; echo 'd: .kiro/x' >> "$classes/application-prod.yml"; run '.kiro/ が別の file に増えた（yml）' "${added}kiro 1 BOOT-INF/classes/application-prod.yml"
new_tree; echo '# .kiro/y' >> "$classes/application.yml"; run '.kiro/ が許可した file で増えた' "${added}kiro 2 BOOT-INF/classes/application.yml"
new_tree; printf 'x\001.kiro/a\002.kiro/b\003' > "$classes/com/ses/config/ReleaseArtifactProfileGuard.class"
run '.kiro/ が class に増えた（1行に2件）' "${added}kiro 2 BOOT-INF/classes/com/ses/config/ReleaseArtifactProfileGuard.class"
for extension in html js sql json css; do
  new_tree; mkdir -p "$classes/static"; echo '.kiro/z' > "$classes/static/a.$extension"; run ".kiro/ が $extension に増えた" "${added}kiro 1 BOOT-INF/classes/static/a.$extension"
done
new_tree; printf 'e=C:%sUsers%ssomeone\n' '\' '\' >> "$classes/messages.properties"; run 'C:\Users（messages）' "${added}users 1 BOOT-INF/classes/messages.properties"
new_tree; printf 'e: "C:%sUsers%ssomeone"\n' '\\' '\\' >> "$classes/application-prod.yml"; run 'C:\\Users（yml の escape）' "${added}users 1 BOOT-INF/classes/application-prod.yml"
new_tree; mkdir -p "$classes/static"; echo 'var p = "C:/Users/someone";' > "$classes/static/a.js"; run 'C:/Users（js）' "${added}users 1 BOOT-INF/classes/static/a.js"
new_tree; echo 'f: dev-only-change-this' >> "$classes/application.yml"; run '開発の既定値' "${added}dev-only 1 BOOT-INF/classes/application.yml"
new_tree; printf 'spring:\n  a: 1\n' > "$classes/application.yml"; run '減った（表を直していない）' "${removed}kiro 1 BOOT-INF/classes/application.yml"
new_tree; printf 'spring:\n  a: 1 # .kiro/ .kiro/\n' > "$classes/application.yml"; echo 'kiro 3 BOOT-INF/classes/application.yml' > "$allowlist"
run '減った（件数が表より少ない）' "${removed}kiro 3 BOOT-INF/classes/application.yml"
new_tree; echo 'users 1 BOOT-INF/classes/none.js' >> "$allowlist"; run '表に無い file の行' "${removed}users 1 BOOT-INF/classes/none.js"

# 数え方が壊れた時に「0件」と取り違えない
new_tree; echo 'a: 1 # .kiro/' > "$classes/application.yml"; run 'canary の文字列が無い' 'canary「spring:」'
mkdir -p "$work/broken"
printf '#!/bin/sh\ncase "$1" in -raoFZ) echo "grep: broken" >&2; exit 2 ;; esac\nexec %s "$@"\n' "$(command -v grep)" > "$work/broken/grep"
chmod +x "$work/broken/grep"
new_tree; STUB_PATH="$work/broken" run 'grep が失敗する' '文字列を数えられない（grep の終了 code 2）'

# 引数の誤り・JAR や許可表が無い時は PASS にしない
for arguments in "$work/none.jar" "$work/app.jar --allowlist $work/none.txt" "$work/app.jar --unknown"; do
  cases=$((cases + 1))
  rc=0
  # shellcheck disable=SC2086
  bash "$guard" $arguments > "$work/out.txt" 2>&1 || rc=$?
  if [ "$rc" -eq 2 ]; then
    echo "OK [negative] 引数の誤り: ${arguments//$work\//}"
  else
    echo "NG 引数の誤りで rc=$rc: $arguments"
    mismatched=$((mismatched + 1))
  fi
done

echo "release-artifact-guard self-test: $cases cases, $mismatched mismatched"
[ "$mismatched" -eq 0 ]
