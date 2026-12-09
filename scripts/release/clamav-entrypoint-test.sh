#!/usr/bin/env bash
# infra/ecs/clamav/ses-clamav-entrypoint.sh の試験（ENT-AWS-P01b・P01c）。freshclam・clamd を stub にし、待ち時間だけを縮めた写しを
# /bin/sh（CI の runner と Git for Windows では dash）で動かす。docker・network は使わない。実 container での確認は verify-clamav-image.sh。
#   bash scripts/release/clamav-entrypoint-test.sh
# 最後に、入口が起こした process が1つも残っていないことを確かめる。途中で止められた時も、残った process を終わらせてから終わる。
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source_dir="$here/../../infra/ecs/clamav"
work="$(mktemp -d)"
root="$work/root"
stub_log="$work/stub.log"
shell="$(command -v dash || command -v sh)"

# この試験が起こした入口と、その子孫の pid。入口にだけ渡す環境変数（この試験の一時 directory を含むので他と重ならない）で見分ける。
# この試験の process 自身は持たない（export しない）
leftovers() {
  local process
  for process in /proc/[0-9]*; do
    # pipe にしない: grep -q が先に終わると前段が SIGPIPE で落ち、pipefail で残りを見落とす（-z は NUL 区切りで読む）
    if grep -qzFx "STUB_LOG=$stub_log" "$process/environ" 2> /dev/null; then
      echo "${process#/proc/}"
    fi
  done
}
cleanup() {
  local pid
  for pid in $(leftovers); do
    kill -KILL "$pid" 2> /dev/null || true
  done
  rm -rf "$work"
}
trap cleanup EXIT
trap 'exit 143' TERM INT HUP

mkdir -p "$work/bin"
# path と待ち時間だけを置き換える（判定の論理はそのまま）
sed -e "s#/var/lib/clamav#$root/var/lib/clamav#g; s#/run/clamav#$root/run/clamav#g; s#/var/log/clamav#$root/var/log/clamav#g; s#/etc/clamav#$root/etc/clamav#g" \
  -e "s#log/clamav /tmp; do#log/clamav $root/tmp; do#" \
  -e 's/^min_run_seconds=90$/min_run_seconds=2/; s/^update_max_seconds=600$/update_max_seconds=2/; s/^delay=60$/delay=30/' \
  -e 's/^updater_retry_seconds=60$/updater_retry_seconds=30/; s/^watch_interval_seconds=3600$/watch_interval_seconds=2/' \
  -e 's/^full_update_max_seconds=3600$/full_update_max_seconds=5/' \
  "$source_dir/ses-clamav-entrypoint.sh" > "$work/entry.sh"
for replaced in 'min_run_seconds=2' 'update_max_seconds=2' 'full_update_max_seconds=5' 'delay=30' 'updater_retry_seconds=30' 'watch_interval_seconds=2' \
  "log/clamav $root/tmp; do"; do
  if ! grep -qF "$replaced" "$work/entry.sh"; then
    echo "NG 入口の置換え（$replaced）に失敗した: 試験を入口に合わせて直す"
    exit 1
  fi
done

cat > "$work/bin/freshclam" <<'EOF'
#!/bin/sh
echo "freshclam $*" >> "$STUB_LOG"
case "$*" in
  *--daemon*)
    trap 'echo "freshclam TERM" >> "$STUB_LOG"; exit 0' TERM
    [ -n "${STUB_DAEMON_EXITS:-}" ] && exit 1
    while :; do sleep 1; done
    ;;
esac
ls -d "$STUB_DATABASE"/tmp* 2> /dev/null | sed 's#.*/#freshclam sees #' >> "$STUB_LOG"
# 配布元から署名の全て（main・daily）を取った時と同じ形の file を書く（image は署名を持たないため、新しい task の最初の取得はこれ）
if [ -n "${STUB_FRESHCLAM_FETCHES:-}" ]; then
  for name in main daily; do
    printf '%-512s' "ClamAV-VDB:08 Dec 2026 03-24 -0500:1:1:90:X:X:builder:$(date +%s)" > "$STUB_DATABASE/$name.cvd"
  done
