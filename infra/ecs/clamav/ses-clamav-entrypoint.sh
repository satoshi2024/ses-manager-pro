#!/bin/sh
# ClamAV の sidecar の入口（ENT-AWS-P01）。読取り専用の root filesystem・非 root（clamav）で、4つの volume だけに書く。
#
# - 起動のたびに freshclam が1回成功してから clamd を起こす（古い署名のまま検査を始めない）。失敗したら間を空けて繰り返す。その間は
#   health check が失敗し、upload は quarantine に留まる（app は使える）。
# - clamd の終了を container の終了にする。ECS は non-essential の container を起こし直さないため、task definition の restartPolicy が
#   起こし直す。restartPolicy は restartAttemptPeriod（60 秒）より早く終わった container を起こし直さないので、それより長く動いてから
#   終わる（min_run_seconds）。clamd が memory の上限で落ちた時も、この入口は残って終了 code 1 で終わる。
set -u
umask 027

min_run_seconds=90
retry_max_seconds=600
started=$(date +%s)
clamd_pid=''

log() {
  echo "[ses-clamav] $*"
}

# 待っている間も SIGTERM に応じる（foreground の sleep の間は trap が動かない）
pause() {
  sleep "$1" &
  wait "$!"
}

stop() {
  trap - TERM INT
  log "停止の要求を受けました"
  if [ -n "$clamd_pid" ]; then
    kill -TERM "$clamd_pid" 2>/dev/null
    wait "$clamd_pid"
  fi
  exit 0
}
trap stop TERM INT

give_up() {
  log "$1"
  while [ $(($(date +%s) - started)) -lt "$min_run_seconds" ]; do
    pause 1
  done
  exit 1
}

for directory in /var/lib/clamav /run/clamav /var/log/clamav /tmp; do
  if [ ! -d "$directory" ] || [ ! -w "$directory" ]; then
    give_up "$directory に書けません。image の VOLUME と owner、task definition の mountPoints を確かめてください"
  fi
done

# 前の起動（restartPolicy）の残り
rm -f /run/clamav/clamd.sock /run/clamav/clamd.pid /run/clamav/freshclam.pid

# 初回の取得では clamd がまだ無いため通知せず、署名を試し読みしない（memory を2組分使わない）。公式 image の入口と同じ
initial_conf=/run/clamav/freshclam-initial.conf
if ! sed -e '/^NotifyClamd/d' -e '/^TestDatabases/d' /etc/clamav/freshclam.conf > "$initial_conf" \
  || ! echo 'TestDatabases no' >> "$initial_conf"; then
  give_up "$initial_conf を作れません"
fi

signatures_present() {
  for name in main daily; do
    if [ ! -f "/var/lib/clamav/$name.cvd" ] && [ ! -f "/var/lib/clamav/$name.cld" ]; then
      return 1
    fi
  done
}

update_signatures() {
  freshclam --stdout --config-file="$initial_conf" &
  wait "$!" && signatures_present
}

delay=60
until update_signatures; do
  log "署名を取得できませんでした。${delay} 秒後にやり直します（取得できるまで upload は quarantine に留まります）"
  pause "$delay"
  delay=$((delay * 2))
  if [ "$delay" -gt "$retry_max_seconds" ]; then
    delay=$retry_max_seconds
  fi
done

# 署名の更新。落ちても clamd は動き続けるため、ここで起こし直す
(
  while :; do
    freshclam --daemon --foreground --stdout --config-file=/etc/clamav/freshclam.conf
    log "freshclam が終了しました。60 秒後に起こし直します"
    sleep 60
  done
) &

log "clamd を起動します"
clamd --foreground --config-file=/etc/clamav/clamd.conf &
clamd_pid=$!
wait "$clamd_pid"
give_up "clamd が終了しました（終了 code $?）"
