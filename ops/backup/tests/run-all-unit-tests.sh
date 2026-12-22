#!/usr/bin/env bash
# HFP-03 unit test ランナー
# Docker イメージ内でもホスト直実行でも動く。
set -uo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
BACKUP_ROOT=$(cd "$HERE/.." && pwd)
export PATH="$HERE/fixtures/bin:/usr/local/bin:$PATH"

# Git on Windows / 一部 bind mount では +x が落ちる。テストは "$SCRIPT" を直接実行するため必須。
find "$BACKUP_ROOT" -type f \( -name '*.sh' -o -path '*/fixtures/bin/*' \) -exec chmod +x {} + 2>/dev/null || true

failed=0
shopt -s nullglob
tests=("$HERE"/*-test.sh)
if ((${#tests[@]} == 0)); then
  echo "ERROR: *-test.sh が見つかりません: $HERE" >&2
  exit 1
fi

# 各 *-test.sh は mktemp -d で独立しているため並列実行できる。BACKUP_TEST_JOBS=1 で逐次実行に戻せる。
default_jobs=$(nproc 2>/dev/null || getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)
max_jobs=${BACKUP_TEST_JOBS:-$default_jobs}
if ! [[ "$max_jobs" =~ ^[1-9][0-9]*$ ]]; then
  max_jobs=1
fi

if (( max_jobs <= 1 || ${#tests[@]} <= 1 )); then
  for t in "${tests[@]}"; do
    echo "== $(basename "$t") =="
    if ! bash "$t"; then
      echo "FAILED: $(basename "$t")" >&2
      failed=1
    fi
  done
  exit "$failed"
fi

log_dir=$(mktemp -d)
trap 'rm -rf "$log_dir"' EXIT

# 実行時間の長いテストを先に起動し、並列実行時の tail latency を抑える。
priority=(
  "retention-test.sh"
  "binlog-checkpoint-test.sh"
  "full-backup-test.sh"
  "quiesce-db-test.sh"
  "drill-test.sh"
  "restore-flow-test.sh"
  "restore-validation-test.sh"
)
order=()
for name in "${priority[@]}"; do
  for idx in "${!tests[@]}"; do
    if [[ "$(basename "${tests[$idx]}")" == "$name" ]]; then
      order+=("$idx")
    fi
  done
done
for idx in "${!tests[@]}"; do
  name=$(basename "${tests[$idx]}")
  is_priority=0
  for p in "${priority[@]}"; do
    if [[ "$name" == "$p" ]]; then
      is_priority=1
      break
    fi
  done
  if (( is_priority == 0 )); then
    order+=("$idx")
  fi
done

running=0
pids=()
for idx in "${order[@]}"; do
  t="${tests[$idx]}"
  while (( running >= max_jobs )); do
    wait -n || true
    running=$((running - 1))
  done
  (
    bash "$t" > "$log_dir/$idx.out" 2> "$log_dir/$idx.err"
    printf '%s\n' "$?" > "$log_dir/$idx.rc"
  ) &
  pids+=("$!")
  running=$((running + 1))
done
for pid in "${pids[@]}"; do
  wait "$pid" || true
done

# ログの混線を避け、Evaluate-BashUnitOutput が期待するヘッダ・集計順で再生する。
for idx in "${!tests[@]}"; do
  t="${tests[$idx]}"
  echo "== $(basename "$t") =="
  [[ -f "$log_dir/$idx.out" ]] && cat "$log_dir/$idx.out"
  [[ -s "$log_dir/$idx.err" ]] && cat "$log_dir/$idx.err" >&2
  rc=1
  [[ -f "$log_dir/$idx.rc" ]] && rc=$(cat "$log_dir/$idx.rc")
  if (( rc != 0 )); then
    echo "FAILED: $(basename "$t")" >&2
    failed=1
  fi
done
exit "$failed"