fi
[ -n "${STUB_FRESHCLAM_HANG:-}" ] && exec sleep 60
exit "${STUB_FRESHCLAM_CODE:-0}"
EOF
cat > "$work/bin/clamd" <<'EOF'
#!/bin/sh
echo "clamd $*" >> "$STUB_LOG"
trap 'echo "clamd TERM" >> "$STUB_LOG"; exit 0' TERM
count=0
while [ "$count" -lt "${STUB_CLAMD_SECONDS:-60}" ]; do sleep 1; count=$((count + 1)); done
exit 137
EOF
chmod +x "$work/bin/freshclam" "$work/bin/clamd"
# Alpine の busybox の timeout と同じ形の stub（実の image は coreutils を入れないため、busybox の applet が動く見込み）。自分を PROG に
# 置き換え（exec）、見張りの process が上限で TERM を、-k の秒の後にまだ動いていれば KILL を送る。打ち切られた時の終了 code は、PROG を
# 止めた signal の code（TERM なら 143）で、host の GNU の coreutils の 124 にはならない。この dir を PATH の先に置いた case だけが使う
mkdir -p "$work/busybox"
cat > "$work/busybox/timeout" <<'EOF'
#!/bin/sh
kill_after=0
if [ "$1" = -k ]; then kill_after=$2; shift 2; fi
limit=$1
shift
target=$$
(
  i=0
  while [ "$i" -lt "$limit" ]; do sleep 1; kill -0 "$target" 2> /dev/null || exit 0; i=$((i + 1)); done
  kill -TERM "$target" 2> /dev/null || exit 0
  i=0
  while [ "$i" -lt "$kill_after" ]; do sleep 1; kill -0 "$target" 2> /dev/null || exit 0; i=$((i + 1)); done
  kill -KILL "$target" 2> /dev/null
) &
exec "$@"
EOF
chmod +x "$work/busybox/timeout"

cases=0
mismatched=0

reset() {
  rm -rf "$root"
  mkdir -p "$root/var/lib/clamav" "$root/run/clamav" "$root/var/log/clamav" "$root/tmp" "$root/etc/clamav"
  cp "$source_dir/clamd.conf" "$source_dir/freshclam.conf" "$root/etc/clamav/"
  : > "$stub_log"
}
# signature <file 名> <作成時刻の何秒前か>: 実物と同じ形（512 byte に空白で詰めた header の後に圧縮した中身。9番目が epoch）
signature() {
  local epoch header
  epoch=$(($(date +%s) - $2))
  header="ClamAV-VDB:29 Nov 2026 03-24 -0500:27800:2071000:90:X:X:builder:$epoch"
  { printf '%-512s' "$header"; printf '\037\213\010\000binary\n:1:2:3'; } > "$root/var/lib/clamav/$1"
}
# start [環境変数=値...]: 入口を裏で動かす
start() {
  env PATH="$work/bin:$PATH" STUB_LOG="$stub_log" STUB_DATABASE="$root/var/lib/clamav" "$@" "$shell" "$work/entry.sh" > "$work/out.txt" 2>&1 &
  entry=$!
}
finish() {
  kill -TERM "$entry" 2> /dev/null || true
  code=0
  wait "$entry" || code=$?
}
result() {
  cases=$((cases + 1))
  if [ "$2" = ok ]; then
    echo "OK $1"
  else
    echo "NG $1"
    sed 's/^/    /' "$work/out.txt" "$stub_log"
    mismatched=$((mismatched + 1))
  fi
}
# logged <file> <文言> <秒>: 文言が出るまで（最大の秒数）待つ
logged() {
  local i=0
  while [ "$i" -lt $(($3 * 5)) ]; do
    if grep -qF -- "$2" "$1"; then return 0; fi
    sleep 0.2
    i=$((i + 1))
  done
  return 1
}
# clamd が起動するまで（最大 $1 秒）
started() {
  logged "$stub_log" 'clamd --foreground' "$1"
}
age_warning='[ses-clamav] WARN signature-age'
age_warnings() {
  grep -cF -- "$age_warning" "$work/out.txt" || true
}
# expect_start <名前> <stdout に要る文言> [環境変数...]
expect_start() {
  local name="$1" text="$2" state=ng
  shift 2
  start "$@"
  if started 8 && logged "$work/out.txt" "$text" 2; then state=ok; fi
  finish
  result "$name" "$state"
}
# expect_wait <名前> <stdout に要る文言> [環境変数...]: clamd を起こさずに待つ
expect_wait() {
  local name="$1" text="$2" state=ng
  shift 2
  start "$@"
  if logged "$work/out.txt" "$text" 8 && kill -0 "$entry" 2> /dev/null && ! started 1; then state=ok; fi
  finish
  if [ "$code" -ne 0 ]; then state=ng; fi
  result "$name" "$state"
}
# expect_refused <名前> <stdout に要る文言> [環境変数...]: 最短稼働（縮めて2秒）の後に 1 で終わり、clamd を起こさない
expect_refused() {
  local name="$1" text="$2" state=ng begin elapsed
  shift 2
  begin=$(date +%s)
  start "$@"
  code=0
  wait "$entry" || code=$?
  elapsed=$(($(date +%s) - begin))
  if [ "$code" -eq 1 ] && [ "$elapsed" -ge 1 ] && grep -qF -- "$text" "$work/out.txt" && ! grep -q '^clamd' "$stub_log"; then state=ok; fi
  result "$name" "$state"
}
fresh() { reset; signature main.cvd 8000000; signature daily.cvd "${1:-3600}"; }

