-- ============================================================
-- V239: 返還請求書の部分返還・純粋取消の締め除外（#858 項目10・11）
-- ============================================================
-- 部分返還では同じ原請求書へ複数枚の返還請求書を発行できるため、
-- V230 の「有効な返還請求書は原請求書ごとに1枚だけ」の生成列＋一意制約を外す。
-- 累計返還が原明細を超えないことは、原請求書行の FOR UPDATE ロック下で
-- サービスが明細単位に検証する（排他は原請求書行ロックで直列化する）。
-- 返還明細は original_invoice_item_id で原明細へ紐付け、明細単位の累計を引けるようにする。
-- 既存の全額返還明細は紐付けが無いまま（原請求書は返還済で閉じており再返還不可のため不要）。
--
-- rebill_excluded_flag は返還請求書側の「再請求しない純粋取消」印。
-- 全額返還で実績が未請求へ戻っても、この印がある実績は月次締めの未請求チェックと
-- 請求生成の対象から外れる（取消のみで締めが永久に残らないようにする）。
-- 部分返還では実績を解放しないため、この印は全額返還のときだけ立てる。

ALTER TABLE t_invoice
    MODIFY status ENUM('未送付','送付済','一部入金','入金済','一部返還','返還済')
        DEFAULT '未送付' COMMENT 'ステータス';

ALTER TABLE t_invoice
    DROP INDEX uk_invoice_active_return_original,
    DROP COLUMN active_return_original_id;

ALTER TABLE t_invoice
    ADD COLUMN rebill_excluded_flag TINYINT NOT NULL DEFAULT 0
        COMMENT '返還請求書: 再請求しない純粋取消（1=実績を締め未請求チェック・請求生成から除外）';

ALTER TABLE t_invoice_item
    ADD COLUMN original_invoice_item_id BIGINT NULL
        COMMENT '返還明細の原明細ID（t_invoice_item.id。明細単位の累計返還検証用）',
    ADD INDEX idx_invoice_item_original_item (original_invoice_item_id);
