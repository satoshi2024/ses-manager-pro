#!/usr/bin/env bash
# 移行用の image（Dockerfile の target migrator）を build し、納品する JAR そのもので動きを確かめる（ENT-AWS-P2）。Docker が要る
# （CI の release-artifact-guard だけで動かす。Docker が無ければ失敗する）。
#
#   bash scripts/release/verify-migrator-image.sh <target の release の JAR>
#
# 1. image の設定  2. DB の無い条件の終了 code と出力  3. 実 MySQL での、schema と利用者の作成・作成（途中の SIGTERM と作り直しを含む）・
# 事後の確認・更新  4. 保全の記録の DB（別の instance）  5. file の保存先（uploads）と network の確認。class から動かす細かい条件の試験は
# MigratorMySqlTest・MigratorToolsMySqlTest（mysql shard）が行う。symlink・所有者・mode は、image の中（Linux・uid 10001）のここでしか確かめられない。
# JAR の中の JAR（nested）から Java の変更（74.3）が見つかることは、ここでしか確かめられない。
# 秘密は全て使い捨ての乱数で、TLS の証明書もここで作る。docker の呼出しには全て上限時間を付ける。
# 環境変数 SES_VERIFY_PREBUILT_IMAGE に image の名前があれば build せず、その image（verify-oci-images.sh が納品する OCI layout から
# 読み込んだ物）を確かめる（ENT-AWS-P8c）。
# その時は、network の要らない 1 と 2 だけを確かめて終わる（実 MySQL の 3〜5 は、同じ Dockerfile の build で release-artifact-guard が行う）。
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
uploads="ses-migrator-guard-uploads-$$"
# 利用者の login を許す接続元を絞れることを確かめるため、この network の範囲を決める（RFC 1918。他で使われていれば network の作成で失敗する）
subnet='10.213.77.0/24'
work="$(mktemp -d)"
cleanup() {
  # 上限時間で client だけが止まり、container が残った時のため
  docker ps -aq --filter "label=$label" | xargs -r docker rm -fv > /dev/null 2>&1 || true
  docker volume rm -f "$volume" "$uploads" > /dev/null 2>&1 || true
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

prebuilt="${SES_VERIFY_PREBUILT_IMAGE:-}"
if [ -n "$prebuilt" ]; then
  image="$prebuilt"
  dk image inspect "$image" > /dev/null || fail "確かめる image が無い: $image"
  echo "build せず、納品する image を確かめる: $image"
else
  timeout 900 docker build --target migrator --build-arg "APP_JAR=$jar_name" -t "$image" "$root"
fi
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
# schema と利用者を作る命令（master の秘密を渡すのは、この環境変数の組だけ）と、file の保存先・network の命令
env_file "$work/admin.env" "FLYWAY_URL=$app_url" 'DB_MASTER_USERNAME=root' "DB_MASTER_PASSWORD=$root_password" \
  "MIGRATOR_DB_PASSWORD=$db_password" "APP_DB_PASSWORD=$app_password"
env_file "$work/ops.env" "FLYWAY_URL=$app_url" 'APP_DB_USERNAME=ses_app' "APP_DB_PASSWORD=$app_password"
accounts=("${expect[@]}" --migrator-user=ses_migrator --app-user=ses_app "--client-cidr=$subnet")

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
    -v "$uploads:/app/uploads" --env-file "$file" "$image" "$@" > "$work/out.txt" 2>&1 || rc=$?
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
refused 'DB_MASTER_PASSWORD（master の秘密は利用者を作る命令だけ）' "DB_MASTER_PASSWORD=$root_password"
migrator 2 '利用者を作る命令に、移行用の秘密は渡せない' none "$work/app.env" db accounts create "${accounts[@]}"
migrator 2 'どこからでも login できる接続元' none "$work/admin.env" db accounts create "${expect[@]}" --migrator-user=ses_migrator --app-user=ses_app --client-cidr=0.0.0.0/0
migrator 3 '接続先の取違え（host）' none "$work/no-app.env" migrate --mode=fresh --expect-host=other-db --expect-schema=ses_manager_db
migrator 3 '接続先の取違え（port）' none "$work/no-app.env" migrate --mode=fresh --expect-host=ses-db:3307 --expect-schema=ses_manager_db
migrator 3 '接続先の取違え（schema）' none "$work/no-app.env" migrate --mode=fresh --expect-host=ses-db --expect-schema=other_db
migrator 4 '初期管理者の password が無い' none "$work/no-admin.env" migrate --mode=fresh "${expect[@]}"
migrator 8 '接続できない' none "$work/no-app.env" migrate --mode=fresh "${expect[@]}"
expect_message '接続できない' 'DB の host 名を解決できません'

if [ -n "$prebuilt" ]; then
  echo "migrator image PASS（納品する image: 1. image の設定・2. DB の無い条件。実 MySQL の 3〜5 は release-artifact-guard が行う）"
  exit 0
fi

# ---- 3. 実 MySQL（binlog・trigger の作成・日本時間・TLS の検証・root でない 14 の権限）
dk network create --subnet "$subnet" "$net" > /dev/null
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
# RDS と同じく、master の名前の利用者は 1 つの接続元だけにする。image の root@localhost は、master（root@%）と同じ名前の
# 別の利用者として「DB 全体を管理できる利用者」に数えられる（この script の接続は TCP なので root@% を使う）
sql ses-db << SQL
SET GLOBAL time_zone = 'Asia/Tokyo';
DROP USER IF EXISTS 'root'@'localhost';
SQL
sql ses-journal << SQL
DROP USER IF EXISTS 'root'@'localhost';
SQL

# schema と利用者を作る（master）。何度実行しても同じ。password の平文を binlog に残さない
migrator 7 '利用者を作る前の確認' "$net" "$work/admin.env" db accounts check "${accounts[@]}"
migrator 0 'schema と利用者を作る' "$net" "$work/admin.env" db accounts create "${accounts[@]}"
expect '行った変更の数' "$(result 'r["schema"]["accountChanges"]')" '5'
migrator 0 'schema と利用者をもう一度作る' "$net" "$work/admin.env" db accounts create "${accounts[@]}"
expect '2 回目に行った変更の数' "$(result 'r["schema"]["accountChanges"]')" '0'
migrator 0 '利用者の確認' "$net" "$work/admin.env" db accounts check "${accounts[@]}"
expect '利用者の接続元・login の方式・暗号化' \
  "$(echo "SELECT GROUP_CONCAT(CONCAT_WS('/', user, host, plugin, ssl_type) ORDER BY user SEPARATOR ' ') FROM mysql.user WHERE user LIKE 'ses%';" | sql ses-db)" \
  "ses_app/$subnet/caching_sha2_password/ANY ses_migrator/$subnet/caching_sha2_password/ANY"
for log in $(echo 'SHOW BINARY LOGS;' | sql ses-db | cut -f1); do echo "SHOW BINLOG EVENTS IN '$log';" | sql ses-db; done > "$work/out.txt"
if ! grep -q 'CREATE USER' "$work/out.txt"; then fail 'binlog を読めていない（この確認が何も確かめていない）'; fi
no_secret 'binlog'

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
# 移行用の利用者からは見えない物（event・他の利用者・trigger の所有者）を、master で確かめる
migrator 0 '作成の後の利用者の確認' "$net" "$work/admin.env" db accounts check "${accounts[@]}"
echo 'CREATE EVENT ses_manager_db.unexpected ON SCHEDULE EVERY 1 YEAR DO SET @x = 1;' | sql ses-db
migrator 7 'event を見つける' "$net" "$work/admin.env" db accounts check "${accounts[@]}"
echo 'DROP EVENT ses_manager_db.unexpected;' | sql ses-db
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
journal_url="$(echo "$app_url" | sed 's/ses-db:3306\/ses_manager_db/ses-journal:3306\/privacy_journal/')"
env_file "$work/journal.env" "FLYWAY_URL=$journal_url" 'FLYWAY_USER=ses_journal_migrator' "FLYWAY_PASSWORD=$journal_password"
env_file "$work/journal-admin.env" "FLYWAY_URL=$journal_url" 'DB_MASTER_USERNAME=root' "DB_MASTER_PASSWORD=$root_password" "MIGRATOR_DB_PASSWORD=$journal_password"
journal=(--expect-host=ses-journal --expect-schema=privacy_journal)
journal_accounts=("${journal[@]}" --migrator-user=ses_journal_migrator "--client-cidr=$subnet" "--app-server-uuid=$app_uuid" --app-db-host=ses-db)
migrator 0 '保全の記録の DB の schema と利用者を作る' "$net" "$work/journal-admin.env" journal accounts create "${journal_accounts[@]}"
migrator 0 '保全の記録の DB の利用者の確認' "$net" "$work/journal-admin.env" journal accounts check "${journal_accounts[@]}"
journal_uuid="$(echo 'SELECT @@server_uuid;' | sql ses-journal)"
migrator 3 '業務の DB と同じ instance への保全の記録の作成（server_uuid）' "$net" "$work/journal.env" journal migrate --mode=fresh "--app-server-uuid=$journal_uuid" --app-db-host=ses-db "${journal[@]}"
migrator 3 '業務の DB と同じ instance への保全の記録の作成（host）' "$net" "$work/journal.env" journal migrate --mode=fresh "--app-server-uuid=$app_uuid" --app-db-host=ses-journal "${journal[@]}"
migrator 0 '保全の記録の DB の作成' "$net" "$work/journal.env" journal migrate --mode=fresh "--app-server-uuid=$app_uuid" --app-db-host=ses-db "${journal[@]}"
expect '保全の記録の DB の版' "$(result 'r["schema"]["latestVersion"]')" '1'
migrator 0 '保全の記録の DB の事後の確認' "$net" "$work/journal.env" journal verify --mode=fresh "--app-server-uuid=$app_uuid" --app-db-host=ses-db "${journal[@]}"


# ---- 5. file の保存先（EFS に見立てた volume。access point と同じく uid 10001 が所有する）と network の確認
in_uploads() {
  dk run --rm --label "$label" --user "$1" --network none -v "$uploads:/app/uploads" --entrypoint sh "$image" -c "$2"
}
root_option=(--uploads-root=/app/uploads)
in_uploads 0 'chown 0:0 /app/uploads && chmod 0755 /app/uploads'
migrator 3 '所有者の違う保存先' none "$work/ops.env" uploads init "${root_option[@]}"
in_uploads 0 'chown 10001:10001 /app/uploads && chmod 0750 /app/uploads'
migrator 7 '作る前の保存先の形' none "$work/ops.env" uploads status "${root_option[@]}"
# network の確認が途中で切れた跡だけは、在っても作れる
in_uploads 10001 'touch /app/uploads/.ses-preflight-3e11fa47-71ca-11e1-9e33-c80aa9429562'
migrator 3 '作る前の保存先の照合' "$net" "$work/ops.env" uploads verify "${root_option[@]}" "${expect[@]}"
migrator 0 '保存先の形を作る' none "$work/ops.env" uploads init "${root_option[@]}"
in_uploads 10001 'rm /app/uploads/.ses-preflight-*'
expect '保存先の形' "$(in_uploads 10001 'cd /app/uploads && ls -A | tr "\n" " "; readlink current; stat -c "%F %u:%g %a" v0; stat -c "%F %u:%g" current')" \
  "$(printf 'current v0 v0\ndirectory 10001:10001 750\nsymbolic link 10001:10001')"
migrator 3 '作った保存先をもう一度作る' none "$work/ops.env" uploads init "${root_option[@]}"
migrator 0 '保存先の形の確認' none "$work/ops.env" uploads status "${root_option[@]}"
migrator 0 '空の保存先の照合' "$net" "$work/ops.env" uploads verify "${root_option[@]}" "${expect[@]}"

# 参照のある file が無い・内容が違う・置き場所が違う・symlink を見つけ、保存名を出さない
content='ses-migrator-guard'
content_sha="$(printf '%s' "$content" | sha256sum | cut -d' ' -f1)"
sql ses-db << SQL
INSERT INTO ses_manager_db.t_file_security_metadata (tenant_id, stored_name, file_kind, storage_state, scan_status) VALUES
  ('default', 'guardsecretname1.pdf', 'SKILL_SHEET', 'PUBLISHED', 'CLEAN');
INSERT INTO ses_manager_db.t_document (tenant_id, document_type, title, direction) VALUES ('default', 'CONTRACT', 'guard', 'IN');
INSERT INTO ses_manager_db.t_document_version (tenant_id, document_id, version_no, storage_key, original_name, size_bytes, sha256, source_type, business_key,
  version_discriminator, scan_status) SELECT 'default', MAX(id), 1, 'guard/key-1', 'taro-yamada-resume.pdf', ${#content}, '$content_sha', 'MANUAL', 'guard', 'v1', 'CLEAN'
  FROM ses_manager_db.t_document;
SQL
migrator 7 '参照のある file が無い' "$net" "$work/ops.env" uploads verify "${root_option[@]}" "${expect[@]}"
expect '無い file の数' "$(result 'r["schema"]["uploads"]["missing"]')" '2'
if grep -qE 'guardsecretname1|taro-yamada|guard/key-1' "$work/out.txt"; then fail '照合の出力に保存名か元の file 名がある'; fi
in_uploads 10001 "cd /app/uploads/current && mkdir -p published quarantine documents/published/guard && printf x > quarantine/guardsecretname1.pdf \
  && printf 'ses-migrator-guarX' > documents/published/guard/key-1 && ln -s /etc/passwd published/link"
migrator 7 '内容と置き場所の違いと symlink' "$net" "$work/ops.env" uploads verify "${root_option[@]}" "${expect[@]}"
expect '違いの数（無い・内容・置き場所・symlink）' "$(result '[r["schema"]["uploads"][k] for k in ("missing", "hash", "area", "irregular")]')" '[0, 1, 1, 1]'
in_uploads 10001 "cd /app/uploads/current && rm published/link && mv quarantine/guardsecretname1.pdf published/ && printf '%s' '$content' > documents/published/guard/key-1"
# 途中の directory が symlink なら、外を読まずに「無い」と数える
in_uploads 10001 'cd /app/uploads/current && mv documents/published/guard ../guard-real && ln -s ../../../guard-real documents/published/guard'
migrator 7 '途中の directory の symlink' "$net" "$work/ops.env" uploads verify "${root_option[@]}" "${expect[@]}"
expect '途中の directory の symlink の数（無い・内容・symlink）' "$(result '[r["schema"]["uploads"][k] for k in ("missing", "hash", "irregular")]')" '[1, 0, 1]'
in_uploads 10001 'cd /app/uploads/current && rm documents/published/guard && mv ../guard-real documents/published/guard'
migrator 0 '揃った保存先の照合' "$net" "$work/ops.env" uploads verify "${root_option[@]}" "${expect[@]}"
expect '参照の無い file は無い' "$(result '[r["schema"]["uploads"][k] for k in ("old", "recent", "deleted")]')" '[0, 0, 0]'
# 復元の時の切替えの途中・切替えの後の形
in_uploads 10001 'cd /app/uploads && mkdir v1 && ln -sfn v1 current'
migrator 7 '別の版を指す保存先の照合' "$net" "$work/ops.env" uploads verify "${root_option[@]}" "${expect[@]}"
in_uploads 10001 'cd /app/uploads && ln -sfn v0 current && rmdir v1'
migrator 0 '戻した保存先の照合' "$net" "$work/ops.env" uploads verify "${root_option[@]}" "${expect[@]}"

# network: 届く相手・届かない相手・確かめていない相手
migrator 2 '確かめる相手の無い network の確認' none "$work/ops.env" net preflight
migrator 0 'network の確認' "$net" "$work/ops.env" net preflight "${expect[@]}" "${root_option[@]}"
expect '保存先に一時 file を残さない' "$(in_uploads 10001 'ls -A /app/uploads | tr "\n" " "')" 'current v0 '
migrator 7 '届かない相手' "$net" "$work/ops.env" net preflight "${expect[@]}" --clamd=no-such-host:3310
if ! grep -q '名前を解決できない' "$work/out.txt"; then fail '届かない理由が出ていない'; fi

echo "migrator image PASS"