hour=3600

# ---- 起動するかの判定
fresh; expect_start '署名が新しく freshclam も成功 → 起動' 'clamd を起動します（daily の署名は 1 時間前）'
fresh; expect_start '署名が新しく freshclam が失敗（配布元に届かない・bytecode だけの失敗） → WARN を出して起動' 'WARN freshclam が失敗しました（終了 code 17）' STUB_FRESHCLAM_CODE=17
fresh; expect_start '取得が応答しない → 打ち切って手元の署名で起動' 'WARN freshclam が失敗しました' STUB_FRESHCLAM_HANG=1
fresh $((120 * hour - 120)); expect_start '既定の上限（120 時間）の手前 → 起動' 'clamd を起動します'
fresh $((120 * hour + 120)); expect_wait 'freshclam が成功しても署名が古い（429・cool-down） → 待つ' '古すぎます（120 時間前。上限 120 時間）。freshclam の終了 code は 0'
fresh $((120 * hour + 120)); expect_wait '署名が古く freshclam も失敗 → 待つ' '古すぎます' STUB_FRESHCLAM_CODE=17
fresh $((160 * hour)); expect_start '上限を 168 時間にすると起動' 'clamd を起動します' CLAMAV_MAX_SIGNATURE_AGE_HOURS=168
fresh $((2 * hour)); expect_wait '上限を 1 時間にすると待つ' '上限 1 時間' CLAMAV_MAX_SIGNATURE_AGE_HOURS=1
reset; signature daily.cvd 60; expect_wait 'main が無い → 待つ' 'main の署名がありません'
reset; signature main.cvd 60; expect_wait 'daily が無い → 待つ' 'daily の署名が無いか'
reset; expect_wait '署名が1つも無い → 待つ' 'main の署名がありません'
reset; expect_wait '署名が1つも無く freshclam も失敗（配布元に届かない） → 待つ' 'main の署名がありません。freshclam の終了 code は 17' STUB_FRESHCLAM_CODE=17
reset; expect_wait '署名が1つも無く取得が応答しない → 打ち切って待つ' 'main の署名がありません。freshclam の終了 code は 124' STUB_FRESHCLAM_HANG=1
# 署名の全てを取る取得（main が無い時）は、差分の取得（main がある時）より長く待ってから打ち切る（縮めて 5 秒と 2 秒）。打ち切った時は、
# 経路が遅いことが分かる WARN を出す
reset; begin=$(date +%s); start STUB_FRESHCLAM_HANG=1; state=ng
if logged "$work/out.txt" 'WARN 署名の取得が 5 秒で終わらないため止めました' 10; then
  elapsed=$(($(date +%s) - begin))
  if [ "$elapsed" -ge 4 ] && logged "$work/out.txt" 'main の署名がありません。freshclam の終了 code は 124' 2 && ! started 1; then state=ok; fi
