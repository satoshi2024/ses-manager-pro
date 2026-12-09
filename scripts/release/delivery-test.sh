#!/usr/bin/env bash
# 納品物を作る道具（generate_sbom.py・assemble_delivery.py・inspect_delivery.py・oci_layout.py）の自己試験（ENT-AWS-P8）。
#   bash scripts/release/delivery-test.sh
# 中身は delivery_selftest.py。Python 3.11 以上の標準 library だけを使い（ClamAV の crate の表の道具 clamav_crates.py が tomllib を使う）、
# docker・network・署名の鍵は使わない。
# Python が無い環境では、試験をせずに成功にしない（理由を出して失敗する）。
set -euo pipefail
export LC_ALL=C

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
python=''
# Windows の python3 は、入っていなくても Microsoft Store へ案内する偽物のことがあるので、動くことまで確かめる
for candidate in python3 python; do
  if command -v "$candidate" > /dev/null 2>&1 \
    && "$candidate" -c 'import sys; sys.exit(0 if sys.version_info >= (3, 11) else 1)' > /dev/null 2>&1 < /dev/null; then
    python="$candidate"
    break
  fi
done
if [ -z "$python" ]; then
  echo 'FAIL Python 3.11 以上が無い。納品物の道具の試験をせずに成功にしない' >&2
  exit 1
fi
# __pycache__ を repo に残さない
PYTHONDONTWRITEBYTECODE=1 PYTHONIOENCODING=utf-8 "$python" "$here/delivery_selftest.py"
