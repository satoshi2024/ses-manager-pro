#!/usr/bin/env bash
# infra/ecs/clamav/ses-clamav-entrypoint.sh の試験（ENT-AWS-P01b）。freshclam・clamd を stub にし、待ち時間だけを縮めた写しを /bin/sh
# （CI の runner と Git for Windows では dash）で動かす。docker・network は使わない。実 container での確認は verify-clamav-image.sh。
#   bash scripts/release/clamav-entrypoint-test.sh
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source_dir="$here/../../infra/ecs/clamav"
work="$(mktemp -d)"
shell="$(command -v dash || command -v sh)"
trap 'rm -rf "$work"' EXIT

root="$work/root"
mkdir -p "$work/bin"
# path と待ち時間だけを置き換える（判定の論理はそのまま）
sed -e "s#/var/lib/clamav#$root/var/lib/clamav#g; s#/run/clamav#$root/run/clamav#g; s#/var/log/clamav#$root/var/log/clamav#g; s#/etc/clamav#$root/etc/clamav#g" \
  -e "s#log/clamav /tmp; do#log/clamav $root/tmp; do#" \
  -e 's/^min_run_seconds=90$/min_run_seconds=2/; s/^update_max_seconds=600$/update_max_seconds=2/; s/^delay=60$/delay=30/; s/^    sleep 60$/    sleep 30/' \
  "$source_dir/ses-clamav-entrypoint.sh" > "$work/entry.sh"
for replaced in 'min_run_seconds=2' 'update_max_seconds=2' 'delay=30' "log/clamav $root/tmp; do"; do
  if ! grep -qF "$replaced" "$work/entry.sh"; then
    echo "NG 入口の置換え（$replaced）に失敗した: 試験を入口に合わせて直す"
    exit 1
  fi
done

cat > "$work/bin/freshclam" <<'EOF'
#!/bin/sh
echo "freshclam $*" >> "$STUB_LOG"
case "$*" in *--daemon*) exec sleep 60 ;; esac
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

export STUB_LOG="$work/stub.log"
cases=0
mismatched=0

reset() {
  rm -rf "$root"
  mkdir -p "$root/var/lib/clamav" "$root/run/clamav" "$root/var/log/clamav" "$root/tmp" "$root/etc/clamav"
  cp "$source_dir/clamd.conf" "$source_dir/freshclam.conf" "$root/etc/clamav/"
  : > "$STUB_LOG"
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
  # shellcheck disable=SC2086
  env PATH="$work/bin:$PATH" "$@" "$shell" "$work/entry.sh" > "$work/out.txt" 2>&1 &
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
    sed 's/^/    /' "$work/out.txt" "$STUB_LOG"
    mismatched=$((mismatched + 1))
  fi
}
# clamd が起動するまで（最大 $1 秒）
started() {
  local i=0
  while [ "$i" -lt $(($1 * 5)) ]; do
    if grep -q '^clamd --foreground' "$STUB_LOG"; then return 0; fi
    sleep 0.2
    i=$((i + 1))
  done
  return 1
}
# expect_start <名前> <stdout に要る文言> [環境変数...]
expect_start() {
  local name="$1" text="$2" state=ng
  shift 2
  start "$@"
  if started 8 && grep -qF -- "$text" "$work/out.txt"; then state=ok; fi
  finish
  result "$name" "$state"
}
# expect_wait <名前> <stdout に要る文言> [環境変数...]: clamd を起こさずに待つ
expect_wait() {
  local name="$1" text="$2" state=ng i=0
  shift 2
  start "$@"
  while [ "$i" -lt 40 ] && ! grep -qF -- "$text" "$work/out.txt"; do sleep 0.2; i=$((i + 1)); done
  if grep -qF -- "$text" "$work/out.txt" && kill -0 "$entry" 2> /dev/null && ! started 1; then state=ok; fi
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
  if [ "$code" -eq 1 ] && [ "$elapsed" -ge 1 ] && grep -qF -- "$text" "$work/out.txt" && ! grep -q '^clamd' "$STUB_LOG"; then state=ok; fi
  result "$name" "$state"
}
fresh() { reset; signature main.cvd 8000000; signature daily.cvd "${1:-3600}"; }

