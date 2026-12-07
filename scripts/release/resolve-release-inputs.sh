#!/usr/bin/env bash
# release の job の入力（版・commit・種類）を決める（ENT-AWS-P8）。結果を GITHUB_OUTPUT の形（名前=値）で標準出力に出す。
#
#   EVENT_NAME=<push か workflow_dispatch> REF_TYPE=<tag か branch> REF_NAME=<名前> REF_SHA=<40 桁> INPUT_SHA=<40 桁> INPUT_VERSION=<版> \
#     bash scripts/release/resolve-release-inputs.sh
#
# - tag（v*）の push: 版は tag の名前、commit は tag の指す commit。正式の納品物（trial=false。署名が要る）。
# - 手動（workflow_dispatch）: 版と commit は入力。署名なしの試し（trial=true）。
# 入力は環境変数だけで受け取る（workflow の式を script に埋め込まない）。形が違えば何も出さずに失敗する。
set -euo pipefail
export LC_ALL=C

fail() {
  echo "FAIL $*" >&2
  exit 1
}
case "${EVENT_NAME:-}" in
  push)
    [ "${REF_TYPE:-}" = tag ] || fail 'tag の push でない'
    version="${REF_NAME:-}"
    sha="${REF_SHA:-}"
    trial=false
    ;;
  workflow_dispatch)
    version="${INPUT_VERSION:-}"
    sha="${INPUT_SHA:-}"
    trial=true
    ;;
  *)
    fail "知らない起動の仕方: ${EVENT_NAME:-}"
    ;;
esac
[[ "$version" =~ ^v20[0-9]{2}\.([1-9]|1[0-2])\.[1-9][0-9]{0,3}$ ]] || fail '版が v<年>.<月>.<連番> の形でない（例 v2026.12.1。月と連番の頭に 0 を付けない）'
[[ "$sha" =~ ^[0-9a-f]{40}$ ]] || fail 'commit が 40 桁の hash（小文字）でない'
printf 'version=%s\nsha=%s\ncommit=%s\ntrial=%s\n' "$version" "$sha" "${sha:0:12}" "$trial"
