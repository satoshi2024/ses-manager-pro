#!/usr/bin/env bash
# 移行用の image（Dockerfile の target migrator）を build し、納品する JAR そのもので動きを確かめる（ENT-AWS-P2）。Docker が要る
# （CI の release-artifact-guard だけで動かす。Docker が無ければ失敗する）。
#
#   bash scripts/release/verify-migrator-image.sh <target の release の JAR>
#
# 1. image の設定  2. DB の無い条件の終了 code と出力  3. 実 MySQL での作成（途中の SIGTERM と作り直しを含む）・事後の確認・更新
# 4. 保全の記録の DB（別の instance）。class から動かす細かい条件の試験は MigratorMySqlTest（mysql shard）が行う。
# JAR の中の JAR（nested）から Java の変更（74.3）が見つかることは、ここでしか確かめられない。
# 秘密は全て使い捨ての乱数で、TLS の証明書もここで作る。docker の呼出しには全て上限時間を付ける。
set -euo pipefail

jar_file="${1:?使い方: verify-migrator-image.sh <target の release の JAR>}"
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
jar_name="$(basename "$jar_file")"
if [ ! -f "$root/target/$jar_name" ]; then
  echo "FAIL JAR が無い: $root/target/$jar_name" >&2
  exit 2
fi
for tool in openssl keytool python3 unzip; do
  if ! command -v "$tool" > /dev/null 2>&1; then
    echo "FAIL $tool が無い。確認を省いて成功にしない" >&2
    exit 2
  fi
done
if ! timeout 60 docker info > /dev/null 2>&1; then
  echo "FAIL Docker が無い。image の確認を省いて成功にしない" >&2
  exit 2
fi

# 実 MySQL の試験と同じ image（MySqlTestImages の既定。MySqlTestImagesTest と ReleaseBuildConfigurationTest が一致を確かめる）
mysql_image="mysql@sha256:a81d043930e51745522bd5c430961cf8286f0a23f0a9a2a6e0108f7ea71b0902"
image="ses-manager-pro-migrator:release-guard"
label="ses-migrator-guard=$$"
net="ses-migrator-guard-$$"
volume="ses-migrator-guard-tmp-$$"
work="$(mktemp -d)"
cleanup() {
  # 上限時間で client だけが止まり、container が残った時のため
  docker ps -aq --filter "label=$label" | xargs -r docker rm -fv > /dev/null 2>&1 || true
  docker volume rm -f "$volume" > /dev/null 2>&1 || true
  docker network rm "$net" > /dev/null 2>&1 || true
  rm -rf "$work"
}
trap cleanup EXIT

fail() {
  echo "FAIL $*"
  if [ -f "$work/out.txt" ]; then tail -60 "$work/out.txt"; fi
  exit 1
}
expect() {
  if [ "$2" != "$3" ]; then fail "$1: '$2'（期待 '$3'）"; fi
  echo "OK   $1: $2"
}
dk() {
  timeout -k 5 180 docker "$@"
}

timeout 900 docker build --target migrator --build-arg "APP_JAR=$jar_name" -t "$image" "$root"
jar_sha="$(sha256sum "$root/target/$jar_name" | cut -d' ' -f1)"

# ---- 1. image の設定
config() {
  dk image inspect --format "$1" "$image"
}
expect 'image の USER' "$(config '{{.Config.User}}')" 'ses:ses'
expect 'image の VOLUME' "$(config '{{range $path, $_ := .Config.Volumes}}{{println $path}}{{end}}' | tr -d '[:space:]')" '/tmp'
expect 'image の HEALTHCHECK' "$(config '{{if .Config.Healthcheck}}有り{{else}}無し{{end}}')" '無し'
expect 'image の port' "$(config '{{range $port, $_ := .Config.ExposedPorts}}{{println $port}}{{end}}' | tr -d '[:space:]')" ''
expect 'image の既定の命令' "$(config '{{json .Config.Cmd}}')" '["help"]'
expect 'image の ENTRYPOINT' "$(config '{{json .Config.Entrypoint}}')" \
  '["java","-XX:+UseContainerSupport","-XX:MaxRAMPercentage=75.0","-Duser.timezone=Asia/Tokyo","-Dfile.encoding=UTF-8","-Dloader.main=com.ses.migrator.MigratorMain","-cp","/app/app.jar","org.springframework.boot.loader.launch.PropertiesLauncher"]'