fi
finish; result 'main が無い時（署名の全ての取得）は長い上限（縮めて 5 秒）で打ち切り、WARN を出して待つ' "$state"
fresh; begin=$(date +%s); start STUB_FRESHCLAM_HANG=1; state=ng
if started 8; then
  elapsed=$(($(date +%s) - begin))
  if [ "$elapsed" -le 4 ] && grep -qF 'WARN 署名の取得が 2 秒で終わらないため止めました' "$work/out.txt"; then state=ok; fi
fi
finish; result 'main がある時（差分の取得）は短い上限（縮めて 2 秒）で打ち切り、手元の署名で起動する' "$state"
# 打ち切りは終了 code でなく経過時間で判る: busybox の形の timeout（打ち切られた freshclam は TERM の 143 で終わる）でも WARN を出す
busybox_path="$work/busybox:$work/bin:$PATH"
reset; begin=$(date +%s); start PATH="$busybox_path" STUB_FRESHCLAM_HANG=1; state=ng
if logged "$work/out.txt" 'WARN 署名の取得が 5 秒で終わらないため止めました' 10; then
  elapsed=$(($(date +%s) - begin))
  if [ "$elapsed" -ge 4 ] && logged "$work/out.txt" 'main の署名がありません。freshclam の終了 code は 143' 2 && ! started 1; then state=ok; fi
fi
finish; result 'busybox の形の timeout で打ち切られ 143 で終わっても、main が無い時は長い上限（縮めて 5 秒）の打ち切りの WARN を出して待つ' "$state"
fresh; begin=$(date +%s); start PATH="$busybox_path" STUB_FRESHCLAM_HANG=1; state=ng
if started 8; then
  elapsed=$(($(date +%s) - begin))
  if [ "$elapsed" -le 4 ] && grep -qF 'WARN 署名の取得が 2 秒で終わらないため止めました' "$work/out.txt" \
    && grep -qF 'WARN freshclam が失敗しました（終了 code 143）' "$work/out.txt"; then state=ok; fi
fi
finish; result 'busybox の形の timeout で打ち切られ 143 で終わっても、main がある時は短い上限（縮めて 2 秒）の打ち切りの WARN を出して起動する' "$state"
# 上限より前に失敗で終わった取得は、終了 code が打ち切りの物と同じでも、打ち切りの WARN を出さない
for quick in 124 137 143; do
  fresh; start STUB_FRESHCLAM_CODE=$quick; state=ng
  if started 8 && logged "$work/out.txt" "WARN freshclam が失敗しました（終了 code $quick）" 2 && ! grep -qF 'WARN 署名の取得が' "$work/out.txt"; then
    state=ok
  fi
  finish; result "上限より前に終了 code $quick で終わった取得は、打ち切りの WARN を出さずに起動する" "$state"
done
# image は署名を持たないため、新しい task は署名の無い volume から始め、最初の取得で全てを取ってから clamd を起動する
reset; start STUB_FRESHCLAM_FETCHES=1; state=ng
if started 8 && logged "$work/out.txt" 'clamd を起動します（daily の署名は 0 時間前）' 2 && ! grep -qF 'WARN' "$work/out.txt" \
  && [ -f "$root/var/lib/clamav/main.cvd" ] && [ "$(grep -c '^freshclam --stdout' "$stub_log")" -eq 1 ]; then state=ok; fi
finish; result '署名が1つも無い状態から、最初の取得で全てを取れば WARN 無しで起動する' "$state"
fresh; echo 'not a signature file:1:2:3:4:5:6:7:1764000000' > "$root/var/lib/clamav/daily.cvd"; expect_wait 'header が署名でない → 待つ' '作成時刻を読めません'
fresh; printf 'ClamAV-VDB:29 Nov 2026 03-24 -0500:1:1:90:X:X:builder' > "$root/var/lib/clamav/daily.cvd"; expect_wait '作成時刻の無い古い形式 → 待つ' '作成時刻を読めません'
fresh -200000; expect_wait '作成時刻が未来 → 待つ' '作成時刻が未来です'
fresh $((400 * hour)); signature daily.cld 60; expect_start '古い daily.cvd と新しい daily.cld → 新しい方で決めて起動' 'clamd を起動します（daily の署名は 0 時間前）'
reset; signature main.cld 60; signature daily.cld 60; expect_start 'main・daily とも cld → 起動' 'clamd を起動します'

