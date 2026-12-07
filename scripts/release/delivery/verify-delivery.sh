#!/usr/bin/env bash
# 受け取った納品物の一式が、製品の提供元が作った物のままであることを確かめる（展開した directory の中で実行する）。
#
#   bash verify-delivery.sh --public-key <公開鍵の file> --public-key-sha256 <公開鍵の指紋（64 桁）>
#
# 要る物: bash・openssl（3.0 以上）・sha256sum（CloudShell と Git Bash に入っている）。
# 公開鍵の file と指紋は、この一式とは別の経路で受け取った物を使う（一式と一緒に届いた鍵では、確かめたことにならない）。
# 試し（署名なし）の一式は、--allow-unsigned-trial を付けた時だけ、checksum を確かめる。本番には使わない。
#
# 終了 code: 0=一致した、1=一致しない（使わない）、2=指定か道具の誤り（確かめていない）。
set -uo pipefail
export LC_ALL=C

say() {
  printf '%s\n' "$*"
}
stop() {
  local code="$1"
  shift
  printf '\n中止: %s\n' "$*" >&2
  if [ "$code" -eq 1 ]; then
    printf 'この一式は使わないでください。受け取り直しても同じなら、製品の提供元へ連絡してください。\n' >&2
  fi
  exit "$code"
}

# 引数を読む前に確かめる（引数の読み方 ${2,,} が bash 4 から）
if [ "${BASH_VERSINFO[0]:-0}" -lt 4 ]; then stop 2 'bash の version 4 以上が要ります。'; fi
public_key=''
fingerprint=''
trial=no
while [ $# -gt 0 ]; do
  case "$1" in
    --public-key | --public-key-sha256)
      [ $# -ge 2 ] || stop 2 "$1 には値が要ります。"
      if [ "$1" = --public-key ]; then public_key="$2"; else fingerprint="${2,,}"; fi
      shift 2
      ;;
    --allow-unsigned-trial)
      trial=yes
      shift
      ;;
    *)
      stop 2 "知らない指定です: $1"
      ;;
  esac
done

command -v sha256sum > /dev/null 2>&1 || stop 2 'sha256sum が見つかりません。CloudShell か Git Bash で実行してください。'
if [ "$trial" = no ]; then
  command -v openssl > /dev/null 2>&1 || stop 2 'openssl が見つかりません。CloudShell か Git Bash で実行してください。'
  [[ "$(openssl version 2> /dev/null)" =~ ^OpenSSL\ ([0-9]+)\. ]] && [ "${BASH_REMATCH[1]}" -ge 3 ] \
    || stop 2 'OpenSSL の version 3.0 以上が要ります（openssl version で確かめられます）。'
  [ -n "$public_key" ] && [ -n "$fingerprint" ] || stop 2 '--public-key と --public-key-sha256 を両方書いてください（別の経路で受け取った公開鍵の file と指紋）。'
  [[ "$fingerprint" =~ ^[0-9a-f]{64}$ ]] || stop 2 '--public-key-sha256 は 64 桁の値です。'
  [ -f "$public_key" ] || stop 2 "公開鍵の file がありません: $public_key"
  # directory を移る前に、絶対 path にする
  public_key="$(cd "$(dirname "$public_key")" && pwd)/$(basename "$public_key")"
fi

cd "$(dirname "${BASH_SOURCE[0]}")" || stop 2 '一式の directory に入れません。'
[ -f SHA256SUMS ] && [ ! -L SHA256SUMS ] || stop 1 'SHA256SUMS がありません。'

