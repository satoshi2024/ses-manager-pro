-- ============================================================
-- V289: PR #1583 レビュー対応（入金一部振替の元ID・法人未確定依頼のNULL許容）
--   - t_invoice_payment.transfer_source_payment_id: 一部振替時の元入金ID（過去分一括作成の二重計上防止）
--   - t_gl_posting_request.legal_entity_id: NULL許容（法人が決まらない依頼も止まった一覧へ残す）
--   - t_gl_auto_journal_pending.legal_entity_id: NULL許容（同上）
-- ============================================================

ALTER TABLE t_invoice_payment
    ADD COLUMN transfer_source_payment_id BIGINT NULL COMMENT '一部振替時の元入金ID（重複自動仕訳防止）' AFTER cancel_reason,
    ADD INDEX idx_invoice_payment_xfer_src (transfer_source_payment_id);

ALTER TABLE t_gl_posting_request
    MODIFY COLUMN legal_entity_id BIGINT NULL COMMENT '法人ID（未確定時はNULL）';

ALTER TABLE t_gl_auto_journal_pending
    MODIFY COLUMN legal_entity_id BIGINT NULL COMMENT '法人ID（未確定時はNULL）';
