#!/usr/bin/env bash
# delivery/verify-delivery.sh と sign-delivery.sh の試験（ENT-AWS-P8）。鍵は試験の中で作る使い捨てで、終わったら消える。network は使わない。
#   bash scripts/release/verify-delivery-test.sh [<一式を残す directory>]
# directory を渡すと、確かめる場合の表（cases.tsv）と場合ごとの一式・署名した一式・公開鍵・指紋をそこへ残す（PowerShell 版の試験が
# 同じ表を流す。秘密鍵は残さない）。
set -euo pipefail
export LC_ALL=C

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
keep="${1:-}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
cases=0
mismatched=0
verify=''
# run <名前> <終了 code> <出力に要る文> <命令...>
run() {
  local title="$1" expected="$2" text="$3" rc=0
  shift 3
  cases=$((cases + 1))
  "$@" > "$work/out.txt" 2>&1 < /dev/null || rc=$?
  if [ "$rc" -eq "$expected" ] && { [ -z "$text" ] || grep -qF -- "$text" "$work/out.txt"; }; then
    echo "OK $title"
  else
    echo "NG $title（rc=$rc、期待 $expected: $text）"
    sed 's/^/    /' "$work/out.txt"
    mismatched=$((mismatched + 1))
  fi
}

openssl genpkey -algorithm ed25519 -out "$work/key" 2> /dev/null
openssl pkey -in "$work/key" -pubout -out "$work/public.txt"
openssl genpkey -algorithm ed25519 -out "$work/other-key" 2> /dev/null
openssl pkey -in "$work/other-key" -pubout -out "$work/other-public.txt"
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$work/rsa-key" 2> /dev/null
openssl pkey -in "$work/rsa-key" -pubout -out "$work/rsa-public.txt"
fingerprint() {
  openssl pkey -pubin -in "$1" -outform DER | sha256sum | cut -d' ' -f1
}
fp="$(fingerprint "$work/public.txt")"

sums() {
  (cd "$1" && find . -type f ! -name SHA256SUMS ! -name SHA256SUMS.sig | sed 's#^\./##' | sort | while read -r name; do
    printf '%s  %s\n' "$(sha256sum < "$name" | cut -d' ' -f1)" "$name"
  done) > "$work/sums"
  cp "$work/sums" "$1/SHA256SUMS"
}
# new <trial>: 小さい一式（directory の名前に空白を入れる）
package="$work/delivery dir/package"
new() {
  rm -rf "$package"
  mkdir -p "$package/images" "$package/sbom"
  cp "$here/delivery/verify-delivery.sh" "$here/delivery/verify-delivery.ps1" "$package/"
  printf '{\n  "package": "x",\n  "version": "v2026.12.1",\n  "commit": "0123456789ab",\n  "trial": %s,\n  "images": []\n}\n' "$1" > "$package/release-manifest.json"
  printf 'image' > "$package/images/app.oci.tar"
  printf '{}\n' > "$package/sbom/application.cdx.json"
  sums "$package"
  verify="$package/verify-delivery.sh"
}
sign() {
  RELEASE_SIGNING_KEY="$(cat "${1:-$work/key}")" bash "$here/sign-delivery.sh" "$package" "${2:-$work/public.txt}"
}
check() {
  bash "$verify" --public-key "$work/public.txt" --public-key-sha256 "$fp" "$@"
}

# ---- 1. 署名（sign-delivery.sh）
new false
run '署名する' 0 "公開鍵の指紋: $fp" sign
run '署名は 64 byte' 0 64 wc -c "$package/SHA256SUMS.sig"
run '2 回は署名しない' 1 '既に署名がある' sign
new true
run '試しの一式には署名しない' 1 '試しの一式には署名しない' sign
new false
run 'secret が無い' 1 'secret RELEASE_SIGNING_KEY が無い' bash "$here/sign-delivery.sh" "$package" "$work/public.txt"
run '公開鍵が repo に無い' 1 '公開鍵が repo に無い' sign "$work/key" "$work/none.txt"
run '公開鍵と対でない' 1 'repo の公開鍵と対でない' sign "$work/other-key"
run 'Ed25519 でない鍵' 1 'Ed25519 の鍵でない' sign "$work/rsa-key" "$work/rsa-public.txt"
run 'PEM でない値' 1 '秘密鍵を読めない' sign "$work/public.txt"
openssl pkey -in "$work/key" -aes256 -passout pass:throwaway -out "$work/encrypted-key" 2> /dev/null
run 'passphrase の付いた鍵' 1 '秘密鍵を読めない' sign "$work/encrypted-key"
run '失敗した時は署名を残さない' 1 '' test -e "$package/SHA256SUMS.sig"
# 秘密鍵を出力・一時的な file に残さない
mkdir "$work/tmp"
cases=$((cases + 1))
TMPDIR="$work/tmp" sign > "$work/out.txt" 2>&1
if grep -qF "$(sed -n 2p "$work/key")" "$work/out.txt" || [ -n "$(ls -A "$work/tmp")" ] || grep -rqF "$(sed -n 2p "$work/key")" "$package"; then
  echo 'NG 秘密鍵が残っている'
  mismatched=$((mismatched + 1))
