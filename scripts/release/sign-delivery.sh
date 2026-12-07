#!/usr/bin/env bash
# 納品物の checksum の一覧（SHA256SUMS）に署名する（ENT-AWS-P8。release の job の、tag の時だけ動かす）。
#
#   RELEASE_SIGNING_KEY=<Ed25519 の秘密鍵の PEM> bash scripts/release/sign-delivery.sh <assemble_delivery.py が作った directory> [<公開鍵の file>]
#
# - 秘密鍵は環境変数だけで受け取り、値も path も出力しない。一時的な file は自分だけが読める物にし、終わったら消す。
# - 公開鍵（既定は scripts/release/signing/release-signing-public-key.txt）と対になる鍵でなければ署名しない。企業が持っている公開鍵で
#   確かめられない一式を、渡さないためである。
# - 署名した後、公開鍵で確かめる。試しの一式には署名しない。
set -euo pipefail
export LC_ALL=C

fail() {
  echo "FAIL $*" >&2
  exit 1
}
key="${RELEASE_SIGNING_KEY:-}"
# 子の process に渡さない
unset RELEASE_SIGNING_KEY
stage="${1:-}"
public_key="${2:-$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/signing/release-signing-public-key.txt}"
[ -n "$stage" ] && [ -f "$stage/SHA256SUMS" ] && [ -f "$stage/release-manifest.json" ] || fail '納品物の directory が違う'
[ ! -e "$stage/SHA256SUMS.sig" ] || fail '既に署名がある'
grep -Eq '^  "trial": false,$' "$stage/release-manifest.json" || fail '試しの一式には署名しない'
[ -n "$key" ] || fail 'secret RELEASE_SIGNING_KEY が無い。署名の無い正式の納品物は作らない（scripts/release/signing/README.md）'
[ -f "$public_key" ] || fail '公開鍵が repo に無い（scripts/release/signing/README.md の手順で置く）。企業が確かめられない署名は付けない'
[[ "$(openssl version)" =~ ^OpenSSL\ ([0-9]+)\. ]] && [ "${BASH_REMATCH[1]}" -ge 3 ] || fail 'OpenSSL 3.0 以上が要る'

umask 077
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
trap 'exit 130' INT TERM
printf '%s\n' "$key" | tr -d '\r' > "$work/key"
key=''
openssl pkey -in "$work/key" -passin pass: -pubout -outform DER -out "$work/own.der" 2> /dev/null < /dev/null || fail '秘密鍵を読めない（PEM・passphrase 無し）'
openssl pkey -pubin -in "$public_key" -outform DER -out "$work/public.der" 2> /dev/null < /dev/null || fail '公開鍵を読めない'
# Ed25519 の公開鍵の DER は 44 byte で、初めの 12 byte が決まっている
for name in own public; do
  [ "$(od -An -v -tx1 -N12 "$work/$name.der" | tr -d ' \n')" = 302a300506032b6570032100 ] && [ "$(wc -c < "$work/$name.der" | tr -d ' ')" = 44 ] \
    || fail 'Ed25519 の鍵でない'
done
cmp -s "$work/own.der" "$work/public.der" || fail '秘密鍵が、repo の公開鍵と対でない（どちらかが古い）'

openssl pkeyutl -sign -rawin -inkey "$work/key" -in "$stage/SHA256SUMS" -out "$work/signature" 2> /dev/null < /dev/null || fail '署名できない'
rm -f "$work/key"
[ "$(wc -c < "$work/signature" | tr -d ' ')" = 64 ] || fail '署名の大きさが違う'
openssl pkeyutl -verify -pubin -inkey "$public_key" -rawin -in "$stage/SHA256SUMS" -sigfile "$work/signature" > /dev/null 2>&1 || fail '署名を公開鍵で確かめられない'
umask 022
cp "$work/signature" "$stage/SHA256SUMS.sig"
echo "署名した。公開鍵の指紋: $(sha256sum < "$work/public.der" | cut -d' ' -f1)"
