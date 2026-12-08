#!/usr/bin/env bash
# ClamAV の sidecar の派生 image（infra/ecs/clamav）を build し、雛形と同じ条件で動かして確かめる（ENT-AWS-P01b・P01c）。Docker と、署名の
# 配布元（database.clamav.net）への経路が要る（workflow「ClamAV image」だけで動かす。どちらかが無ければ失敗する）。
# 鮮度の上限は 168 時間を明示して動かす（上流の公開の間隔に結果を左右されない。既定値の判定は clamav-entrypoint-test.sh が確かめる）。
#
#   bash scripts/release/verify-clamav-image.sh
#
# 条件: 読取り専用の root filesystem・image の user（非 root）・空の named volume 4つ（Fargate の bind volume と同じく、image の VOLUME の
# owner を写す）・memory 4 GiB。実 Fargate の証拠ではない。docker の呼出しには全て上限時間を付ける。
# 環境変数 SES_VERIFY_PREBUILT_IMAGE に image の名前があれば build せず、その image（verify-oci-images.sh が納品する OCI layout から
# 読み込んだ物）を確かめる（ENT-AWS-P8c）。
# その時は、配布元にも Docker Hub にも届かなくてよい検査（USER・VOLUME・clamd の版と、network の無い 6・7）だけを行う。base の取得・digest の無い
# base の拒否・配布元からの署名の取得（2〜5）は、workflow「ClamAV image」が同じ Dockerfile の build で行う。
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
context="$root/infra/ecs/clamav"
image="ses-clamav:guard"
id="$$"
label="ses-clamav-guard=$id"
work="$(mktemp -d)"
cleanup() {
  docker ps -aq --filter "label=$label" | xargs -r docker rm -fv > /dev/null 2>&1 || true
  docker volume ls -q --filter "label=$label" | xargs -r docker volume rm -f > /dev/null 2>&1 || true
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
failed_container() {
  echo "---- $1 の log（末尾）"
  dk logs --tail 80 "$1" 2>&1 || true
  fail "$2"
}

if ! timeout 60 docker info > /dev/null 2>&1; then
  echo "FAIL Docker が無い。image の確認を省いて成功にしない" >&2
  exit 2
fi

# 1. base を digest で取得して build する
base="$(sed -n 's/^ARG CLAMAV_BASE=//p' "$context/Dockerfile" | head -1)"
if ! printf '%s' "$base" | grep -Eq '@sha256:[0-9a-f]{64}$'; then
  fail "infra/ecs/clamav/Dockerfile の CLAMAV_BASE が digest 付きでない: '$base'"
fi
prebuilt="${SES_VERIFY_PREBUILT_IMAGE:-}"
if [ -n "$prebuilt" ]; then
  image="$prebuilt"
  dk image inspect "$image" > /dev/null || fail "確かめる image が無い: $image"
  echo "build せず、納品する image を確かめる: $image"
else
  if ! timeout 900 docker pull -q "$base"; then
    fail "ClamAV の base image を取得できない: $base。digest が registry から消えた（上流の image の入替え）か、Docker Hub に届かない（429 を含む）。前者なら新しい版の digest を確かめて Dockerfile の CLAMAV_BASE を更新する"
  fi
  timeout 900 docker build -t "$image" "$context"
fi
expect 'image の USER' "$(dk image inspect --format '{{.Config.User}}' "$image")" 'clamav:clamav'
expect 'image の VOLUME' "$(dk image inspect --format '{{range $path, $_ := .Config.Volumes}}{{println $path}}{{end}}' "$image" | sed '/^$/d' | sort | tr '\n' ' ' | sed 's/ *$//')" \
  '/run/clamav /tmp /var/lib/clamav /var/log/clamav'
# image の中の clamd の版は、license の表（scripts/release/image-licenses.json の clamav.version。SBOM と一覧の ClamAV と、組み込まれた
# Rust の部品の版の元）と同じ（base の tag と表の版の一致は ReleaseBundledComponentsTest と SBOM の生成が見る。ここは中の実行 file の版を見る）
table_version="$(python3 -I -c 'import json, sys; print(json.load(open(sys.argv[1], encoding="utf-8"))["clamav"]["version"])' \
  "$root/scripts/release/image-licenses.json")" || fail 'scripts/release/image-licenses.json から ClamAV の版を読めない（python3 が要る）'
clamd_output="$(dk run --rm --label "$label" --network none --read-only --entrypoint clamd "$image" --version 2>&1)" \
  || fail "clamd --version が動かない: $clamd_output"
# 「ClamAV 1.4.7」か、手元に署名があれば「ClamAV 1.4.7/<署名の版>/<日付>」
clamd_version="$(printf '%s\n' "$clamd_output" | sed -n 's/^ClamAV \([0-9][0-9.]*\).*/\1/p' | sed -n 1p)"
expect 'clamd --version の版（license の表の版と同じ）' "$clamd_version" "$table_version"
if [ -z "$prebuilt" ]; then
  dk tag "$base" "ses-clamav-base:tag-only-$id"
  if timeout 300 docker build --progress=plain --no-cache --build-arg "CLAMAV_BASE=ses-clamav-base:tag-only-$id" "$context" > "$work/tag-only.txt" 2>&1; then
    fail 'digest の無い CLAMAV_BASE で build できてしまう'
  fi
  dk rmi "ses-clamav-base:tag-only-$id" > /dev/null
  # BuildKit は RUN の行（展開前の変数）も出力するため、値を展開した後の文言と一致させる
  grep -qF "<64 hex>): ses-clamav-base:tag-only-$id" "$work/tag-only.txt" || { tail -20 "$work/tag-only.txt"; fail 'digest の無い CLAMAV_BASE の拒み方が違う'; }
  echo 'OK   digest の無い CLAMAV_BASE では build できない'
fi

volumes() {
  local name
  for name in db run log tmp; do dk volume create --label "$label" "ses-clamav-$id-$1-$name" > /dev/null; done
}
# start <container 名> <volume の組> <network> [docker run の引数...]
start() {
  local name="$1" set="ses-clamav-$id-$2" network="$3"
  shift 3
  dk run -d --label "$label" --name "ses-clamav-$id-$name" --network "$network" --read-only --memory 4g -e CLAMAV_MAX_SIGNATURE_AGE_HOURS=168 \
    -v "$set-db:/var/lib/clamav" -v "$set-run:/run/clamav" -v "$set-log:/var/log/clamav" -v "$set-tmp:/tmp" "$@" "$image" > /dev/null
}
running() {
  [ "$(dk inspect --format '{{.State.Running}}' "$1")" = true ]
}
# wait_healthy <container> <秒>: 雛形の health check と同じ command が成功するまで
wait_healthy() {
  local deadline=$(($(date +%s) + $2))
  while [ "$(date +%s)" -lt "$deadline" ]; do
    if dk exec "$1" sh -c 'clamdcheck.sh || exit 1' > /dev/null 2>&1; then
      echo "OK   $1: clamdcheck.sh が成功（$(($2 - deadline + $(date +%s))) 秒）"
      return
    fi
    running "$1" || failed_container "$1" "$1 が healthy になる前に終わった"
    sleep 5
  done
  failed_container "$1" "$1 が $2 秒以内に healthy にならない"
}
# updater_alive <container>: 更新の daemon（freshclam）が動き続けている。すぐに落ちて起こし直され続けていないこと
updater_alive() {
  sleep 15
  dk logs "$1" > "$work/updater.txt" 2>&1
  if grep -qF 'freshclam が終了しました' "$work/updater.txt"; then failed_container "$1" '更新の daemon（freshclam）が落ちている'; fi
  [ -n "$(dk exec "$1" pidof freshclam || true)" ] || failed_container "$1" '更新の daemon（freshclam）が動いていない'
  echo "OK   $1: 更新の daemon（freshclam）が動き続けている"
}
# exited <container> <秒>: 終わるまで待ち、終了 code を出す
exited() {
  timeout -k 5 "$2" docker wait "$1" || failed_container "$1" "$1 が $2 秒以内に終わらない"
}

# 2〜5 は配布元（database.clamav.net）に届くことが要る（納品する image そのものを確かめる時は、network の無い 6・7 だけを行う）
if [ -z "$prebuilt" ]; then
  # 2. 空の volume・非 root・読取り専用の root filesystem で起動する（image は署名を持たないため、署名の全てを配布元から取ってから
  # clamd を起動する。新しい task の起動と同じ）
  volumes a
  c="ses-clamav-$id-first"
  start first a bridge
  wait_healthy "$c" 900
  expect '入口（PID 1）の uid が 0 でない' "$(dk exec "$c" sh -c "awk '/^Uid:/ { print (\$2 == 0 ? \"root\" : \"non-root\") }' /proc/1/status")" 'non-root'
  expect 'clamd の uid が 0 でない' "$(dk exec "$c" sh -c "awk '/^Uid:/ { print (\$2 == 0 ? \"root\" : \"non-root\") }' /proc/\$(pidof clamd)/status")" 'non-root'
  for path in /var/lib/clamav /run/clamav /var/log/clamav /tmp; do
    expect "$path の owner" "$(dk exec "$c" stat -c '%U:%G' "$path")" 'clamav:clamav'
  done
  updater_alive "$c"
  # 非 root では読取り専用でなくても /etc に書けないため、root で書いて確かめる（対照: volume には root で書ける）
  expect 'ReadonlyRootfs' "$(dk inspect --format '{{.HostConfig.ReadonlyRootfs}}' "$c")" 'true'
  dk exec -u 0 "$c" sh -c 'echo x > /run/clamav/ses-guard && rm /run/clamav/ses-guard' || fail '対照: root が volume に書けない'
  if dk exec -u 0 "$c" sh -c 'echo x > /etc/ses-guard' 2> "$work/readonly.txt"; then fail 'root filesystem に書けてしまう'; fi
  grep -qi 'read-only file system' "$work/readonly.txt" || fail "root filesystem に書けない理由が読取り専用でない: $(cat "$work/readonly.txt")"
  echo 'OK   root filesystem は読取り専用'

  # 3310 は 127.0.0.1 だけで受ける（/proc/net/tcp の 0A = LISTEN、0CEE = 3310）
  expect '3310 で受ける address' \
    "$(dk exec "$c" sh -c 'cat /proc/net/tcp /proc/net/tcp6 2>/dev/null' | awk '$4 == "0A" && $2 ~ /:0CEE$/ { print $2 }' | tr '\n' ' ' | sed 's/ *$//')" '0100007F:0CEE'

  # app と同じ INSTREAM（zINSTREAM・4 byte の長さ・中身・長さ0）で検査する。EICAR の試験文字列は source に続けて書かない（手元の
  # ウイルス対策が file ごと隔離するため）
  instream() {
    local length="${#1}"
    {
      printf 'zINSTREAM\0'
      # shellcheck disable=SC2059
      printf "$(printf '\\x%02x\\x%02x\\x%02x\\x%02x' $((length >> 24 & 255)) $((length >> 16 & 255)) $((length >> 8 & 255)) $((length & 255)))"
      printf '%s' "$1"
      printf '\0\0\0\0'
    } | timeout 60 docker exec -i "$c" nc 127.0.0.1 3310 | tr -d '\0'
  }
  eicar="$(printf '%s%s%s' 'X5O!P%@AP[4\PZX54(P^)7CC)7}' '$EICAR-STANDARD-' 'ANTIVIRUS-TEST-FILE!$H+H*')"
  expect 'EICAR の試験文字列の長さ' "${#eicar}" '68'
  infected="$(instream "$eicar")" || failed_container "$c" 'EICAR の検査（INSTREAM）が応答しない'
  case "$infected" in
    stream:*FOUND) echo "OK   EICAR を検出: $infected" ;;
    *) failed_container "$c" "EICAR を検出しない: '$infected'" ;;
  esac
  clean="$(instream 'hello, this is a clean text')" || failed_container "$c" '害の無い内容の検査（INSTREAM）が応答しない'
  expect '害の無い内容' "$clean" 'stream: OK'

  # 3. docker stop（SIGTERM）に 30 秒以内に応じ、0 で終わる（ECS の既定の stopTimeout は 30 秒）
  begin="$(date +%s)"
  dk stop -t 60 "$c" > /dev/null
  elapsed=$(($(date +%s) - begin))
  expect 'docker stop の後の終了 code' "$(dk inspect --format '{{.State.ExitCode}}' "$c")" '0'
  if [ "$elapsed" -gt 30 ]; then failed_container "$c" "docker stop に $elapsed 秒掛かった（上限 30 秒）"; fi
  echo "OK   docker stop は $elapsed 秒"
  dk rm -v "$c" > /dev/null

  # 4. 配布元に届かなくても、手元の署名が新しければ起動する（同じ volume。restartPolicy で起こし直された時と同じ）
  c="ses-clamav-$id-offline"
  start offline a none
  wait_healthy "$c" 900
  dk logs "$c" > "$work/offline.txt" 2>&1
  grep -qF '[ses-clamav] WARN freshclam が失敗しました' "$work/offline.txt" || failed_container "$c" '配布元に届かないのに freshclam の失敗の WARN が無い'
  updater_alive "$c"
  echo 'OK   network が無くても署名が新しければ起動し、WARN を出す'

  # 5. clamd が落ちたら container が 1 で終わる（restartPolicy が働く条件）
  dk exec "$c" sh -c 'kill -KILL "$(pidof clamd)"'
  expect 'clamd を殺した後の container の終了 code' "$(exited "$c" 200)" '1'
  dk rm -v "$c" > /dev/null