else
  echo 'OK 秘密鍵を出力にも file にも残さない'
fi

# ---- 2. 確かめる（verify-delivery.sh）。PowerShell 版（verify-delivery.ps1）と同じ表で確かめる
# 表の 1 行 = vcase <名前> <終了 code> <bash 版の出力に要る文> <PowerShell 版の出力に要る文> <引数の記号...>。今の $package を確かめる。
# 記号: KEY・RELKEY（作業の directory からの相対の path）・OTHERKEY・NOKEYFILE・BADKEY（公開鍵の file）、FP・UPPERFP・OTHERFP・
# ZEROFP・SHORTFP（指紋）、TRIAL（試しとして）、UNKNOWN（知らない指定）、OLDSSL・LIBRESSL（OpenSSL 3 でない openssl を先に見つける）。
# directory を渡された時は、場合ごとの一式の写しと表（cases.tsv）を残し、DeliveryToolScriptTest が同じ表を PowerShell 版に流す。
other_fp="$(fingerprint "$work/other-public.txt")"
printf 'not a public key\n' > "$work/not-a-key.txt"
for kind in old-openssl:'OpenSSL 1.1.1w  11 Sep 2023' libressl:'LibreSSL 3.3.6'; do
  mkdir -p "$work/bin-${kind%%:*}"
  printf '#!/bin/sh\necho "%s"\n' "${kind#*:}" > "$work/bin-${kind%%:*}/openssl"
  chmod +x "$work/bin-${kind%%:*}/openssl"
done
number=0
if [ -n "$keep" ]; then
  mkdir -p "$keep/cases"
  : > "$keep/cases.tsv"
fi
vcase() {
  local title="$1" expected="$2" text="$3" ps_text="$4" token path_prefix=''
  shift 4
  local arguments=()
  for token in "$@"; do
    case "$token" in
      KEY) arguments+=(--public-key "$work/public.txt") ;;
      RELKEY) arguments+=(--public-key public.txt) ;;
      OTHERKEY) arguments+=(--public-key "$work/other-public.txt") ;;
      NOKEYFILE) arguments+=(--public-key "$work/none") ;;
      BADKEY) arguments+=(--public-key "$work/not-a-key.txt") ;;
      FP) arguments+=(--public-key-sha256 "$fp") ;;
      UPPERFP) arguments+=(--public-key-sha256 "${fp^^}") ;;
      OTHERFP) arguments+=(--public-key-sha256 "$other_fp") ;;
      ZEROFP) arguments+=(--public-key-sha256 "$(printf '%064d' 0)") ;;
      SHORTFP) arguments+=(--public-key-sha256 abc) ;;
      TRIAL) arguments+=(--allow-unsigned-trial) ;;
      UNKNOWN) arguments+=(--force) ;;
      OLDSSL) path_prefix="$work/bin-old-openssl:" ;;
      LIBRESSL) path_prefix="$work/bin-libressl:" ;;
      *)
        echo "NG 試験の誤り: 知らない記号 $token（$title）"
        mismatched=$((mismatched + 1))
        return
        ;;
    esac
  done
  PATH="$path_prefix$PATH" run "$title" "$expected" "$text" bash "$verify" "${arguments[@]}"
  if [ -n "$keep" ]; then
    number=$((number + 1))
    mkdir -p "$keep/cases/$number case dir"
    cp -r "$package" "$keep/cases/$number case dir/package"
    printf '%s\t%s\t%s\t%s\t%s\n' "$number case dir" "$title" "$expected" "$ps_text" "$*" >> "$keep/cases.tsv"
  fi
}
# 作業の directory（公開鍵がある所）から動かす。RELKEY はここからの相対の path
cd "$work"