if config '{{range .Config.Env}}{{println .}}{{end}}' | grep -qE '^(JAVA_TOOL_OPTIONS|JDK_JAVA_OPTIONS|_JAVA_OPTIONS|CLASSPATH|LOADER_|SPRING_|FLYWAY_)'; then
  fail 'image の環境変数に、migrator が拒むものがある'
fi
expect '/app の中身' "$(dk run --rm --label "$label" --entrypoint ls "$image" -A /app | tr '\n' ' ' | sed 's/ $//')" 'app.jar rds-ca'
# RDS の証明書の truststore（公開の証明書だけ。root 所有・読取り専用）
truststore=(-keystore /app/rds-ca/rds-ca.p12 -storetype PKCS12 -storepass changeit)
expect 'truststore の owner と mode' "$(dk run --rm --label "$label" --entrypoint stat "$image" -c '%u:%g %a' /app/rds-ca/rds-ca.p12)" '0:0 444'
expect 'truststore の証明書の枚数' "$(dk run --rm --label "$label" --entrypoint keytool "$image" -list "${truststore[@]}" | grep -c trustedCertEntry)" '114'
expect 'truststore の東京 region の証明書' "$(dk run --rm --label "$label" --entrypoint keytool "$image" -list -v "${truststore[@]}" | grep -E '^Owner: ' | grep -oE 'Amazon RDS ap-northeast-1 Root CA (RSA2048|RSA4096|ECC384) G1' | sort | tr '\n' ';')" \
  'Amazon RDS ap-northeast-1 Root CA ECC384 G1;Amazon RDS ap-northeast-1 Root CA RSA2048 G1;Amazon RDS ap-northeast-1 Root CA RSA4096 G1;'
expect 'image の JAR' "$(dk run --rm --label "$label" --entrypoint sha256sum "$image" /app/app.jar | cut -d' ' -f1)" "$jar_sha"
dk volume create "$volume" > /dev/null
expect 'container の uid:gid' "$(dk run --rm --label "$label" --read-only --network none -v "$volume:/tmp" --entrypoint id "$image" -u):$(dk run --rm --label "$label" --read-only --network none -v "$volume:/tmp" --entrypoint id "$image" -g)" '10001:10001'

# ---- 秘密（使い捨ての乱数）と TLS の証明書
random() {
  openssl rand -hex 20
}
root_password="Rt9$(random)"
db_password="Mg7$(random)"
app_password="Ap5$(random)"
journal_password="Jn3$(random)"
admin_password="Zx8k$(random)"
printf '%s\n' "$root_password" "$db_password" "$app_password" "$journal_password" "$admin_password" > "$work/secrets.txt"
chmod 600 "$work/secrets.txt"
mkdir "$work/tls" "$work/certs"
openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj '/CN=ses-migrator-guard-ca' \
  -keyout "$work/tls/ca-key.pem" -out "$work/tls/ca.pem" 2> /dev/null
openssl req -newkey rsa:2048 -nodes -subj '/CN=ses-db' -keyout "$work/tls/server-key.pem" -out "$work/tls/server.csr" 2> /dev/null
printf 'subjectAltName=DNS:ses-db,DNS:ses-journal\n' > "$work/tls/server.ext"
openssl x509 -req -days 2 -in "$work/tls/server.csr" -CA "$work/tls/ca.pem" -CAkey "$work/tls/ca-key.pem" -CAcreateserial \
  -extfile "$work/tls/server.ext" -out "$work/tls/server-cert.pem" 2> /dev/null
