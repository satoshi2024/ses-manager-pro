-- V312（#1714）: 外部勤怠同期の結果を要員×月×方向で残す。
-- 従来は m_system_config の attendance.sync.last-result 1行に最後の1回分だけが残り、
-- 次の実行で消えたため、誰まで送れたか分からず、失敗した人だけを送り直せなかった。
-- 人ごとの行を1人終わるごとに更新し、画面を開き直しても結果が見えるようにする。
-- 同じ法人・月・方向の同時実行は t_attendance_sync_lease の主キーで1つに絞る
-- （期限付き。落ちた実行のリースは期限切れ後に引き継げる）。

CREATE TABLE t_attendance_sync_run (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '同期実行ID',
    tenant_id       VARCHAR(100) NOT NULL COMMENT 'テナント境界',
    legal_entity_id BIGINT       NULL COMMENT '対象法人ID（不明はNULL）',
    work_month      VARCHAR(7)   NOT NULL COMMENT '対象月(YYYY-MM)',
    direction       VARCHAR(10)  NOT NULL COMMENT 'push / pull',
    provider        VARCHAR(30)  NULL COMMENT '連携先（mock / freee）',
    status          VARCHAR(20)  NOT NULL COMMENT 'PENDING / RUNNING / WAITING / SUCCEEDED / PARTIAL / FAILED',
    correlation_id  VARCHAR(64)  NULL COMMENT '相関ID',
    lease_token     VARCHAR(64)  NULL COMMENT 'この実行が持つリースのトークン',
    requested_by    BIGINT       NULL COMMENT '実行を依頼した user id',
    total_count     INT          NOT NULL DEFAULT 0 COMMENT '対象人数',
    success_count   INT          NOT NULL DEFAULT 0 COMMENT '成功人数',
    failed_count    INT          NOT NULL DEFAULT 0 COMMENT '失敗・確認できていない人数',
    started_at      DATETIME     NULL COMMENT '開始日時',
    finished_at     DATETIME     NULL COMMENT '終了日時',
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted_flag    TINYINT      NOT NULL DEFAULT 0,
    version         INT          NOT NULL DEFAULT 0,
    KEY idx_attendance_sync_run_month (tenant_id, work_month, direction, status),
    KEY idx_attendance_sync_run_status (status, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='外部勤怠同期の実行（法人×月×方向、#1714）';

CREATE TABLE t_attendance_sync_person (
    id                   BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '人ごと結果ID',
    tenant_id            VARCHAR(100) NOT NULL COMMENT 'テナント境界',
    run_id               BIGINT       NULL COMMENT '直近に処理した実行ID',
    legal_entity_id      BIGINT       NULL COMMENT '対象法人ID（不明はNULL）',
    engineer_id          BIGINT       NOT NULL COMMENT '要員ID',
    work_month           VARCHAR(7)   NOT NULL COMMENT '対象月(YYYY-MM)',
    direction            VARCHAR(10)  NOT NULL COMMENT 'push / pull',
    status               VARCHAR(20)  NOT NULL COMMENT 'PENDING / RUNNING / SUCCEEDED / FAILED / UNKNOWN / NOT_LINKED / SKIPPED',
    outcome              VARCHAR(20)  NULL COMMENT 'PUSHED / DUPLICATE / PULLED 等の内訳',
    payload_hash         VARCHAR(100) NULL COMMENT '送信内容（取得内容）のハッシュ',
    payload_snapshot     TEXT         NULL COMMENT '送信内容の控え（JSON）',
    attempt_count        INT          NOT NULL DEFAULT 0 COMMENT '試行回数',
    error_message        VARCHAR(500) NULL COMMENT 'エラーの理由（message key等、秘密は含めない）',
    pulled_count         INT          NOT NULL DEFAULT 0 COMMENT 'pull取得レコード件数',
    matched_count        INT          NOT NULL DEFAULT 0 COMMENT 'pull一致件数',
    diff_count           INT          NOT NULL DEFAULT 0 COMMENT 'pull差異件数',
    unmatched_count      INT          NOT NULL DEFAULT 0 COMMENT 'pull該当なし件数',
    rejected_count       INT          NOT NULL DEFAULT 0 COMMENT 'pull拒否件数',
    differences_snapshot TEXT         NULL COMMENT 'pull差異の控え（JSON、最大20件）',
    attempted_at         DATETIME     NULL COMMENT '直近の試行開始日時',
    sent_at              DATETIME     NULL COMMENT '送信（取得）成功日時',
    finished_at          DATETIME     NULL COMMENT '直近の試行終了日時',
    created_at           DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at           DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted_flag         TINYINT      NOT NULL DEFAULT 0,
    version              INT          NOT NULL DEFAULT 0,
    UNIQUE KEY uk_attendance_sync_person (tenant_id, engineer_id, work_month, direction),
    KEY idx_attendance_sync_person_run (run_id, status),
    KEY idx_attendance_sync_person_month (tenant_id, work_month, direction, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='外部勤怠同期の人ごと結果（要員×月×方向、#1714）';

CREATE TABLE t_attendance_sync_lease (
    tenant_id        VARCHAR(100) NOT NULL COMMENT 'テナント境界',
    legal_entity_key BIGINT       NOT NULL COMMENT '法人ID（不明は0）',
    work_month       VARCHAR(7)   NOT NULL COMMENT '対象月(YYYY-MM)',
    direction        VARCHAR(10)  NOT NULL COMMENT 'push / pull',
    run_id           BIGINT       NULL COMMENT 'リースを持つ実行ID',
    lease_token      VARCHAR(64)  NOT NULL COMMENT 'リースのトークン',
    expires_at       DATETIME     NOT NULL COMMENT 'リース期限（落ちた実行は期限後に引き継げる）',
    created_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant_id, legal_entity_key, work_month, direction)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='外部勤怠同期の法人×月×方向リース（同時実行を1つに絞る、#1714）';
