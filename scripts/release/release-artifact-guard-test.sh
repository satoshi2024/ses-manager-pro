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

# 正しい release の JAR の中身
new_tree() {
  local tree="$1"
  rm -rf "$tree"
  mkdir -p "$tree/BOOT-INF/classes/db/migration" "$tree/BOOT-INF/classes/db/migration-prod" "$tree/BOOT-INF/lib" \
    "$tree/BOOT-INF/classes/com/ses/config" "$tree/META-INF"
  echo 'a: 1 # .kiro/specs' > "$tree/BOOT-INF/classes/application.yml"
  echo 'b: 1' > "$tree/BOOT-INF/classes/application-prod.yml"
  echo 'c=1' > "$tree/BOOT-INF/classes/messages.properties"
  echo 'select 1;' > "$tree/BOOT-INF/classes/db/migration/V1__create_tables.sql"
  echo 'select 1;' > "$tree/BOOT-INF/classes/db/migration-prod/R__update_admin_password_bcrypt.sql"
  echo x > "$tree/BOOT-INF/classes/com/ses/SesManagerApplication.class"
  echo x > "$tree/BOOT-INF/classes/com/ses/config/ReleaseArtifactProfileGuard.class"
  echo x > "$tree/META-INF/spring.factories"
  echo x > "$tree/BOOT-INF/lib/mysql-connector-j-8.3.0.jar"
  printf '%s' "$manifest_ok" > "$work/manifest.txt"
}

pack() {
  rm -f "$work/app.jar"
  jar --create --no-compress --file "$(native "$work/app.jar")" --manifest "$(native "$work/manifest.txt")" -C "$(native "$work/tree")" .
}

cases=0
mismatched=0
# run <名前> <PASS|出力に要る文言> [guard の引数...]: 上限は自己検査用の値（.kiro/ 1件まで）
run() {
  local name="$1" expect="$2" rc=0
  shift 2
  cases=$((cases + 1))
  pack
  RELEASE_GUARD_LIMIT_KIRO=1 RELEASE_GUARD_LIMIT_USERS=0 RELEASE_GUARD_LIMIT_DEV_ONLY=0 \
    bash "$guard" "$work/app.jar" "$@" > "$work/out.txt" 2>&1 || rc=$?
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

tree="$work/tree"
classes="$tree/BOOT-INF/classes"
new_tree "$tree"; run '正しい release の JAR' PASS
new_tree "$tree"; run '期待した commit' PASS --commit 0123456789ab

new_tree "$tree"; mkdir "$classes/db/migration-dev"; echo x > "$classes/db/migration-dev/V100__seed.sql"
run '開発の seed の SQL' 'db/migration-dev/'
new_tree "$tree"; echo x > "$classes/application-dev.yml"; run '開発の設定' 'application-dev'
new_tree "$tree"; echo x > "$classes/application-test.yml"; run '試験の設定' 'application-test'
new_tree "$tree"; mkdir -p "$tree/META-INF/maven/com.ses"; echo x > "$tree/META-INF/maven/com.ses/pom.xml"; run 'pom.xml' 'META-INF/maven/'
new_tree "$tree"; echo x > "$tree/BOOT-INF/lib/h2-2.2.224.jar"; run 'H2' 'h2-'
new_tree "$tree"; echo x > "$tree/BOOT-INF/lib/spring-boot-devtools-3.3.5.jar"; run 'devtools' 'spring-boot-devtools'
new_tree "$tree"; echo x > "$tree/BOOT-INF/lib/lombok-1.18.34.jar"; run 'lombok' 'lombok-'
new_tree "$tree"; mkdir -p "$classes/.kiro/specs"; echo x > "$classes/.kiro/specs/a.md"; run '内部の文書' '.kiro'
new_tree "$tree"; mkdir -p "$classes/static/lib"; echo '{}' > "$classes/static/lib/app.js.map"; run 'source map' '.map'

new_tree "$tree"; printf '%s' "$manifest_ok" | grep -v SES-Release-Artifact > "$work/manifest.txt"
run '印が無い（既定の package）' 'release の JAR の印'
new_tree "$tree"; printf '%s' "$manifest_ok" | sed 's/Artifact: true/Artifact: false/' > "$work/manifest.txt"
run '印が false' 'release の JAR の印'
new_tree "$tree"; printf '%s' "$manifest_ok" | grep -v SES-Product-Version > "$work/manifest.txt"
run '版が無い' 'SES-Product-Version'
new_tree "$tree"; printf '%s' "$manifest_ok" | sed 's/1.0.0-TEST/${revision}/' > "$work/manifest.txt"
run '版が展開されていない' 'SES-Product-Version'
new_tree "$tree"; printf '%s' "$manifest_ok" | sed 's/0123456789ab/unknown/' > "$work/manifest.txt"
run 'commit が unknown のまま' 'SES-Product-Commit が commit の hash でない'
new_tree "$tree"; run '期待と違う commit' 'SES-Product-Commit が期待と違う' --commit fedcba987654

for missing in application.yml application-prod.yml messages.properties db/migration/V1__create_tables.sql \
  db/migration-prod/R__update_admin_password_bcrypt.sql com/ses/SesManagerApplication.class \
  com/ses/config/ReleaseArtifactProfileGuard.class; do
  new_tree "$tree"; rm "$classes/$missing"; run "必要な資産 $missing が無い" "納品に要る資産が無い: BOOT-INF/classes/$missing"
done

new_tree "$tree"; rm "$tree/META-INF/spring.factories"
run '必要な資産 spring.factories が無い（起動の守りが登録されない）' '納品に要る資産が無い: META-INF/spring.factories'

new_tree "$tree"; echo 'd: .kiro/x' >> "$classes/application-prod.yml"; run '.kiro/ が上限を超える（yml）' '内部の文字列「.kiro/」が増えた: 2'
new_tree "$tree"; printf '\001.kiro/a\002.kiro/b\003' > "$classes/com/ses/SesManagerApplication.class"
run '.kiro/ が上限を超える（class。1行に2件）' '内部の文字列「.kiro/」が増えた: 3'
new_tree "$tree"; printf 'e=C:\\Users\\someone\n' >> "$classes/messages.properties"; run 'C:\Users（messages）' '内部の文字列「C:\Users」が増えた: 1'
new_tree "$tree"; echo 'f: dev-only-change-this' >> "$classes/application.yml"; run '開発の既定値' '内部の文字列「dev-only-change-this」が増えた: 1'
new_tree "$tree"; echo 'a: 1' > "$classes/application.yml"; run '上限より少なくても通る' PASS

# 引数の誤り・JAR が無い時は PASS にしない
cases=$((cases + 1))
if bash "$guard" "$work/none.jar" > "$work/out.txt" 2>&1; then
  echo 'NG JAR が無いのに成功した'
  mismatched=$((mismatched + 1))
else
  echo 'OK [negative] JAR が無い'
fi

echo "release-artifact-guard self-test: $cases cases, $mismatched mismatched"
[ "$mismatched" -eq 0 ]
