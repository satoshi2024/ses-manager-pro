-- #1711: freeeの利用制限（403で返る。約10分で回復）を権限誤りと決めつけず、
-- 接続ごとに送信を止めて自動で続けるための列。
-- 会計接続・給与接続の両方に、送信抑制の期限と種別を持たせる。
ALTER TABLE m_integration_connection
    ADD COLUMN send_suspended_until DATETIME NULL COMMENT '接続ごとの送信抑制期限（利用制限・レート制限）',
    ADD COLUMN send_suspension_kind VARCHAR(32) NULL COMMENT '送信抑制の種別: FORBIDDEN_SUSPECT/FORBIDDEN_CONFIRMED/RATE_LIMITED';

ALTER TABLE t_freee_connection
    ADD COLUMN send_suspended_until DATETIME NULL COMMENT '接続ごとの送信抑制期限（利用制限・レート制限）',
    ADD COLUMN send_suspension_kind VARCHAR(32) NULL COMMENT '送信抑制の種別: FORBIDDEN_SUSPECT/FORBIDDEN_CONFIRMED/RATE_LIMITED';

-- 利用制限による待機は試行回数に数えない代わりに、待機開始からの合計時間で上限を置く。
ALTER TABLE t_integration_job
    ADD COLUMN send_wait_started_at DATETIME NULL COMMENT '利用制限による待機の開始日時（合計待機の上限判定）';