fi

# 6. 対照: owner を写さない volume（root 所有・0755。VOLUME が無い時の Fargate）では起動せず、最短稼働の後に 1 で終わる
dk volume create --label "$label" "ses-clamav-$id-control" > /dev/null
c="ses-clamav-$id-control"
volumes b
begin="$(date +%s)"
dk run -d --label "$label" --name "$c" --network none --read-only --memory 4g -v "ses-clamav-$id-control:/var/lib/clamav:nocopy" \
  -v "ses-clamav-$id-b-run:/run/clamav" -v "ses-clamav-$id-b-log:/var/log/clamav" -v "ses-clamav-$id-b-tmp:/tmp" "$image" > /dev/null
expect '書けない volume の時の終了 code' "$(exited "$c" 200)" '1'
elapsed=$(($(date +%s) - begin))
dk logs "$c" > "$work/control.txt" 2>&1
grep -qF '[ses-clamav] /var/lib/clamav' "$work/control.txt" || failed_container "$c" '書けない volume の理由が log に無い'
# restartAttemptPeriod（雛形は 60 秒）より長く動いてから終わる
if [ "$elapsed" -lt 85 ]; then fail "書けない volume の container が $elapsed 秒で終わった（最短稼働 90 秒を満たさない）"; fi
echo "OK   書けない volume では起動せず、$elapsed 秒動いてから終わる"
dk rm -v "$c" > /dev/null