# ---- 鮮度の警告（48 時間。固定の語で検索できる）
fresh $((48 * hour + 120)); expect_start '48 時間を超えていれば、上限の手前でも起動の時に警告する' "$age_warning"
fresh $((120 * hour + 120)); expect_wait '古くて起動しない時も警告する' "$age_warning"
fresh $((48 * hour + 120)); start; state=ng
if started 8; then sleep 5; if [ "$(age_warnings)" -ge 3 ] && [ "$(age_warnings)" -le 5 ]; then state=ok; fi; fi
finish; result '超えている間は間隔ごとに警告を続ける（2 秒に縮めて 5 秒で 3〜5 回）' "$state"
fresh $((47 * hour)); start; state=ng
if started 8; then sleep 5; if [ "$(age_warnings)" -eq 0 ]; then state=ok; fi; fi
finish; result '48 時間以内なら警告しない' "$state"
fresh $((48 * hour - 4)); start; state=ng
if started 8 && logged "$work/out.txt" "$age_warning" 12; then state=ok; fi
finish; result '動いている間に 48 時間を超えたら警告する' "$state"
fresh $((48 * hour + 120)); start; state=ng
if started 8 && logged "$work/out.txt" "$age_warning" 4; then
  signature daily.cvd 60
  sleep 3
  before="$(age_warnings)"
  sleep 5
  if [ "$(age_warnings)" = "$before" ]; then state=ok; fi
fi
finish; result '署名が新しくなったら警告を止める' "$state"
fresh $((20 * hour)); start CLAMAV_MAX_SIGNATURE_AGE_HOURS=24; state=ng
if started 8; then sleep 3; if [ "$(age_warnings)" -eq 0 ]; then state=ok; fi; fi
finish; result '上限を 48 時間より短くしても、上限以内なら警告しない' "$state"
fresh $((24 * hour - 4)); start CLAMAV_MAX_SIGNATURE_AGE_HOURS=24; state=ng
if started 8 && logged "$work/out.txt" "$age_warning" 12; then state=ok; fi
finish; result '上限を 48 時間より短くしたら、その上限を超えた時に警告する' "$state"

# ---- 設定の値
for hours in 0 169 1.5 abc 048 '' '48
1'; do
  fresh; expect_refused "CLAMAV_MAX_SIGNATURE_AGE_HOURS='${hours//$'\n'/<改行>}' → 拒む" '1〜168 の整数' "CLAMAV_MAX_SIGNATURE_AGE_HOURS=$hours"
done
for mirror in '' 'a b' 'user:pass@mirror.example' 'https://mirror.example/path' $'mirror.example\nUser root' database.clamav.net https://DB.ClamAV.NET; do
  fresh; expect_refused "CLAMAV_PRIVATE_MIRROR='${mirror//$'\n'/<改行>}' → 拒む" 'CLAMAV_PRIVATE_MIRROR' "CLAMAV_PRIVATE_MIRROR=$mirror"
done
fresh; expect_start '公式の配布元に似た名前の社内の mirror は通す' 'clamd を起動します' CLAMAV_PRIVATE_MIRROR=myclamav.network.example
fresh; expect_refused 'proxy の port が無い → 拒む' '揃えて' CLAMAV_HTTP_PROXY_SERVER=proxy.example
fresh; expect_refused 'proxy の server が無い → 拒む' '揃えて' CLAMAV_HTTP_PROXY_PORT=3128
fresh; expect_refused 'proxy の port が範囲の外 → 拒む' '揃えて' CLAMAV_HTTP_PROXY_SERVER=proxy.example CLAMAV_HTTP_PROXY_PORT=70000
fresh; expect_refused 'proxy に口座 → 拒む' '揃えて' CLAMAV_HTTP_PROXY_SERVER=http://user:pass@proxy.example CLAMAV_HTTP_PROXY_PORT=3128