# 1. 署名。一覧（SHA256SUMS）が、公開鍵と対になる鍵を持つ提供元の作った物であること
if [ -e SHA256SUMS.sig ]; then
  if [ "$trial" = yes ]; then stop 2 'この一式には署名があります。--allow-unsigned-trial を付けずに、公開鍵で確かめてください。'; fi
  actual="$(openssl pkey -pubin -in "$public_key" -outform DER 2> /dev/null | sha256sum | cut -d' ' -f1)" || stop 2 '公開鍵の file を読めません。'
  [ "$actual" = "$fingerprint" ] || stop 2 "公開鍵の指紋が違います（この file は $actual）。別の経路で受け取った公開鍵と指紋を確かめてください。"
  if ! openssl pkeyutl -verify -pubin -inkey "$public_key" -rawin -in SHA256SUMS -sigfile SHA256SUMS.sig > /dev/null 2>&1; then
    stop 1 '署名が正しくありません。'
  fi
  say 'OK 署名: 一覧（SHA256SUMS）は、公開鍵と対になる鍵で署名された物です。'
elif [ "$trial" = yes ]; then
  say '注意: 試し（署名なし）の一式です。本番に使わないでください。'
else
  stop 1 '署名（SHA256SUMS.sig）がありません。'
fi

# 2. 一覧の形。名前が、この directory の下の通常の file だけを指すこと
declare -A listed=()
while IFS= read -r line || [ -n "$line" ]; do
  [[ "$line" =~ ^([0-9a-f]{64})\ \ ([A-Za-z0-9][A-Za-z0-9._-]*(/[A-Za-z0-9][A-Za-z0-9._-]*)*)$ ]] || stop 1 'SHA256SUMS の行の形が違います。'
  name="${BASH_REMATCH[2]}"
  [ -z "${listed[$name]:-}" ] || stop 1 "SHA256SUMS に同じ名前が 2 回あります: $name"
  listed[$name]="${BASH_REMATCH[1]}"
done < SHA256SUMS
[ "${#listed[@]}" -gt 0 ] || stop 1 'SHA256SUMS が空です。'

# 3. 一覧に無い file・symbolic link が無いこと
shopt -s globstar dotglob nullglob
for path in **/*; do
  if [ -L "$path" ]; then stop 1 "symbolic link があります: $path"; fi
  if [ -d "$path" ]; then continue; fi
  if [ ! -f "$path" ]; then stop 1 "通常の file でない物があります: $path"; fi
  case "$path" in SHA256SUMS | SHA256SUMS.sig) continue ;; esac
  [ -n "${listed[$path]:-}" ] || stop 1 "一覧に無い file があります: $path"
done

# 4. 全ての file の checksum
count=0
for name in "${!listed[@]}"; do
  [ -f "$name" ] || stop 1 "一覧にある file がありません: $name"
  sum="$(sha256sum < "$name" | cut -d' ' -f1)"
  [ "$sum" = "${listed[$name]}" ] || stop 1 "file が一覧と違います: $name"
  count=$((count + 1))
done
say "OK checksum: $count 個の file が一覧と一致しました。"

# 5. 表紙と一覧の版（人が、届いた連絡の版と見比べるため）
manifest="$(cat release-manifest.json 2> /dev/null)"
[[ "$manifest" =~ \"version\":\ \"([^\"]+)\" ]] && version="${BASH_REMATCH[1]}" || stop 1 'release-manifest.json を読めません。'
[[ "$manifest" =~ \"commit\":\ \"([0-9a-f]{12})\" ]] && commit="${BASH_REMATCH[1]}" || stop 1 'release-manifest.json を読めません。'
[[ "$manifest" =~ \"trial\":\ (true|false) ]] && marked="${BASH_REMATCH[1]}" || stop 1 'release-manifest.json を読めません。'
if [ "$marked" = true ] && [ "$trial" = no ]; then stop 1 '署名がありますが、中身は試しの一式です。'; fi
if [ "$marked" = false ] && [ "$trial" = yes ]; then stop 1 '正式の納品物なのに、署名（SHA256SUMS.sig）がありません。'; fi
say "版: $version（$commit）"
if [ "$trial" = yes ]; then
  say '確かめ終わりました（試し。署名は確かめていません）。'
else
  say '確かめ終わりました。この一式は、製品の提供元が作った物のままです。'
fi