# 7. image は署名を持たない（base は署名を含まない _base の tag）。署名の file が1つも無いことを確かめ、空の volume・network 無しでは
# clamd を起動せず、署名を取れるまで待つ（その間 upload は quarantine に留まる）ことを確かめる。署名の DB の file が image に入って
# いれば、SBOM の生成（generate_sbom.py）も試行・正式とも失敗にする（そちらは全ての層の名前と先頭の header で見る）。VOLUME の 4 つは
# 別の filesystem なので、-xdev の find の起点に並べる（--rm の無名の volume には image の中身が写る）。名前は大文字と小文字を区別せず、
# 圧縮した形（main.cvd.gz 等）も拾う。/var/lib/clamav は中身が 1 つでもあれば失敗にする
dk run --rm --label "$label" --network none --read-only --user 0 --entrypoint sh "$image" -c \
  'find / /var/lib/clamav /run/clamav /var/log/clamav /tmp -xdev -type f \( -iname "*.cvd" -o -iname "*.cld" -o -iname "*.cud" -o -iname "*.cdiff" -o -iname "*.cvd.*" -o -iname "*.cld.*" -o -iname "*.cud.*" -o -iname "*.cdiff.*" \) 2>/dev/null; find /var/lib/clamav -mindepth 1 2>/dev/null; true' \
  > "$work/signatures.txt" || fail '署名の file を探す container が動かない'
