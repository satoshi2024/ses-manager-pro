#!/bin/sh
# 公式 image の clamdcheck.sh と同じ検査。localhost の名前解決に頼らず、clamd が受ける 127.0.0.1 へ送る（clamd.conf の TCPAddr）。
set -eu

if [ "$(echo PING | nc 127.0.0.1 3310)" != "PONG" ]; then
  echo "ERROR: Unable to contact clamd"
  exit 1
fi
echo "clamd is up"
