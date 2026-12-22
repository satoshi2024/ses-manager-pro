#!/usr/bin/env bash
# ============================================================
# retention 用 dependency graph（HFP-03-010 / RQ-009）
#
# index/ の full/checkpoint メタデータと binlog-index.json から、
# checkpoint の復元チェーン（base full + binlog + uploads snapshot）を
# 構築し、retention policy に基づく削除候補を計算する。
# 本 lib は read-only で、restic 等には触れない。
# ============================================================

# jq 1.6 互換の純整数UTCエポック変換・チェーン計算ヘルパー（fromdateiso8601・ホストTZ非依存）。
# Howard Hinnant の civil-to-days 式により YYYY-MM-DDTHH:MM:SSZ を Unix epoch 秒へ変換する。
_DEP_JQ_HELPERS='
  def iso_to_epoch:
    if (type == "string") and test("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$") then
      (.[0:4] | tonumber) as $y0 |
      (.[5:7] | tonumber) as $m0 |
      (.[8:10] | tonumber) as $d |
      (.[11:13] | tonumber) as $H |
      (.[14:16] | tonumber) as $M |
      (.[17:19] | tonumber) as $S |
      (if $m0 <= 2 then $y0 - 1 else $y0 end) as $y |
      (if $m0 <= 2 then $m0 + 9 else $m0 - 3 end) as $m |
      (($y / 400) | floor) as $era |
      ($y - $era * 400) as $yoe |
      ((((153 * $m + 2) / 5) | floor) + $d - 1) as $doy |
      ($yoe * 365 + (($yoe / 4) | floor) - (($yoe / 100) | floor) + $doy) as $doe |
      ($era * 146097 + $doe - 719468) as $days |
      ($days * 86400 + $H * 3600 + $M * 60 + $S)
    else
      null
    end;
  def age_days($now_e; $ts_e):
    (($now_e - $ts_e) / 86400) | if . >= 0 then floor else ceil end;
  def chain_for_cp($graph; $cp):
    ($cp.consistency_time_utc // "") as $t |
    ([$graph.fulls[] | select(.status == "VALID" and .consistency_time_utc <= $t)]
      | if length > 0 then max_by(.consistency_time_utc) else {} end) as $base |
    ($base.binlog_start.file // "") as $s |
    ($cp.binlog_end.file // "") as $e |
    (if ($s != "" and $e != "") then
       [$graph.binlogs[] | select(.file >= $s and .file <= $e) | .snapshot_id]
     else [] end) as $bins |
    {checkpoint: $cp, base_full: $base, binlog_snapshot_ids: $bins};
  def chain_is_complete($chain):
    (($chain.base_full.restic_snapshot_id // "") != "") and (($chain.binlog_snapshot_ids | length) >= 1);
'

# index/full-*.json / index/checkpoint-*.json を読み、graph JSON を出力
dep::build_graph() { # index_dir binlog_index_path -> JSON
  local index_dir=$1 binlog_index=${2:-}
  local fulls="[]" checkpoints="[]"
  local f
  # 0 バイトの metadata は書き込み途中で切れた可能性がある。jq -s は空入力を成功扱いにして
  # 黙って一覧から落とすため、不正として停止する（削除候補の誤計算を防ぐ）。
  for f in "$index_dir"/full-*.json "$index_dir"/checkpoint-*.json; do
    if [[ -e "$f" && ! -s "$f" ]]; then
      echo "[dependency-graph] ERROR: 0 バイトの metadata があります（書き込み途中の可能性）: $f" >&2
      return 1
    fi
  done
  local full_files=() cp_files=()
  for f in "$index_dir"/full-*.json; do
    [[ -e "$f" ]] && full_files+=("$f")
  done
  if ((${#full_files[@]})); then
    if ! fulls=$(jq -sc '[.[] | {kind, status, consistency_time_utc, restic_snapshot_id,
      binlog_start, uploads_snapshot_id, manifest_sha256, archive: (.archive // "none"),
      full_only: (.full_only // false)}]' "${full_files[@]}" 2>/dev/null); then
      local lines="" j
      for f in "${full_files[@]}"; do
        j=$(jq -c '{kind, status, consistency_time_utc, restic_snapshot_id,
          binlog_start, uploads_snapshot_id, manifest_sha256, archive: (.archive // "none"),
          full_only: (.full_only // false)}' "$f" 2>/dev/null) || continue
        lines+="${j}"$'\n'
      done
      if [[ -n "$lines" ]]; then
        fulls=$(jq -sc '.' <<< "$lines")
      else
        fulls="[]"
      fi
    fi
  fi

  for f in "$index_dir"/checkpoint-*.json; do
    [[ -e "$f" ]] && cp_files+=("$f")
  done
  if ((${#cp_files[@]})); then
    if ! checkpoints=$(jq -sc '[.[] | {kind, status, consistency_time_utc, restic_snapshot_id,
      binlog_end, uploads_snapshot_id, manifest_sha256}]' "${cp_files[@]}" 2>/dev/null); then
      local lines="" j
      for f in "${cp_files[@]}"; do
        j=$(jq -c '{kind, status, consistency_time_utc, restic_snapshot_id,
          binlog_end, uploads_snapshot_id, manifest_sha256}' "$f" 2>/dev/null) || continue
        lines+="${j}"$'\n'
      done
      if [[ -n "$lines" ]]; then
        checkpoints=$(jq -sc '.' <<< "$lines")
      else
        checkpoints="[]"
      fi
    fi
  fi

  local binlogs="[]"
  if [[ -n "$binlog_index" && -f "$binlog_index" && ! -s "$binlog_index" ]]; then
    echo "[dependency-graph] ERROR: 0 バイトの binlog index があります（書き込み途中の可能性）: $binlog_index" >&2
    return 1
  fi
  if [[ -n "$binlog_index" && -f "$binlog_index" ]]; then
    binlogs=$(jq -c '[.[] | {file, snapshot_id}]' "$binlog_index" 2>/dev/null || echo "[]")
  fi
  printf '%s\n%s\n%s\n' "$fulls" "$checkpoints" "$binlogs" \
    | jq -sc '{fulls: .[0], checkpoints: .[1], binlogs: .[2]}'
}

# 対象 checkpoint のチェーン（base full + binlog 一覧）を計算
dep::chain_for_checkpoint() { # graph_json checkpoint_json -> JSON
  local graph=$1 cp=$2
  printf '%s\n%s\n' "$graph" "$cp" \
    | jq -sc "$_DEP_JQ_HELPERS"' chain_for_cp(.[0]; .[1])'
}

# チェーンが完全か（base full / binlog が揃っているか）
dep::chain_complete() { # chain_json -> true/false
  local chain=$1
  jq -r "$_DEP_JQ_HELPERS"' if chain_is_complete(.) then "true" else "false" end' <<< "$chain"
}

# UTC 時刻の差を日数で返す（date -u。jq fromdateiso8601 / ホスト TZ 非依存）
dep::age_days() { # now_utc ts_utc
  local now_e ts_e
  now_e=$(date -u -d "$1" +%s 2>/dev/null) || return 1
  ts_e=$(date -u -d "$2" +%s 2>/dev/null) || return 1
  echo $(( (now_e - ts_e) / 86400 ))
}

# VALID checkpoint 配列に age_days を付与（UTC 固定の標準形は 1 回の jq で計算し、非標準形式のみ date -u へフォールバック）
dep::attach_age_days() { # graph_json now_utc -> JSON array
  local graph=$1 now=$2
  local fast
  fast=$(printf '%s\n' "$graph" | jq -c --arg now "$now" "$_DEP_JQ_HELPERS"'
    . as $graph |
    ($now | iso_to_epoch) as $now_e |
    [$graph.checkpoints[] | select(.status == "VALID")] as $valid |
    if ($now_e != null) and ($valid | all((.consistency_time_utc | iso_to_epoch) != null)) then
      {ok: true, rows: [$valid[] | . + {age_days: age_days($now_e; (.consistency_time_utc | iso_to_epoch))}]}
    else
      {ok: false, rows: []}
    end')
  if [[ "$(jq -r '.ok' <<< "$fast")" == "true" ]]; then
    jq -c '.rows' <<< "$fast"
    return 0
  fi

  local row ts age
  local aged_lines=""
  while IFS= read -r row; do
    [[ -n "$row" ]] || continue
    ts=$(jq -r '.consistency_time_utc // empty' <<< "$row")
    age=$(dep::age_days "$now" "$ts") || continue
    aged_lines+=$(jq -c --argjson a "$age" '. + {age_days: $a}' <<< "$row")$'\n'
  done <<< "$(jq -c '.checkpoints[] | select(.status == "VALID")' <<< "$graph")"
  if [[ -n "$aged_lines" ]]; then
    printf '%s' "$aged_lines" | jq -sc '.'
  else
    printf '[]\n'
  fi
}

# 各 VALID checkpoint の PITR_AVAILABLE（チェーン完全性）マップを 1 回の jq で返す
dep::pitr_availability() { # graph_json now_utc -> JSON object
  local graph=$1 now=$2
  local cp_rows
  cp_rows=$(dep::attach_age_days "$graph" "$now")
  printf '%s\n%s\n' "$graph" "$cp_rows" \
    | jq -sc "$_DEP_JQ_HELPERS"'
      .[0] as $graph | .[1] as $rows |
      reduce $rows[] as $r ({}; . + {($r.restic_snapshot_id): chain_is_complete(chain_for_cp($graph; $r))})'
}

# retention policy に基づき保持/削除候補を計算（dry-run と同一ロジック）
dep::compute_retention() { # graph_json pitr_days daily_days weekly_count monthly_count now_utc -> JSON
  local graph=$1 pitr=$2 daily=$3 weekly=$4 monthly=$5 now=$6
  local cp_rows
  cp_rows=$(dep::attach_age_days "$graph" "$now")

  printf '%s\n%s\n' "$graph" "$cp_rows" | jq -sc \
    --argjson pitr "$pitr" \
    --argjson daily "$daily" \
    --argjson weekly "$weekly" \
    --argjson monthly "$monthly" \
    --arg now "$now" \
    "$_DEP_JQ_HELPERS"'
      .[0] as $graph | .[1] as $cp_rows |
      def bucket7: ((.age_days / 7) | floor);
      def bucket30: ((.age_days / 30) | floor);

      ($cp_rows | {
        window: [.[] | select(.age_days <= $pitr) | .restic_snapshot_id],
        daily_rep: ([.[] | select(.age_days > $pitr and .age_days <= ($pitr + $daily))] | group_by(.consistency_time_utc[0:10]) | map(max_by(.consistency_time_utc)) | map(.restic_snapshot_id)),
        weekly_rep: ([.[] | select(.age_days > ($pitr + $daily))] | group_by(bucket7) | map(max_by(.consistency_time_utc)) | map(.restic_snapshot_id) | reverse | .[0:$weekly]),
        monthly_rep: ([.[] | select(.age_days > ($pitr + $daily))] | group_by(bucket30) | map(max_by(.consistency_time_utc)) | map(.restic_snapshot_id) | reverse | .[0:$monthly])
      } | (.window + .daily_rep + .weekly_rep + .monthly_rep) | unique) as $kept_cp_ids |

      # 保持 checkpoint 自身は、チェーンが不完全でも削除しない（手動調査の余地を残す）
      [$cp_rows[] | select(.restic_snapshot_id as $id | $kept_cp_ids | index($id))] as $kept_rows |
      ([$kept_rows[] | .restic_snapshot_id]
        + [ $kept_rows[] as $row |
            chain_for_cp($graph; $row) as $chain |
            if chain_is_complete($chain) then
              [$chain.base_full.restic_snapshot_id]
              + $chain.binlog_snapshot_ids
              + (if (($row.uploads_snapshot_id // "") != "") then [$row.uploads_snapshot_id] else [] end)
            else [] end
          | .[] ]
        + ([$graph.fulls[] | select(.status == "VALID" and .consistency_time_utc <= $now)]
            | if length > 0 then [max_by(.consistency_time_utc).restic_snapshot_id] else [] end)
        + ([$graph.fulls[] | select(.status == "VALID" and .full_only == true and .archive == "weekly")]
            | sort_by(.consistency_time_utc) | reverse | .[0:$weekly] | map(.restic_snapshot_id))
        + ([$graph.fulls[] | select(.status == "VALID" and .full_only == true and .archive == "monthly")]
            | sort_by(.consistency_time_utc) | reverse | .[0:$monthly] | map(.restic_snapshot_id))
        | unique) as $keep_snaps |

      ([($graph.fulls[] | select(.status == "VALID") | .restic_snapshot_id),
        ($graph.checkpoints[] | select(.status == "VALID") | .restic_snapshot_id)] | unique) as $all_snaps |
      [$all_snaps[] | select((. as $s | $keep_snaps | index($s)) | not)] as $deletable |
      [$graph.binlogs[] | select((.snapshot_id as $s | $keep_snaps | index($s)) | not) | .snapshot_id] as $orphan_binlogs |

      {kept_snapshots: $keep_snaps, deletable_snapshots: $deletable, deletable_binlog_snapshots: $orphan_binlogs, kept_checkpoint_ids: $kept_cp_ids}
    '
}