signed() {
  new false
  sign > /dev/null
}
signed
vcase '正しい一式' 0 '提供元が作った物のままです' 'Done. This package is unchanged' KEY FP
vcase '正しい一式の版を示す' 0 '版: v2026.12.1（0123456789ab）' 'Version: v2026.12.1 (0123456789ab)' KEY FP
vcase '相対の path の公開鍵と、大文字の指紋で' 0 '提供元が作った物のままです' 'Done. This package is unchanged' RELKEY UPPERFP
vcase '指紋が違う' 2 '公開鍵の指紋が違います' 'fingerprint of the public key differs' KEY ZEROFP
vcase '指紋が別の鍵の物' 2 '公開鍵の指紋が違います' 'fingerprint of the public key differs' KEY OTHERFP
vcase '別の公開鍵（指紋も別の鍵の物）' 1 '署名が正しくありません' 'The signature is not valid' OTHERKEY OTHERFP
vcase '公開鍵が無い' 2 '公開鍵の file がありません' 'The public key file is missing' NOKEYFILE FP
vcase '公開鍵として読めない' 2 '公開鍵' 'The public key file cannot be read' BADKEY FP
vcase '指紋を書かない' 2 '両方書いてください' 'Give both -PublicKey and -PublicKeySha256' KEY
vcase '指定が無い' 2 '両方書いてください' 'Give both -PublicKey and -PublicKeySha256'
vcase '指紋の形が違う' 2 '64 桁' '64 hexadecimal digits' KEY SHORTFP
vcase '知らない指定' 2 '知らない指定' 'Unknown argument' KEY FP UNKNOWN
vcase '署名のある一式を、試しとして確かめない' 2 'この一式には署名があります' 'This package is signed' TRIAL
vcase '古い OpenSSL' 2 'OpenSSL の version 3.0 以上が要ります' 'openssl 3.0 or later is needed' KEY FP OLDSSL
vcase 'OpenSSL でない物' 2 'OpenSSL の version 3.0 以上が要ります' 'openssl 3.0 or later is needed' KEY FP LIBRESSL

# 壊した一式。署名の後に変えた物は全て止まる
signed; printf x >> "$package/images/app.oci.tar"
vcase 'file が変わった' 1 'file が一覧と違います: images/app.oci.tar' 'A file differs from the list: images/app.oci.tar' KEY FP
signed; rm "$package/sbom/application.cdx.json"
vcase 'file が無い' 1 '一覧にある file がありません: sbom/application.cdx.json' 'A file of the list is missing: sbom/application.cdx.json' KEY FP
signed; printf x > "$package/images/extra.sh"
vcase '一覧に無い file' 1 '一覧に無い file があります: images/extra.sh' 'A file is not in the list: images/extra.sh' KEY FP
signed; printf x > "$package/.hidden"
vcase '一覧に無い、名前が . で始まる file' 1 '一覧に無い file があります: .hidden' 'A file is not in the list: .hidden' KEY FP
signed; mkdir "$package/.git"; printf x > "$package/.git/config"
vcase '一覧に無い directory の中の file' 1 '一覧に無い file があります: .git/config' 'A file is not in the list: .git/config' KEY FP
signed; printf x >> "$package/images/app.oci.tar"; sums "$package"
vcase 'file と一覧の両方を変えた' 1 '署名が正しくありません' 'The signature is not valid' KEY FP
signed; printf x >> "$package/SHA256SUMS.sig"
vcase '署名が変わった' 1 '署名が正しくありません' 'The signature is not valid' KEY FP
signed; : > "$package/SHA256SUMS.sig"
vcase '署名が空' 1 '署名が正しくありません' 'The signature is not valid' KEY FP
signed; rm "$package/SHA256SUMS.sig"
vcase '署名が無い' 1 '署名（SHA256SUMS.sig）がありません' 'The signature (SHA256SUMS.sig) is missing' KEY FP
vcase '署名を消した正式の一式を、試しとして通さない' 1 '正式の納品物なのに、署名（SHA256SUMS.sig）がありません' 'This is a formal delivery, but the signature' TRIAL
signed; rm "$package/SHA256SUMS"
vcase '一覧が無い' 1 'SHA256SUMS がありません' 'SHA256SUMS is missing' KEY FP
# 一覧の形（別の鍵を持つ人が作った一覧でも、directory の外を指させない）
resigned() {
  cp "$work/sums" "$package/SHA256SUMS"
  rm -f "$package/SHA256SUMS.sig"
  sign > /dev/null
}
for line in '../outside' '/etc/passwd' 'images/../x' '-option' 'a b' './x' 'images//x'; do
  new false
  { cat "$package/SHA256SUMS"; printf '%064d  %s\n' 1 "$line"; } > "$work/sums"
  resigned
  vcase "一覧の名前「$line」" 1 'SHA256SUMS の行の形が違います' 'A line of SHA256SUMS has a wrong form' KEY FP