hour=3600
fresh; expect_start '署名が新しく freshclam も成功 → 起動' 'clamd を起動します（daily の署名は 1 時間前）'
fresh; expect_start '署名が新しく freshclam が失敗（配布元に届かない・bytecode だけの失敗） → WARN を出して起動' 'WARN freshclam が失敗しました（終了 code 17）' STUB_FRESHCLAM_CODE=17
fresh; expect_start '取得が応答しない → 打ち切って手元の署名で起動' 'WARN freshclam が失敗しました' STUB_FRESHCLAM_HANG=1
fresh $((48 * hour - 120)); expect_start '既定の上限（48 時間）の手前 → 起動' 'clamd を起動します'
fresh $((48 * hour + 120)); expect_wait 'freshclam が成功しても署名が古い（429・cool-down） → 待つ' '古すぎます（48 時間前。上限 48 時間）。freshclam の終了 code は 0'
fresh $((48 * hour + 120)); expect_wait '署名が古く freshclam も失敗 → 待つ' '古すぎます' STUB_FRESHCLAM_CODE=17
fresh $((100 * hour)); expect_start '上限を 168 時間にすると起動' 'clamd を起動します' CLAMAV_MAX_SIGNATURE_AGE_HOURS=168
fresh $((2 * hour)); expect_wait '上限を 1 時間にすると待つ' '上限 1 時間' CLAMAV_MAX_SIGNATURE_AGE_HOURS=1
reset; signature daily.cvd 60; expect_wait 'main が無い → 待つ' 'main の署名がありません'
reset; signature main.cvd 60; expect_wait 'daily が無い → 待つ' 'daily の署名が無いか'
reset; expect_wait '署名が1つも無い → 待つ' 'main の署名がありません'
fresh; echo 'not a signature file:1:2:3:4:5:6:7:1764000000' > "$root/var/lib/clamav/daily.cvd"; expect_wait 'header が署名でない → 待つ' '作成時刻を読めません'
fresh; printf 'ClamAV-VDB:29 Nov 2026 03-24 -0500:1:1:90:X:X:builder' > "$root/var/lib/clamav/daily.cvd"; expect_wait '作成時刻の無い古い形式 → 待つ' '作成時刻を読めません'
fresh -200000; expect_wait '作成時刻が未来 → 待つ' '作成時刻が未来です'
fresh $((400 * hour)); signature daily.cld 60; expect_start '古い daily.cvd と新しい daily.cld → 新しい方で決めて起動' 'clamd を起動します（daily の署名は 0 時間前）'
reset; signature main.cld 60; signature daily.cld 60; expect_start 'main・daily とも cld → 起動' 'clamd を起動します'

for hours in 0 169 1.5 abc 048 '' '48
1'; do
  fresh; expect_refused "CLAMAV_MAX_SIGNATURE_AGE_HOURS='${hours//$'\n'/<改行>}' → 拒む" '1〜168 の整数' "CLAMAV_MAX_SIGNATURE_AGE_HOURS=$hours"
done
for mirror in '' 'a b' 'user:pass@mirror.example' 'https://mirror.example/path' $'mirror.example\nUser root'; do
  fresh; expect_refused "CLAMAV_PRIVATE_MIRROR='${mirror//$'\n'/<改行>}' → 拒む" 'CLAMAV_PRIVATE_MIRROR' "CLAMAV_PRIVATE_MIRROR=$mirror"
done
fresh; expect_refused 'proxy の port が無い → 拒む' '揃えて' CLAMAV_HTTP_PROXY_SERVER=proxy.example
fresh; expect_refused 'proxy の server が無い → 拒む' '揃えて' CLAMAV_HTTP_PROXY_PORT=3128
fresh; expect_refused 'proxy の port が範囲の外 → 拒む' '揃えて' CLAMAV_HTTP_PROXY_SERVER=proxy.example CLAMAV_HTTP_PROXY_PORT=70000
fresh; expect_refused 'proxy に口座 → 拒む' '揃えて' CLAMAV_HTTP_PROXY_SERVER=http://user:pass@proxy.example CLAMAV_HTTP_PROXY_PORT=3128

# mirror・proxy は実行時の設定に書かれ、初回の設定は clamd に通知せず署名を試し読みしない
fresh
start CLAMAV_PRIVATE_MIRROR=https://mirror.example:8443 CLAMAV_HTTP_PROXY_SERVER=http://proxy.example CLAMAV_HTTP_PROXY_PORT=3128
state=ng
if started 8; then
  sleep 0.5
  runtime="$root/run/clamav/freshclam.conf"
  initial="$root/run/clamav/freshclam-initial.conf"
  if grep -Fxq 'PrivateMirror https://mirror.example:8443' "$runtime" && grep -Fxq 'HTTPProxyServer http://proxy.example' "$runtime" \
    && grep -Fxq 'HTTPProxyPort 3128' "$runtime" && grep -q '^NotifyClamd ' "$runtime" \
    && grep -Fxq 'PrivateMirror https://mirror.example:8443' "$initial" && grep -Fxq 'TestDatabases no' "$initial" && ! grep -q '^NotifyClamd' "$initial" \
    && grep -q "^freshclam --stdout --config-file=$initial" "$STUB_LOG" && grep -q "^freshclam --daemon .*--config-file=$runtime" "$STUB_LOG"; then
    state=ok
  fi
fi
finish
result 'mirror・proxy を実行時の設定に書く' "$state"

fresh
start STUB_CLAMD_SECONDS=1
code=0
wait "$entry" || code=$?
state=ng
if [ "$code" -eq 1 ] && grep -qF 'clamd が終了しました（終了 code 137）' "$work/out.txt"; then state=ok; fi
result 'clamd が落ちたら終了 code 1 で container を終わらせる' "$state"

fresh
start
state=ng
if started 8; then finish; if [ "$code" -eq 0 ] && grep -q '^clamd TERM' "$STUB_LOG"; then state=ok; fi; fi
result 'SIGTERM で clamd を止めて 0 で終わる' "$state"

fresh
rmdir "$root/var/log/clamav"
expect_refused '書けない volume → 拒む' 'に書けません'

echo "clamav-entrypoint self-test (${shell}): $cases cases, $mismatched mismatched"
[ "$mismatched" -eq 0 ]
