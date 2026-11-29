#!/bin/sh
# ClamAV の sidecar の入口（ENT-AWS-P01）。読取り専用の root filesystem・非 root（clamav）で、4つの volume だけに書く。
#
# - 起動のたびに freshclam を1回動かし、その後の「署名の鮮度」だけで clamd を起こすかを決める: main と daily の署名があり、daily の
#   作成時刻（署名 file の header の epoch 秒）が CLAMAV_MAX_SIGNATURE_AGE_HOURS（既定 48 時間）以内。freshclam の終了 code では決めない:
#   配布元に届かない・bytecode だけの失敗でも新しい署名があれば検査を始められ、逆に freshclam は 429・cool-down の時に何も更新せずに
#   成功で終わるため、成功しても古い署名なら始めない。始められない間は health check が失敗し、upload は quarantine に留まる
#   （app は使える）。起動した後の更新は freshclam の daemon が続ける（起動した後の鮮度は監視で見る）。
# - clamd の終了を container の終了にする。ECS は non-essential の container を起こし直さないため、task definition の restartPolicy が
#   起こし直す。restartPolicy は restartAttemptPeriod より早く終わった container を起こし直さないので、それより長く動いてから終わる
#   （min_run_seconds。照合 script は restartAttemptPeriod を 60〜89 に限る）。clamd が memory の上限で落ちた時も、この入口は残って
#   終了 code 1 で終わる。
#
# 読む設定（task definition の environment。全て任意。secret は置かない）:
#   CLAMAV_MAX_SIGNATURE_AGE_HOURS  署名の鮮度の上限（1〜168 の整数。既定 48）
#   CLAMAV_PRIVATE_MIRROR           社内の mirror（host、または http(s)://host、:port 可）
#   CLAMAV_HTTP_PROXY_SERVER / CLAMAV_HTTP_PROXY_PORT  proxy（認証なし。2つを揃える）
# 試験: scripts/release/clamav-entrypoint-test.sh（stub）、scripts/release/verify-clamav-image.sh（実 container。CI）。
set -u
umask 027

min_run_seconds=90
retry_max_seconds=600
update_max_seconds=600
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

# 値の全体が1つの形に合うか。改行を含む値は設定 file に行を足せるため、行ごとの照合（grep）だけにしない
matches() {
  [ "$(printf '%s' "$1" | wc -l)" -eq 0 ] && printf '%s\n' "$1" | grep -Eq -- "$2"
}

max_age_hours=${CLAMAV_MAX_SIGNATURE_AGE_HOURS-48}
if ! matches "$max_age_hours" '^[1-9][0-9]{0,2}$' || [ "$max_age_hours" -gt 168 ]; then
  give_up "CLAMAV_MAX_SIGNATURE_AGE_HOURS は 1〜168 の整数にしてください"
fi
mirror=${CLAMAV_PRIVATE_MIRROR-}
if [ "${CLAMAV_PRIVATE_MIRROR+set}" = set ] \
  && ! matches "$mirror" '^(https?://)?[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?(:[0-9]{1,5})?$'; then
  give_up "CLAMAV_PRIVATE_MIRROR は host（または http(s)://host、:port 可）にしてください"
fi
proxy_server=${CLAMAV_HTTP_PROXY_SERVER-}
proxy_port=${CLAMAV_HTTP_PROXY_PORT-}
if [ -n "${CLAMAV_HTTP_PROXY_SERVER+set}${CLAMAV_HTTP_PROXY_PORT+set}" ]; then
  if ! matches "$proxy_server" '^(https?://)?[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$' || ! matches "$proxy_port" '^[1-9][0-9]{0,4}$' \
    || [ "$proxy_port" -gt 65535 ]; then
    give_up "CLAMAV_HTTP_PROXY_SERVER（host）と CLAMAV_HTTP_PROXY_PORT（1〜65535）は揃えて正しい形にしてください"
  fi
fi

for directory in /var/lib/clamav /run/clamav /var/log/clamav /tmp; do
  if [ ! -d "$directory" ] || [ ! -w "$directory" ]; then
    give_up "$directory に書けません。image の VOLUME と owner、task definition の mountPoints を確かめてください"
  fi
done

# 前の起動（restartPolicy）の残り
rm -f /run/clamav/clamd.sock /run/clamav/clamd.pid /run/clamav/freshclam.pid

