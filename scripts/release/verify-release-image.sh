#!/usr/bin/env bash
# release の JAR を入れた app の image を build し、Fargate に近い条件で /tmp に書けることを確かめる（ENT-AWS-P01）。Docker が要る
# （CI の release-artifact-guard だけで動かす。Docker が無ければ失敗する）。
#
#   bash scripts/release/verify-release-image.sh <target の release の JAR>
#
# Fargate の bind volume は、image が同じ絶対 path を VOLUME で宣言し owner を付けている時だけその owner になり、そうでなければ root 所有・
# 0755 になる（AWS の文書 bind-mounts）。Docker の空の named volume は同じ規則で image の中身と owner を写すため、これで確かめる。
# 実 Fargate の証拠ではない。対照として、写さない volume（root 所有・0755）では書けないこと（= VOLUME が無い時の Fargate）も確かめる。
# docker の呼出しには全て上限時間を付ける（止まった container で job の上限まで待たない）。
# 環境変数 SES_VERIFY_PREBUILT_IMAGE に image の名前があれば build せず、その image（verify-oci-images.sh が納品する OCI layout から
# 読み込んだ物）を確かめる（ENT-AWS-P8c）。
# どちらでも、全ての検査を network 無しで行う。
set -euo pipefail

jar_file="${1:?使い方: verify-release-image.sh <target の release の JAR>}"
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
jar_name="$(basename "$jar_file")"
if [ ! -f "$root/target/$jar_name" ]; then
  echo "FAIL JAR が無い: $root/target/$jar_name" >&2
  exit 2
fi
if ! timeout 60 docker info > /dev/null 2>&1; then
  echo "FAIL Docker が無い。image の確認を省いて成功にしない" >&2
  exit 2
fi

image="ses-manager-pro:release-guard"
label="ses-release-guard=$$"
volume="ses-release-guard-tmp-$$"
control="ses-release-guard-control-$$"
work="$(mktemp -d)"
cleanup() {
  # 上限時間で client だけが止まり、container が残った時のため
  docker ps -aq --filter "label=$label" | xargs -r docker rm -fv > /dev/null 2>&1 || true
  docker volume rm -f "$volume" "$control" > /dev/null 2>&1 || true
  rm -rf "$work"
}
trap cleanup EXIT

fail() {
  echo "FAIL $*"
  exit 1
}
expect() {
  if [ "$2" != "$3" ]; then fail "$1: '$2'（期待 '$3'）"; fi
  echo "OK   $1: $2"
}
dk() {
  timeout -k 5 120 docker "$@"
}

prebuilt="${SES_VERIFY_PREBUILT_IMAGE:-}"
if [ -n "$prebuilt" ]; then
  image="$prebuilt"
  dk image inspect "$image" > /dev/null || fail "確かめる image が無い: $image"
  echo "build せず、納品する image を確かめる: $image"
else
  timeout 900 docker build --build-arg "APP_JAR=$jar_name" -t "$image" "$root"
fi

# 1. image の設定: 非 root、書込み先は /tmp だけ、入っている app の file は JAR だけ
expect 'image の USER' "$(dk image inspect --format '{{.Config.User}}' "$image")" 'ses:ses'
expect 'image の VOLUME' "$(dk image inspect --format '{{range $path, $_ := .Config.Volumes}}{{println $path}}{{end}}' "$image" | tr -d '[:space:]')" '/tmp'
expect '/app の中身' "$(dk run --rm --label "$label" --entrypoint ls "$image" -A /app | tr '\n' ' ' | sed 's/ $//')" 'app.jar rds-ca'
# RDS の証明書の truststore（公開の証明書だけ。root 所有・読取り専用）
truststore=(-keystore /app/rds-ca/rds-ca.p12 -storetype PKCS12 -storepass changeit)
expect 'truststore の owner と mode' "$(dk run --rm --label "$label" --entrypoint stat "$image" -c '%u:%g %a' /app/rds-ca/rds-ca.p12)" '0:0 444'
expect 'truststore の証明書の枚数' "$(dk run --rm --label "$label" --entrypoint keytool "$image" -list "${truststore[@]}" | grep -c trustedCertEntry)" '114'
expect 'truststore の東京 region の証明書' "$(dk run --rm --label "$label" --entrypoint keytool "$image" -list -v "${truststore[@]}" | grep -E '^Owner: ' | grep -oE 'Amazon RDS ap-northeast-1 Root CA (RSA2048|RSA4096|ECC384) G1' | sort | tr '\n' ';')" \
  'Amazon RDS ap-northeast-1 Root CA ECC384 G1;Amazon RDS ap-northeast-1 Root CA RSA2048 G1;Amazon RDS ap-northeast-1 Root CA RSA4096 G1;'
# 層の中の /tmp（VOLUME を宣言した path は run では必ず volume になるため、container を作るだけで export して見る）
container="$(dk create --label "$label" "$image")"
dk export "$container" | tar -tvf - --numeric-owner tmp/ > "$work/tmp.txt" || fail 'image の /tmp を読めない'
dk rm -fv "$container" > /dev/null
expect 'image の層の /tmp の mode と owner' "$(awk '$NF == "tmp/" { print $1, $2 }' "$work/tmp.txt")" 'drwxrwxrwt 10001/10001'
expect 'image の JAR' "$(dk run --rm --label "$label" --entrypoint sha256sum "$image" /app/app.jar | cut -d' ' -f1)" "$(sha256sum "$root/target/$jar_name" | cut -d' ' -f1)"

