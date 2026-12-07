#!/usr/bin/env bash
# 納品する image そのもの（build-oci-images.sh が出力した OCI layout）を docker に読み込み、既存の image の検査のうち、外へ届かなくて
# よい部分を通す（ENT-AWS-P8c）。release の workflow の build の job だけで動かす（Docker が要る。無ければ失敗する）。
#
#   bash scripts/release/verify-oci-images.sh <target の release の JAR> <OCI layout の親の directory>
#
# - layout を納品物と同じ形の tar（oci_layout.write_tar）に固めて docker load し、読み込んだ image の ID が、その layout の manifest か
#   設定の digest と同じであることを確かめてから、検査用の名前を付ける（同じ名前の別の image を検査しない）。
# - app: verify-release-image.sh の全て（user・/tmp・読取り専用の root filesystem・起動の検査。network 無し）。
# - migrator: verify-migrator-image.sh の 1（image の設定）と 2（DB の無い条件）。実 MySQL の 3〜5 は、同じ Dockerfile の build で
#   ci.yml の release-artifact-guard が行う。
# - clamav: verify-clamav-image.sh の USER・VOLUME と、network の無い 6（書けない volume）・7（同梱の署名だけでの起動）。配布元に届く
#   ことが要る 2〜5 は、workflow「ClamAV image」が同じ Dockerfile の build で行う。
# docker の呼出しには全て上限時間を付ける。
set -euo pipefail

usage='使い方: verify-oci-images.sh <target の release の JAR> <OCI layout の親の directory>'
jar_file="${1:?$usage}"
layouts="${2:?$usage}"
[ $# -eq 2 ] || { echo "$usage" >&2; exit 2; }
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
fail() {
  echo "FAIL $*" >&2
  exit 1
}
for name in app migrator clamav; do
  [ -f "$layouts/$name/index.json" ] || fail "OCI layout が無い: $layouts/$name"
done
timeout 60 docker info > /dev/null 2>&1 || fail 'Docker が無い。納品する image の確認を省いて成功にしない'

work="$(mktemp -d)"
cleanup() {
  local name
  for name in app migrator clamav; do
    timeout 120 docker image rm "ses-release-oci-$name:verify-$$" > /dev/null 2>&1 || true
  done
  rm -rf "$work"
}
trap cleanup EXIT

# load <名前>: layout を tar に固めて読み込み、digest を確かめて名前を付ける（付けた名前は変数 tag に入れる）
load() {
  local name="$1" digests id loaded
  # 1 行目: manifest の digest、2 行目: 設定の digest（Windows の Python でも行末に CR を付けない。自己試験は Windows でも動かす）
  digests="$(PYTHONDONTWRITEBYTECODE=1 python3 - "$here" "$layouts/$name" "$work/$name.oci.tar" << 'PYTHON'
import sys
sys.path.insert(0, sys.argv[1])
import oci_layout
layout = oci_layout.OciLayout(sys.argv[2])
layout.verify_layers()
oci_layout.write_tar(sys.argv[2], sys.argv[3])
sys.stdout.buffer.write(("%s\n%s\n" % (layout.digest, layout.manifest["config"]["digest"])).encode("ascii"))
PYTHON
)" || fail "$name の OCI layout を読めない"
  timeout 600 docker load -i "$work/$name.oci.tar" > "$work/$name.load.txt" 2>&1 || { cat "$work/$name.load.txt" >&2; fail "$name の image を docker に読み込めない"; }
  rm -f "$work/$name.oci.tar"
  # 名前の無い image は「Loaded image ID: sha256:…」、名前の付いた image は「Loaded image: 名前」になる
  loaded="$(sed -n 's/^Loaded image ID: \(sha256:[0-9a-f]\{64\}\)$/\1/p; s/^Loaded image: \(.*\)$/\1/p' "$work/$name.load.txt")"
  [ "$(printf '%s\n' "$loaded" | grep -c .)" -eq 1 ] || { cat "$work/$name.load.txt" >&2; fail "$name: 読み込んだ image が 1 つでない"; }
  id="$(timeout 120 docker image inspect --format '{{.Id}}' "$loaded")" || fail "$name: 読み込んだ image を調べられない: $loaded"
  printf '%s\n' "$digests" | grep -qxF "$id" || fail "$name: 読み込んだ image の ID（$id）が、OCI layout の manifest・設定の digest と違う"
  tag="ses-release-oci-$name:verify-$$"
  timeout 120 docker tag "$id" "$tag" || fail "$name: 検査用の名前を付けられない"
  [ "$(timeout 120 docker image inspect --format '{{.Id}}' "$tag")" = "$id" ] || fail "$name: 検査用の名前が、読み込んだ image を指していない"
  [ "$(timeout 120 docker image inspect --format '{{.Os}}/{{.Architecture}}' "$tag")" = linux/amd64 ] || fail "$name: platform が linux/amd64 でない"
  echo "OK   $name: 納品する image を読み込んだ（$id）"
}

load app
SES_VERIFY_PREBUILT_IMAGE="$tag" bash "$here/verify-release-image.sh" "$jar_file"
load migrator
SES_VERIFY_PREBUILT_IMAGE="$tag" bash "$here/verify-migrator-image.sh" "$jar_file"
load clamav
SES_VERIFY_PREBUILT_IMAGE="$tag" bash "$here/verify-clamav-image.sh"
echo "OCI images verify PASS（app・migrator・clamav。納品する image そのもの）"
