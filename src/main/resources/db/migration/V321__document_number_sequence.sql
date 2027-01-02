-- V321: 見積番号・注文番号の月ごとの採番（#1854）
-- MAX + 1 の採番は、同時登録で一意キー違反と deadlock になる。行 lock で 1 つずつ番号を渡す。
-- 行は初めて採番した時に、既存の番号の最大値から作る（この移行では作らない）。
CREATE TABLE t_document_number_sequence (
    number_type VARCHAR(20) NOT NULL COMMENT '番号の種類（QUOTATION / SALES_ORDER）',
    number_month CHAR(6) NOT NULL COMMENT '採番の月（yyyyMM）',
    last_number BIGINT NOT NULL DEFAULT 0 COMMENT '最後に渡した番号',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (number_type, number_month)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='見積番号・注文番号の月次採番';
