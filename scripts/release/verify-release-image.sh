#!/usr/bin/env bash
# release の JAR を入れた app の image を build し、Fargate に近い条件で /tmp に書けることを確かめる（ENT-AWS-P01）。Docker が要る
# （CI の release-artifact-guard だけで動かす。Docker が無ければ失敗する）。
#
#   bash scripts/release/verify-release-image.sh <jar>
#
# Fargate の bind volume は、image が同じ絶対 path を VOLUME で宣言し owner を付けている時だけその owner になり、そうでなければ root 所有・
# 0755 になる（AWS の文書 bind-mounts）。Docker の空の named volume は同じ規則で image の中身と owner を写すため、これで確かめる。
# 実 Fargate の証拠ではない。対照として、写さない volume（root 所有・0755）では書けないこと（= VOLUME が無い時の Fargate）も確かめる。
set -euo pipefail

jar_file="${1:?使い方: verify-release-image.sh <target の release の JAR>}"
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
jar_name="$(basename "$jar_file")"
if [ ! -f "$root/target/$jar_name" ]; then
  echo "FAIL JAR が無い: $root/target/$jar_name" >&2
  exit 2
fi
if ! docker info > /dev/null 2>&1; then
  echo "FAIL Docker が無い。image の確認を省いて成功にしない" >&2
  exit 2
fi

image="ses-manager-pro:release-guard"
suffix="$$"
volume="ses-release-guard-tmp-$suffix"
control="ses-release-guard-control-$suffix"
work="$(mktemp -d)"
cleanup() {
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

docker build --build-arg "APP_JAR=$jar_name" -t "$image" "$root"

# 1. image の設定: 非 root、書込み先は /tmp だけ、入っている app の file は JAR だけ
expect 'image の USER' "$(docker image inspect --format '{{.Config.User}}' "$image")" 'ses:ses'
expect 'image の VOLUME' "$(docker image inspect --format '{{range $path, $_ := .Config.Volumes}}{{println $path}}{{end}}' "$image" | tr -d '[:space:]')" '/tmp'
expect '/app の中身' "$(docker run --rm --entrypoint ls "$image" -A /app | tr '\n' ' ' | sed 's/ $//')" 'app.jar'
# 層の中の /tmp（VOLUME を宣言した path は run では必ず volume になるため、container を作るだけで export して見る）
container="$(docker create "$image")"
docker export "$container" | tar -tvf - --numeric-owner tmp/ > "$work/tmp.txt" || { docker rm -fv "$container" > /dev/null; fail 'image の /tmp を読めない'; }
docker rm -fv "$container" > /dev/null
expect 'image の層の /tmp の mode と owner' "$(awk '$NF == "tmp/" { print $1, $2 }' "$work/tmp.txt")" 'drwxrwxrwt 10001/10001'
expect 'image の JAR' "$(docker run --rm --entrypoint sha256sum "$image" /app/app.jar | cut -d' ' -f1)" "$(sha256sum "$root/target/$jar_name" | cut -d' ' -f1)"

# Fargate と同じ形: 読取り専用の root filesystem と、image の user、/tmp だけの volume
run_tmp() {
  local mount="$1"
  shift
  docker run --rm --read-only --network none -v "$mount" "$@"
}

# 2. 空の volume に image の owner と mode が写り、uid 10001 が書ける
docker volume create "$volume" > /dev/null
expect 'container の uid:gid' "$(run_tmp "$volume:/tmp" --entrypoint id "$image" -u):$(run_tmp "$volume:/tmp" --entrypoint id "$image" -g)" '10001:10001'
expect '/tmp の owner' "$(run_tmp "$volume:/tmp" --entrypoint stat "$image" -c '%u:%g' /tmp)" '10001:10001'
# volume へ写る mode の sticky bit は engine の実装によるため、記録だけする（owner が 10001 なら書ける）
echo "     /tmp の mode（記録）: $(run_tmp "$volume:/tmp" --entrypoint stat "$image" -c '%a' /tmp)"
run_tmp "$volume:/tmp" --entrypoint sh "$image" -c 'd=$(mktemp -d /tmp/tomcat.XXXXXX) && echo x > "$d/file" && rm -rf "$d"' \
  || fail '/tmp に書けない（image の VOLUME と owner を確かめる）'
echo 'OK   読取り専用の root filesystem で /tmp に書ける'

# 3. 対照: owner を写さない volume（root 所有・0755）では書けない。ここが書けてしまうなら、2 は何も確かめていない
docker volume create "$control" > /dev/null
expect '対照の /tmp の owner と mode' "$(run_tmp "$control:/tmp:nocopy" --entrypoint stat "$image" -c '%u:%g %a' /tmp)" '0:0 755'
if run_tmp "$control:/tmp:nocopy" --entrypoint sh "$image" -c 'echo x > /tmp/file' 2> /dev/null; then
  fail '対照（root 所有・0755）の /tmp に書けてしまう'
fi
echo 'OK   対照（root 所有・0755）の /tmp には書けない'

# 4. 納品版は prod 以外の profile で起動しない（context を作る前、DB に触れる前に止まる）。最後の空は設定し忘れ
for profile in dev test prod,dev staging ''; do
  rc=0
  run_tmp "$volume:/tmp" -e "SPRING_PROFILES_ACTIVE=$profile" "$image" > "$work/start.txt" 2>&1 || rc=$?
  if [ "$rc" -eq 0 ]; then fail "SPRING_PROFILES_ACTIVE=$profile で終了 code 0"; fi
  if ! grep -qF '[release]' "$work/start.txt"; then
    tail -40 "$work/start.txt"
    fail "SPRING_PROFILES_ACTIVE=$profile が納品版の検査で止まっていない"
  fi
  if grep -qF 'Root WebApplicationContext' "$work/start.txt"; then
    fail "SPRING_PROFILES_ACTIVE=$profile で context を作り始めている"
  fi
  echo "OK   SPRING_PROFILES_ACTIVE=$profile では起動しない"
done

echo "release image PASS"