# Fargate と同じ形: 読取り専用の root filesystem と、image の user、/tmp だけの volume
run_tmp() {
  local mount="$1"
  shift
  dk run --rm --label "$label" --read-only --network none -v "$mount" "$@"
}

# 2. 空の volume に image の owner と mode が写り、uid 10001 が書ける
dk volume create "$volume" > /dev/null
expect 'container の uid:gid' "$(run_tmp "$volume:/tmp" --entrypoint id "$image" -u):$(run_tmp "$volume:/tmp" --entrypoint id "$image" -g)" '10001:10001'
expect '/tmp の owner' "$(run_tmp "$volume:/tmp" --entrypoint stat "$image" -c '%u:%g' /tmp)" '10001:10001'
# volume へ写る mode の sticky bit は engine の実装によるため、記録だけする（owner が 10001 なら書ける）
echo "     /tmp の mode（記録）: $(run_tmp "$volume:/tmp" --entrypoint stat "$image" -c '%a' /tmp)"
run_tmp "$volume:/tmp" --entrypoint sh "$image" -c 'd=$(mktemp -d /tmp/tomcat.XXXXXX) && echo x > "$d/file" && rm -rf "$d"' \
  || fail '/tmp に書けない（image の VOLUME と owner を確かめる）'
echo 'OK   読取り専用の root filesystem で /tmp に書ける'

# 3. 対照: owner を写さない volume（root 所有・0755）では書けない。ここが書けてしまうなら、2 は何も確かめていない
dk volume create "$control" > /dev/null
expect '対照の /tmp の owner と mode' "$(run_tmp "$control:/tmp:nocopy" --entrypoint stat "$image" -c '%u:%g %a' /tmp)" '0:0 755'
if run_tmp "$control:/tmp:nocopy" --entrypoint sh "$image" -c 'echo x > /tmp/file' 2> /dev/null; then
  fail '対照（root 所有・0755）の /tmp に書けてしまう'
fi
echo 'OK   対照（root 所有・0755）の /tmp には書けない'

# start <SPRING_PROFILES_ACTIVE の値> [docker run の引数…]: 設定も DB も無いまま起動し、終了 code と出力を残す（必ず自分で止まる）
start() {
  local profile="$1"
  shift
  rc=0
  run_tmp "$volume:/tmp" -e "SPRING_PROFILES_ACTIVE=$profile" "$@" "$image" > "$work/start.txt" 2>&1 || rc=$?
  if [ "$rc" -eq 124 ] || [ "$rc" -eq 137 ]; then
    tail -40 "$work/start.txt"
    fail "SPRING_PROFILES_ACTIVE='$profile' の起動が上限時間までに止まらない"
  fi
}

# 4. 納品版は有効な profile が prod だけの時にしか起動しない（context を作る前、DB に触れる前に止まる）。最後の空は設定し忘れ
for profile in dev test prod,dev prod,staging staging ''; do
  start "$profile"
  if [ "$rc" -eq 0 ]; then fail "SPRING_PROFILES_ACTIVE='$profile' で終了 code 0"; fi
  if ! grep -qF '[release]' "$work/start.txt"; then
    tail -40 "$work/start.txt"
    fail "SPRING_PROFILES_ACTIVE='$profile' が納品版の検査で止まっていない"
  fi
  if grep -qE 'Starting SesManagerApplication|Root WebApplicationContext' "$work/start.txt"; then
    fail "SPRING_PROFILES_ACTIVE='$profile' で context を作り始めている"
  fi
  echo "OK   SPRING_PROFILES_ACTIVE='$profile' では起動しない"
done

# 5. prod だけでも、DB への通信の暗号化と証明書の検証の設定が無ければ（既定は開発用の localhost）、DB へ接続する前に止まる
refused_connection() {
  if [ "$rc" -eq 0 ] || ! grep -qF '[database]' "$work/start.txt"; then
    tail -40 "$work/start.txt"
    fail "$1 が DB の接続の検査で止まっていない"
  fi
  if grep -qE 'Root WebApplicationContext|db\.example\.invalid|HikariPool' "$work/start.txt"; then
    fail "$1 で context を作り始めているか、接続先を出力している"
  fi
  echo "OK   $1 では起動しない"
}
start prod
refused_connection 'DB_URL の無い prod'
start prod -e 'DB_URL=jdbc:mysql://db.example.invalid:3306/ses_manager_db?sslMode=REQUIRED'
refused_connection '証明書を検証しない DB_URL'

# 6. 正例: prod だけで DB の接続の設定も適合なら、どちらの検査も通り、他の設定が無いので本番の起動時検査で止まる
start prod -e 'DB_URL=jdbc:mysql://db.example.invalid:3306/ses_manager_db?sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreUrl=file:/app/rds-ca/rds-ca.p12&trustCertificateKeyStoreType=PKCS12&trustCertificateKeyStorePassword=changeit&serverTimezone=Asia/Tokyo'
if grep -qF '[database]' "$work/start.txt"; then fail '適合する DB_URL を接続の検査が拒んでいる'; fi
if grep -qF '[release]' "$work/start.txt"; then fail 'SPRING_PROFILES_ACTIVE=prod を納品版の検査が拒んでいる'; fi
if [ "$rc" -eq 0 ] || ! grep -qF 'profile is active: "prod"' "$work/start.txt" || ! grep -qF 'Application run failed' "$work/start.txt"; then
  tail -60 "$work/start.txt"
  fail 'SPRING_PROFILES_ACTIVE=prod が本番の起動時検査まで進んでいない'
fi
echo 'OK   SPRING_PROFILES_ACTIVE=prod は納品版の検査を通り、本番の起動時検査で止まる（設定が無いため）'

echo "release image PASS"