done
new false
{ cat "$package/SHA256SUMS"; head -n 1 "$package/SHA256SUMS"; } > "$work/sums"
resigned
vcase '一覧に同じ名前が 2 回' 1 '同じ名前が 2 回あります' 'SHA256SUMS lists a name twice' KEY FP
new true
: > "$package/SHA256SUMS"
vcase '一覧が空' 1 'SHA256SUMS が空です' 'SHA256SUMS is empty' TRIAL
# 署名はあるが、中身が試し
new true
sed -i 's/"trial": true/"trial": false/' "$package/release-manifest.json"
sign > /dev/null
sed -i 's/"trial": false/"trial": true/' "$package/release-manifest.json"
rm "$package/SHA256SUMS.sig"
sums "$package"
openssl pkeyutl -sign -rawin -inkey "$work/key" -in "$package/SHA256SUMS" -out "$package/SHA256SUMS.sig"
vcase '署名のある試し' 1 '中身は試しの一式です' 'The package is signed, but its content is a trial' KEY FP

# 試し（署名なし）
new true
vcase '試し' 0 '確かめ終わりました（試し。署名は確かめていません）' 'Done (trial; the signature was not checked)' TRIAL
vcase '試しの注意が出る' 0 '本番に使わないでください' 'Do not use it in production' TRIAL
vcase '試しを、指定なしでは通さない' 1 '署名（SHA256SUMS.sig）がありません' 'The signature (SHA256SUMS.sig) is missing' KEY FP
printf x >> "$package/images/app.oci.tar"
vcase '試しの file が変わった' 1 'file が一覧と違います' 'A file differs from the list' TRIAL

# symbolic link は表に入れない（写しで link が保たれない環境がある）。DeliveryToolScriptTest が PowerShell 版でも作って確かめる
if ln -s "$work/key" "$work/link" 2> /dev/null && [ -L "$work/link" ]; then
  signed; ln -s "$work/key" "$package/images/link"
  run 'symbolic link' 1 'symbolic link があります: images/link' check
elif [ "$(uname -s)" = Linux ]; then
  echo 'NG Linux で symbolic link を作れない'
  mismatched=$((mismatched + 1))
else
  echo "SKIP symbolic link: この環境（$(uname -s)）の ln -s は link を作らない（Git for Windows は写しを作る）"
fi

if [ -n "$keep" ]; then
  signed
  cp -r "$package" "$keep/package"
  cp "$work/public.txt" "$keep/public.txt"
  cp "$work/other-public.txt" "$keep/other-public.txt"
  cp "$work/not-a-key.txt" "$keep/not-a-key.txt"
  printf '%s\n%s\n' "$fp" "$other_fp" > "$keep/fingerprints.txt"
  # PowerShell 版の -OpenSsl に渡す偽の openssl（Linux は sh、Windows は cmd）
  for kind in old-openssl:'OpenSSL 1.1.1w  11 Sep 2023' libressl:'LibreSSL 3.3.6'; do
    cp "$work/bin-${kind%%:*}/openssl" "$keep/${kind%%:*}"
    printf '@echo %s\r\n' "${kind#*:}" > "$keep/${kind%%:*}.cmd"
  done
  echo "PowerShell 版の表: $number 行（$keep/cases.tsv）"
fi
echo "verify-delivery self-test: $cases cases, $mismatched mismatched"
[ "$mismatched" -eq 0 ]