# mirror・proxy は実行時の設定に書かれ、初回の設定は clamd に通知せず署名を試し読みしない
fresh
start CLAMAV_PRIVATE_MIRROR=https://mirror.example:8443 CLAMAV_HTTP_PROXY_SERVER=http://proxy.example CLAMAV_HTTP_PROXY_PORT=3128
state=ng
if started 8; then
  runtime="$root/run/clamav/freshclam.conf"
  initial="$root/run/clamav/freshclam-initial.conf"
  if grep -Fxq 'PrivateMirror https://mirror.example:8443' "$runtime" && grep -Fxq 'HTTPProxyServer http://proxy.example' "$runtime" \
    && grep -Fxq 'HTTPProxyPort 3128' "$runtime" && grep -q '^NotifyClamd ' "$runtime" \
    && grep -Fxq 'PrivateMirror https://mirror.example:8443' "$initial" && grep -Fxq 'TestDatabases no' "$initial" && ! grep -q '^NotifyClamd' "$initial" \
    && grep -q "^freshclam --stdout --config-file=$initial" "$stub_log" && logged "$stub_log" "freshclam --daemon --foreground --stdout --config-file=$runtime" 4; then
    state=ok
  fi
fi
finish
result 'mirror・proxy を実行時の設定に書く' "$state"

# ---- process
# 打ち切った取得が残した一時 directory は、次の取得の前に消す（他の file は触らない）
fresh
mkdir "$root/var/lib/clamav/tmp.0123456789"
echo x > "$root/var/lib/clamav/tmp.0123456789/main.cvd"
echo x > "$root/var/lib/clamav/tmpkeep"
start
state=ng
if started 8 && [ ! -e "$root/var/lib/clamav/tmp.0123456789" ] && grep -q 'freshclam sees tmpkeep' "$stub_log" \
  && ! grep -q 'freshclam sees tmp\.' "$stub_log"; then state=ok; fi
finish
result '取得の前に tmp.* を消す' "$state"

fresh
start STUB_DAEMON_EXITS=1
state=ng
if started 8 && logged "$work/out.txt" 'WARN freshclam が終了しました' 4; then state=ok; fi
finish
result '更新の daemon が終わったら WARN を出し、clamd は動かし続ける' "$state"

fresh
start STUB_CLAMD_SECONDS=1
code=0
wait "$entry" || code=$?
state=ng
if [ "$code" -eq 1 ] && grep -qF 'clamd が終了しました（終了 code 137）' "$work/out.txt" && logged "$stub_log" 'freshclam TERM' 4; then state=ok; fi
result 'clamd が落ちたら更新の daemon も止め、終了 code 1 で container を終わらせる' "$state"

fresh
start
state=ng
if started 8 && logged "$stub_log" 'freshclam --daemon' 4; then
  finish
  if [ "$code" -eq 0 ] && grep -q '^clamd TERM' "$stub_log" && logged "$stub_log" 'freshclam TERM' 4; then state=ok; fi
fi
result 'SIGTERM で clamd と更新の daemon を止めて 0 で終わる' "$state"

fresh
start STUB_FRESHCLAM_HANG=1
state=ng
if logged "$stub_log" 'freshclam --stdout' 8; then
  begin=$(date +%s)
  finish
  if [ "$code" -eq 0 ] && [ $(($(date +%s) - begin)) -le 3 ]; then state=ok; fi
fi
result '取得の最中の SIGTERM にもすぐに応じる' "$state"

fresh
rmdir "$root/var/log/clamav"
expect_refused '書けない volume → 拒む' 'に書けません'

# ---- 残った process（入口が終わった後に、裏の freshclam・sleep・待ちの shell が残らない）
remaining=''
for _ in $(seq 1 20); do
  remaining="$(leftovers)"
  if [ -z "$remaining" ]; then break; fi
  sleep 0.5
done
cases=$((cases + 1))
if [ -z "$remaining" ]; then
  echo 'OK 入口が起こした process が1つも残らない'
else
  echo 'NG 入口が起こした process が残った:'
  for pid in $remaining; do
    echo "    $pid $({ tr '\0' ' ' < "/proc/$pid/cmdline"; } 2> /dev/null || true)"
  done
  mismatched=$((mismatched + 1))
fi

echo "clamav-entrypoint self-test (${shell}): $cases cases, $mismatched mismatched"
[ "$mismatched" -eq 0 ]