if [ -s "$work/signatures.txt" ]; then
  cat "$work/signatures.txt"
  fail 'image に署名の file（または /var/lib/clamav の中身）がある。署名は配布物に含めず、起動の時に取る'
fi
echo 'OK   image に署名の file が無い（/var/lib/clamav も空）'
volumes c
c="ses-clamav-$id-empty"
start empty c none
deadline=$(($(date +%s) + 700))
# pipe にしない: grep -q が先に終わると docker logs が SIGPIPE で落ち、pipefail で「WARN が無い」と判定される
until dk logs "$c" > "$work/empty.txt" 2>&1 && grep -qF '[ses-clamav] WARN main の署名がありません' "$work/empty.txt"; do
  running "$c" || failed_container "$c" '署名が無いのに待たずに終わった'
  [ "$(date +%s)" -lt "$deadline" ] || failed_container "$c" '署名が無い時の WARN が出ない'
  sleep 5
done
running "$c" || failed_container "$c" '署名が無いのに待たずに終わった'
if dk exec "$c" sh -c 'clamdcheck.sh' > /dev/null 2>&1; then failed_container "$c" '署名が無いのに clamd が起動している'; fi
echo 'OK   署名が無く network も無い時は clamd を起動せず、署名を取れるまで待つ'

if [ -n "$prebuilt" ]; then
  echo "clamav image PASS（納品する image: USER・VOLUME・clamd の版と、network の無い 6・7。配布元に届くことが要る 2〜5 は workflow「ClamAV image」が行う）"
else
  echo "clamav image PASS"
fi
