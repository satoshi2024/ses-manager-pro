-- ============================================================
-- V265: AIの単価の設定の初期行（#1280）
--
-- 「AI評価」の画面の費用は、監査ログに残る token 数にこの単価を掛けた目安。
-- 単価は provider・モデルごとに違い、為替でも変わるため、既定値は 0（未設定）にして
-- 画面では「単価が未設定」と出す。値は「システム設定」の画面で入れる。
-- ============================================================

INSERT IGNORE INTO m_system_config (config_key, config_value, description) VALUES
  ('ai.price.input-yen-per-million-tokens', '0', 'AIの入力100万tokenあたりの単価（円）。0は未設定'),
  ('ai.price.output-yen-per-million-tokens', '0', 'AIの出力100万tokenあたりの単価（円）。0は未設定');