# root filesystem は読取り専用なので、実行時の設定は volume に作る。初回の取得では clamd がまだ無いため通知せず、署名を試し読み
# しない（memory を2組分使わない。公式 image の入口と同じ）
runtime_conf=/run/clamav/freshclam.conf
initial_conf=/run/clamav/freshclam-initial.conf
write_configuration() {
  cat /etc/clamav/freshclam.conf > "$runtime_conf" || return 1
  if [ -n "$mirror" ]; then
    echo "PrivateMirror $mirror" >> "$runtime_conf" || return 1
  fi
  if [ -n "$proxy_server" ]; then
    printf 'HTTPProxyServer %s\nHTTPProxyPort %s\n' "$proxy_server" "$proxy_port" >> "$runtime_conf" || return 1
  fi
  sed -e '/^NotifyClamd/d' -e '/^TestDatabases/d' "$runtime_conf" > "$initial_conf" || return 1
  echo 'TestDatabases no' >> "$initial_conf"
}
write_configuration || give_up "$runtime_conf を作れません"

# 署名 file の作成時刻（epoch 秒）。CVD・CLD の先頭は「ClamAV-VDB:」で始まる : 区切りの header で、9番目が作成時刻。読めなければ空
created_at() {
  header=$(head -c 512 "$1" 2>/dev/null | tr -d '\000' | head -n 1)
  case "$header" in
    ClamAV-VDB:*) ;;
    *) return ;;
  esac
  epoch=$(printf '%s\n' "$header" | cut -d: -f9 | tr -d ' \r')
  if matches "$epoch" '^[1-9][0-9]{8,10}$'; then
    echo "$epoch"
  fi
}

# main と daily の署名があり、daily が鮮度の上限以内か。だめなら reason に理由を入れる
reason=''
age_hours=0
signatures_fresh() {
  if [ ! -f /var/lib/clamav/main.cvd ] && [ ! -f /var/lib/clamav/main.cld ]; then
    reason='main の署名がありません'
    return 1
  fi
  newest=0
  for file in /var/lib/clamav/daily.cvd /var/lib/clamav/daily.cld; do
    created=$(created_at "$file")
    if [ -n "$created" ] && [ "$created" -gt "$newest" ]; then
      newest=$created
    fi
  done
  if [ "$newest" -eq 0 ]; then
    reason='daily の署名が無いか、作成時刻を読めません'
    return 1
  fi
  age=$(($(date +%s) - newest))
  age_hours=$((age / 3600))
  if [ "$age" -lt -86400 ]; then
    reason='daily の署名の作成時刻が未来です（時計を確かめてください）'
    return 1
  fi
  if [ "$age" -gt $((max_age_hours * 3600)) ]; then
    reason="daily の署名が古すぎます（${age_hours} 時間前。上限 ${max_age_hours} 時間）"
    return 1
  fi
}

# 応答の無い取得を待ち続けない（超えたら止めて、手元の署名の鮮度で決める）
update_signatures() {
  timeout -k 10 "$update_max_seconds" freshclam --stdout --config-file="$initial_conf" &
  wait "$!"
}

delay=60
while :; do
  update_signatures
  update_code=$?
  if signatures_fresh; then
    if [ "$update_code" -ne 0 ]; then
      log "WARN freshclam が失敗しました（終了 code $update_code）。daily の署名は ${age_hours} 時間前で上限（${max_age_hours} 時間）以内のため、clamd を起動します"
    fi
    break
  fi
  log "WARN ${reason}。freshclam の終了 code は ${update_code}。${delay} 秒後にやり直します（それまで upload は quarantine に留まります）"
  pause "$delay"
  delay=$((delay * 2))
  if [ "$delay" -gt "$retry_max_seconds" ]; then
    delay=$retry_max_seconds
  fi
done

# 署名の更新。落ちても clamd は動き続けるため、ここで起こし直す
(
  while :; do
    freshclam --daemon --foreground --stdout --config-file="$runtime_conf"
    log "WARN freshclam が終了しました。60 秒後に起こし直します"
    sleep 60
  done
) &

log "clamd を起動します（daily の署名は ${age_hours} 時間前）"
clamd --foreground --config-file=/etc/clamav/clamd.conf &
clamd_pid=$!
wait "$clamd_pid"
give_up "clamd が終了しました（終了 code $?）"