rm -f "$work/tls/ca-key.pem" "$work/tls/server.csr"
chmod 755 "$work" "$work/tls" "$work/certs"
chmod 644 "$work"/tls/*
keytool -importcert -noprompt -alias ses-migrator-guard -file "$work/tls/ca.pem" -keystore "$work/certs/ca.p12" \
  -storetype PKCS12 -storepass changeit > /dev/null 2>&1
chmod 644 "$work/certs/ca.p12"

# env <file> <名前=値 …>: docker run の --env-file（値を命令の行に出さない）
env_file() {
  local file="$1"
  shift
  (umask 077 && printf '%s\n' "$@" > "$file")
}
app_url='jdbc:mysql://ses-db:3306/ses_manager_db?sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreUrl=file:/certs/ca.p12&trustCertificateKeyStoreType=PKCS12&trustCertificateKeyStorePassword=changeit&serverTimezone=Asia/Tokyo&connectTimeout=10000'
connection=("FLYWAY_URL=$app_url" 'FLYWAY_USER=ses_migrator' "FLYWAY_PASSWORD=$db_password")
# 接続するつもりの DB（引数で渡す。task definition の URL と一緒に貼り間違えないように、環境変数では渡せない）
expect=(--expect-host=ses-db --expect-schema=ses_manager_db)
env_file "$work/app.env" "${connection[@]}" "ADMIN_INITIAL_PASSWORD=$admin_password" "APP_DB_PASSWORD=$app_password"
env_file "$work/no-app.env" "${connection[@]}" "ADMIN_INITIAL_PASSWORD=$admin_password"
env_file "$work/no-admin.env" "${connection[@]}"

# 出力に秘密が、値・base64・URL・16進のどの形でも出ていないこと
no_secret() {
  python3 - "$work/secrets.txt" "$work/out.txt" << 'PY' || fail "$1: 出力に秘密の値がある"
import base64, sys, urllib.parse
out = open(sys.argv[2], 'rb').read().decode('utf-8', 'replace')
for secret in open(sys.argv[1]).read().split():
    raw = secret.encode()
    forms = [secret, base64.b64encode(raw).decode(), base64.b64encode(raw).decode().rstrip('='),
             base64.urlsafe_b64encode(raw).decode(), urllib.parse.quote(secret, safe=''), raw.hex(), raw.hex().upper()]
    if any(form in out for form in forms):
        sys.exit(1)
if '$2a$' in out or '$2b$' in out or '$2y$' in out:
    sys.exit(1)
PY
  if grep -qE ' (DEBUG|TRACE) |^\s+at [a-z]+\.|\.kiro|runbook' "$work/out.txt"; then
    # WARN の backup の lock の文だけは既存の callback が手順書の節を書く（この確認では出ない）
    fail "$1: 出力に DEBUG・stack・内部の文書名がある"
  fi
}
# result <python の式>: 最後の1行の証拠の JSON（変数 r）から値を取り出す
result() {
  python3 - "$work/out.txt" "$1" << 'PY'
import json, sys
last = open(sys.argv[1], encoding='utf-8').read().rstrip('\n').split('\n')[-1]
prefix = 'SES_MIGRATOR_RESULT '
if not last.startswith(prefix):
    sys.exit('最後の行が証拠の JSON ではない')
r = json.loads(last[len(prefix):])
print(eval(sys.argv[2], {'r': r}))
PY
}
# 終了 code だけでは区別できない理由（名前の解決の失敗と証明書の不一致はどちらも 8）を、証拠の文で確かめる
expect_message() {
  local message
  message="$(result 'r["message"]')"
  case "$message" in
    *"$2"*) echo "OK   $1 の理由: $2" ;;
    *) fail "$1 の理由: '$message'（期待 '$2'）" ;;
  esac
}
# migrator <期待の終了 code> <題名> <network> <env-file> <命令…>
migrator() {
  local expected="$1" title="$2" network="$3" file="$4" rc=0
  shift 4
  timeout -k 10 900 docker run --rm --init --label "$label" --read-only --network "$network" -v "$volume:/tmp" -v "$work/certs:/certs:ro" \
    --env-file "$file" "$image" "$@" > "$work/out.txt" 2>&1 || rc=$?
  expect "$title" "$rc" "$expected"
  expect "$title の証拠の終了 code" "$(result 'r["exitCode"]')" "$expected"
  no_secret "$title"
  # log の基盤が切る長さ（Fargate の awslogs では 16KB）の行が無く、検査は1項目1行
  if [ "$(LC_ALL=C awk '{ if (length($0) > m) m = length($0) } END { print m + 0 }' "$work/out.txt")" -ge 16000 ]; then
    fail "$title: 16KB を越える行がある"
  fi
}
# refused <題名> <追加の環境変数> : 在るだけで 2 で拒む
refused() {
  env_file "$work/refused.env" "${connection[@]}" "ADMIN_INITIAL_PASSWORD=$admin_password" "$2"
  migrator 2 "$1" none "$work/refused.env" migrate --mode=fresh "${expect[@]}"
}

# ---- 2. DB の無い条件
migrator 0 'help' none "$work/no-admin.env" help
expect '証拠の JAR' "$(result 'r["product"]["jarSha256"]')" "$jar_sha"
expect '証拠の印' "$(result 'r["product"]["releaseArtifact"]')" 'True'
migrator 2 '命令の誤り' none "$work/app.env" no-such-command
migrator 2 '引数の誤り' none "$work/app.env" migrate --mode=auto "${expect[@]}"
migrator 2 '接続するつもりの DB の引数が無い' none "$work/no-app.env" migrate --mode=fresh
migrator 2 '事後の確認を省く引数は無い' none "$work/app.env" migrate --mode=fresh --skip-verify=true "${expect[@]}"
migrator 2 '命令の引数から JVM の設定は渡せない' none "$work/app.env" -Dlogging.level.root=DEBUG migrate --mode=fresh "${expect[@]}"
refused 'FLYWAY_LOCATIONS' 'FLYWAY_LOCATIONS=classpath:db/migration-dev'
refused 'FLYWAY_BASELINE_ON_MIGRATE' 'FLYWAY_BASELINE_ON_MIGRATE=true'
refused 'SPRING_PROFILES_ACTIVE' 'SPRING_PROFILES_ACTIVE=prod'
refused 'JAVA_TOOL_OPTIONS' 'JAVA_TOOL_OPTIONS=-Dx=y'
refused 'JDK_JAVA_OPTIONS' 'JDK_JAVA_OPTIONS=-Dx=y'
refused 'LOADER_PATH' 'LOADER_PATH=/tmp'
refused 'EXPECTED_DB_HOST（引数へ移した）' 'EXPECTED_DB_HOST=ses-db'
migrator 3 '接続先の取違え（host）' none "$work/no-app.env" migrate --mode=fresh --expect-host=other-db --expect-schema=ses_manager_db
migrator 3 '接続先の取違え（port）' none "$work/no-app.env" migrate --mode=fresh --expect-host=ses-db:3307 --expect-schema=ses_manager_db
migrator 3 '接続先の取違え（schema）' none "$work/no-app.env" migrate --mode=fresh --expect-host=ses-db --expect-schema=other_db
migrator 4 '初期管理者の password が無い' none "$work/no-admin.env" migrate --mode=fresh "${expect[@]}"
migrator 8 '接続できない' none "$work/no-app.env" migrate --mode=fresh "${expect[@]}"
expect_message '接続できない' 'DB の host 名を解決できません'

# ---- 3. 実 MySQL（binlog・trigger の作成・日本時間・TLS の検証・root でない 14 の権限）
dk network create "$net" > /dev/null
env_file "$work/mysql.env" "MYSQL_ROOT_PASSWORD=$root_password"
start_mysql() {
  dk run -d --label "$label" --name "$1-$$" --network "$net" --network-alias "$1" --tmpfs /var/lib/mysql --env-file "$work/mysql.env" \
    -v "$work/tls:/tls:ro" "$mysql_image" --ssl-ca=/tls/ca.pem --ssl-cert=/tls/server-cert.pem --ssl-key=/tls/server-key.pem \
    --log-bin=ses-bin --log-bin-trust-function-creators=1 --innodb-flush-log-at-trx-commit=1 --sync-binlog=1 \
    --innodb-print-all-deadlocks=1 --require-secure-transport=ON > /dev/null
}
sql() {
  timeout -k 5 120 docker exec -i -e "MYSQL_PWD=$root_password" "$1-$$" mysql --protocol=TCP -h 127.0.0.1 -uroot -N -B
}
wait_mysql() {
  # 初期化の間の一時の server は TCP で受けない。TCP で問合せが通れば本番の server
  for _ in $(seq 1 60); do
    if echo 'SELECT 1;' | sql "$1" > /dev/null 2>&1; then return 0; fi
    sleep 3
  done
  dk logs "$1-$$" 2>&1 | tail -40
  fail "$1 の MySQL が起動しない"
}
timeout 600 docker pull -q "$mysql_image" > /dev/null
start_mysql ses-db
start_mysql ses-journal
wait_mysql ses-db
wait_mysql ses-journal
sql ses-db << SQL
SET GLOBAL time_zone = 'Asia/Tokyo';
CREATE DATABASE ses_manager_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER 'ses_migrator'@'%' IDENTIFIED BY '$db_password' REQUIRE SSL;
GRANT CREATE, ALTER, DROP, INDEX, REFERENCES, SELECT, INSERT, UPDATE, DELETE, CREATE TEMPORARY TABLES, CREATE ROUTINE, ALTER ROUTINE,
  EXECUTE, TRIGGER ON ses_manager_db.* TO 'ses_migrator'@'%';
CREATE USER 'ses_app'@'%' IDENTIFIED BY '$app_password' REQUIRE SSL;
GRANT SELECT, INSERT, UPDATE, DELETE ON ses_manager_db.* TO 'ses_app'@'%';
SQL

# 初回の作成の途中で SIGTERM（ECS の task の停止）を受けたら、実行中の1つを終え、次の変更を始めずに止めて、証拠を出して 6 で終わる
dk run -d --init --label "$label" --name "ses-migrate-$$" --read-only --network "$net" -v "$volume:/tmp" -v "$work/certs:/certs:ro" \
  --env-file "$work/app.env" "$image" migrate --mode=fresh --app-user=ses_app "${expect[@]}" > /dev/null
total="$(unzip -Z1 "$root/target/$jar_name" | grep -cE '^BOOT-INF/classes/db/migration/V[0-9_]+__.*\.(sql|class)$')"
started=''
for _ in $(seq 1 120); do
  dk logs "ses-migrate-$$" > "$work/out.txt" 2>&1
  if grep -q 'Migrating schema' "$work/out.txt"; then started=1; break; fi
  if [ "$(dk inspect --format '{{.State.Running}}' "ses-migrate-$$")" != 'true' ]; then break; fi
  sleep 1
done
if [ -z "$started" ]; then fail '初回の作成が変更を始めない'; fi
timeout 700 docker stop -t 600 "ses-migrate-$$" > /dev/null
dk logs "ses-migrate-$$" > "$work/out.txt" 2>&1
expect '初回の作成（途中で SIGTERM）の終了 code' "$(dk inspect --format '{{.State.ExitCode}}' "ses-migrate-$$")" '6'
if ! grep -q '停止の信号を受けました' "$work/out.txt"; then fail 'SIGTERM を受けた記録が無い（この確認が何も確かめていない）'; fi
expect_message 'SIGTERM' '次の変更を始めずに止めました'
expect 'SIGTERM の後の案内: 作り直す' "$(result 'r["recovery"]["recreateSchema"]')" 'True'
expect 'SIGTERM の後の案内: そのまま再実行しない' "$(result 'r["recovery"]["rerunAsIs"]')" 'False'
no_secret 'SIGTERM'
expect '失敗の行を残さない' "$(echo 'SELECT COUNT(*) FROM ses_manager_db.flyway_schema_history WHERE success = 0;' | sql ses-db)" '0'
applied="$(result 'r["schema"]["appliedVersioned"]')"
case "$applied$total" in *[!0-9]*) fail "適用した件数を読めない（$applied / $total）" ;; esac
if [ -z "$applied" ] || [ "$applied" -lt 1 ] || [ "$applied" -ge "$total" ]; then fail "途中で止まっていない（$applied / $total 件）"; fi
echo "OK   途中で止まった: $applied / $total 件"
# 途中の初回の作成は、そのままの再実行も、更新での続行も拒む。利用者の data が無いので作り直しを案内する
migrator 3 '途中の初回の作成の再実行' "$net" "$work/no-app.env" migrate --mode=fresh "${expect[@]}"
expect '途中の初回の作成の案内' "$(result 'r["recovery"]["recreateSchema"]')" 'True'
migrator 7 '途中の初回の作成の確認（まず確認を実行した時も同じ案内）' "$net" "$work/no-app.env" verify --mode=fresh "${expect[@]}"
expect '途中の初回の作成の確認の案内' "$(result 'r["recovery"]["recreateSchema"]')" 'True'
stopped="$(echo 'SELECT version FROM ses_manager_db.flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1;' | sql ses-db)"
migrator 3 '途中の初回の作成を更新で続ける' "$net" "$work/no-app.env" migrate --mode=upgrade "--from-version=$stopped" "${expect[@]}"
sql ses-db << SQL
DROP DATABASE ses_manager_db;
CREATE DATABASE ses_manager_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
SQL

# 初回の作成
migrator 0 '初回の作成' "$net" "$work/app.env" migrate --mode=fresh --app-user=ses_app "${expect[@]}"
expect '作業の印を消している' "$(echo "SELECT table_comment FROM information_schema.tables WHERE table_schema = 'ses_manager_db' AND table_name = 'flyway_schema_history';" | sql ses-db)" ''
latest="$(result 'r["schema"]["latestVersion"]')"
expect '証拠の JAR' "$(result 'r["product"]["jarSha256"]')" "$jar_sha"
expect '適用した件数と記録の件数' "$(result 'r["schema"]["appliedVersioned"]')" \
  "$(echo 'SELECT COUNT(*) FROM ses_manager_db.flyway_schema_history WHERE version IS NOT NULL AND success = 1;' | sql ses-db)"
expect '最新の版' "$latest" \
  "$(echo 'SELECT version FROM ses_manager_db.flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1;' | sql ses-db)"
expect 'JAR の中の Java の変更が適用された' \
  "$(echo "SELECT COUNT(*) FROM ses_manager_db.flyway_schema_history WHERE version = '74.3' AND type = 'JDBC' AND success = 1;" | sql ses-db)" '1'
expect '初期管理者の password が hash' \
  "$(echo "SELECT COUNT(*) FROM ses_manager_db.sys_user WHERE username = 'admin' AND password LIKE '\$2a\$10\$%';" | sql ses-db)" '1'
app_uuid="$(result 'r["server"]["serverUuid"]')"

migrator 0 '事後の確認' "$net" "$work/app.env" verify --mode=fresh --app-user=ses_app "${expect[@]}"
migrator 3 '2 回目の初回の作成' "$net" "$work/no-app.env" migrate --mode=fresh "${expect[@]}"
expect '作成済みの DB を削除させない' "$(result 'r["recovery"]["recreateSchema"]')" 'False'
if grep -q 'schema を削除し、' "$work/out.txt"; then fail '作成済みの DB への誤った初回の作成が、削除へ誘っている'; fi
migrator 3 '違う版からの更新' "$net" "$work/no-app.env" migrate --mode=upgrade --from-version=1 "${expect[@]}"
migrator 0 '適用するものの無い更新' "$net" "$work/no-admin.env" migrate --mode=upgrade "--from-version=$latest" "${expect[@]}"
expect '更新で適用した版の数' "$(result 'r["schema"]["appliedVersioned"]')" '0'

# 証明書を信頼しない・名前が違う接続は拒む
env_file "$work/no-trust.env" 'FLYWAY_URL=jdbc:mysql://ses-db:3306/ses_manager_db?sslMode=VERIFY_IDENTITY&connectTimeout=10000' \
  "${connection[@]:1}" "ADMIN_INITIAL_PASSWORD=$admin_password"
migrator 8 '信頼していない認証局の証明書' "$net" "$work/no-trust.env" verify --mode=fresh "${expect[@]}"
expect_message '信頼していない認証局の証明書' '通信の暗号化の検証に失敗しました'
dk network connect --alias ses-wrong-name "$net" "ses-db-$$" 2> /dev/null || {
  # 同じ network への2つ目の別名は、一度外して付け直す
  dk network disconnect "$net" "ses-db-$$"
  dk network connect --alias ses-db --alias ses-wrong-name "$net" "ses-db-$$"
}
env_file "$work/wrong-name.env" "FLYWAY_URL=${app_url/ses-db/ses-wrong-name}" "${connection[@]:1}" "ADMIN_INITIAL_PASSWORD=$admin_password"
migrator 8 '証明書の名前と違う host' "$net" "$work/wrong-name.env" verify --mode=fresh --expect-host=ses-wrong-name --expect-schema=ses_manager_db
expect_message '証明書の名前と違う host（別名が効かない失敗と区別する）' '通信の暗号化の検証に失敗しました'

# ---- 4. 保全の記録の DB（別の instance）
sql ses-journal << SQL
CREATE DATABASE privacy_journal CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
CREATE USER 'ses_journal_migrator'@'%' IDENTIFIED BY '$journal_password' REQUIRE SSL;
GRANT CREATE, ALTER, DROP, INDEX, REFERENCES, SELECT, INSERT, UPDATE, DELETE ON privacy_journal.* TO 'ses_journal_migrator'@'%';
SQL
env_file "$work/journal.env" "FLYWAY_URL=$(echo "$app_url" | sed 's/ses-db:3306\/ses_manager_db/ses-journal:3306\/privacy_journal/')" \
  'FLYWAY_USER=ses_journal_migrator' "FLYWAY_PASSWORD=$journal_password"
journal=(--expect-host=ses-journal --expect-schema=privacy_journal)
journal_uuid="$(echo 'SELECT @@server_uuid;' | sql ses-journal)"
migrator 3 '業務の DB と同じ instance への保全の記録の作成（server_uuid）' "$net" "$work/journal.env" journal migrate --mode=fresh "--app-server-uuid=$journal_uuid" --app-db-host=ses-db "${journal[@]}"
migrator 3 '業務の DB と同じ instance への保全の記録の作成（host）' "$net" "$work/journal.env" journal migrate --mode=fresh "--app-server-uuid=$app_uuid" --app-db-host=ses-journal "${journal[@]}"
migrator 0 '保全の記録の DB の作成' "$net" "$work/journal.env" journal migrate --mode=fresh "--app-server-uuid=$app_uuid" --app-db-host=ses-db "${journal[@]}"
expect '保全の記録の DB の版' "$(result 'r["schema"]["latestVersion"]')" '1'
migrator 0 '保全の記録の DB の事後の確認' "$net" "$work/journal.env" journal verify --mode=fresh "--app-server-uuid=$app_uuid" --app-db-host=ses-db "${journal[@]}"

echo "migrator image PASS"
