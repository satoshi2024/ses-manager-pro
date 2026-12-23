-- ============================================================
-- V245: 抵触日計算の修正（#1025 HK-06）
--
-- 1. クーリングは日数ではなく月で数える。新しい設定
--    compliance.cooling-period-months（既定3）を足す。
--    旧 compliance.cooling-period-days は読まなくなり、設定一覧からも外れる。
--    既存行は消さない（参照が無いため残っても動作に影響しない）。
-- 2. 上限の既定は個人単位・事業所単位とも36か月。行が無い環境にだけ
--    既定値を入れる（INSERT IGNORE）。既に値を入れている環境の値は
--    勝手に変えず、36と違う場合は設定画面に注意を出す。
-- ============================================================

INSERT IGNORE INTO m_system_config (config_key, config_value, description) VALUES
  ('compliance.cooling-period-months', '3', '抵触日のクーリング期間（月）。前の派遣の終了日の翌日からこの月数を超えて空いたときだけ数え直す'),
  ('compliance.limitation.workplace-months', '36', '事業所単位の派遣可能期間の上限（月）'),
  ('compliance.limitation.organization-months', '36', '個人単位（組織単位）の派遣可能期間の上限（月）');
