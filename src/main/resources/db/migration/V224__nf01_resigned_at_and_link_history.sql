-- V224: NF01 入社・退社（#697。2026-12-17 利用者決定）
-- 退社しても data は削除せず、画面に出さないだけにする。
-- 1. t_engineer.resigned_at（退社日＝退社案件の基準日。NULL は在籍中）を足す。status の値の集合は変えない。
--    退社の完了で status を Bench にするのをやめ、代わりに resigned_at を入れる。
--    既に完了した退社案件がある要員は、最新の退社案件の基準日で埋める（その後に復職・入社の
--    完了案件がある要員は在籍中として NULL のまま）。
-- 2. 要員とアカウントの紐付けの解除で記録を消さないため、履歴の表を足す。
--    解除時は t_engineer_account_link の行を履歴へ移してから外す（UNIQUE はそのまま）。
--    復職で同じ要員を再び紐付けられる。

ALTER TABLE t_engineer
    ADD COLUMN resigned_at DATE NULL COMMENT '退社日（退社案件の基準日。NULLは在籍中。退社済みは既定で一覧・マッチング・KPIから外す）';

CREATE INDEX idx_engineer_tenant_resigned ON t_engineer (tenant_id, resigned_at);

UPDATE t_engineer e
JOIN (
    SELECT c.engineer_id, c.anchor_date AS last_resignation_anchor_date,
           c.completed_at AS last_resignation_completed_at
    FROM t_lifecycle_case c
    WHERE c.lifecycle_type = 'RESIGNATION' AND c.status = 'COMPLETED' AND c.completed_at IS NOT NULL
      AND NOT EXISTS (
          SELECT 1 FROM t_lifecycle_case c2
          WHERE c2.engineer_id = c.engineer_id
            AND c2.lifecycle_type = 'RESIGNATION' AND c2.status = 'COMPLETED'
            AND c2.completed_at > c.completed_at
      )
) r ON r.engineer_id = e.id
SET e.resigned_at = r.last_resignation_anchor_date
WHERE e.resigned_at IS NULL
  AND NOT EXISTS (
      SELECT 1 FROM t_lifecycle_case re
      WHERE re.engineer_id = e.id
        AND re.lifecycle_type IN ('REINSTATEMENT', 'JOIN')
        AND re.status = 'COMPLETED'
        AND re.completed_at IS NOT NULL
        AND re.completed_at > r.last_resignation_completed_at
  );

CREATE TABLE t_engineer_account_link_history (
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id        VARCHAR(100) NOT NULL COMMENT 'tenant',
    engineer_id      BIGINT NOT NULL COMMENT '要員ID',
    sys_user_id      BIGINT NOT NULL COMMENT '連携ユーザーID',
    linked_by        BIGINT NULL COMMENT '紐付けたユーザーID',
    linked_at        DATETIME NULL COMMENT '紐付け日時',
    unlinked_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '解除日時',
    original_link_id BIGINT NULL COMMENT '解除前の t_engineer_account_link.id',
    INDEX idx_engineer_account_link_history_tenant_engineer (tenant_id, engineer_id, unlinked_at),
    INDEX idx_engineer_account_link_history_tenant_user (tenant_id, sys_user_id, unlinked_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='要員アカウント紐付けの解除履歴（退社等で解除しても記録を残す）';
