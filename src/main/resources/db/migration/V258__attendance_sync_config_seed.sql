-- ============================================================
-- V258: 勤怠まわりのシステム設定の初期行（#1180）
--
-- attendance.sync.provider 等はコード側に既定値と入力検証（SystemConfigServiceImpl の
-- SCHEMAS）があるのに初期行が無く、システム設定の画面（DB行の一覧）に出なかった。
-- 画面に設定を足す操作も無いため、freee人事労務へ切り替えられなかった。
-- 既定値はコード既定と同じ（mock / 締切日5日 / 差異許容480分 / Asia/Tokyo）。
-- 既にAPI等で値を入れている環境は INSERT IGNORE で上書きしない。
-- 本番（prod profile）では provider=mock のまま外部勤怠同期の送信・照合取得を
-- 実行できない（AttendanceSyncServiceImpl）。freeeへ送る場合は給与連携の接続と
-- 従業員対応付けを済ませてから attendance.sync.provider を freee に変える。
-- ============================================================

INSERT IGNORE INTO m_system_config (config_key, config_value, description) VALUES
  ('attendance.sync.provider', 'mock', '外部勤怠同期の連携先（mock=模擬連携・テスト用でどこにも届かない／freee=freee人事労務）。本番ではmockのまま送信・照合取得できない。freeeへ送る場合は給与連携の接続と従業員対応付けの後にfreeeへ変える'),
  ('attendance.sync.timezone', 'Asia/Tokyo', '外部勤怠同期で使うタイムゾーン（例 Asia/Tokyo）'),
  ('attendance.submission-closing-day', '5', '勤怠の提出締切日（翌月の何日まで。1〜31）'),
  ('attendance.discrepancy.threshold-minutes', '480', '客先工数と雇用勤怠の差異を要確認とする許容（分）');
