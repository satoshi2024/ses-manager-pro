-- ============================================================
-- V280: マージン率等の情報提供の公開の記録を何件でも残す（#1523）
--
-- 1. 公開の記録を t_dispatch_margin_publication に分ける。確定snapshot 1件に
--    場所の種類・公開した日・URL・記録した人を何件でも付けられる。
--    会社のサイトと人材サービス総合サイトの両方に公開する（#1019 の決定）。
-- 2. 今ある1組の記録（published_date / published_url）を新しい表へ写す。
--    どこに公開したかは残っていないため、種類は UNSPECIFIED（種類の記録なし）とし、
--    推測で埋めない。公開した日の無いURLだけの記録も、消さずに日付を空のまま写す。
-- 3. 元の列は消さない（アプリはもう読み書きしない）。
-- 同時に触ったときの確認は、今までどおり確定snapshotの version で行う。
-- ============================================================

CREATE TABLE t_dispatch_margin_publication (
  id                BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '公開の記録ID',
  tenant_id         VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  snapshot_id       BIGINT NOT NULL COMMENT '確定snapshotID（t_dispatch_margin_snapshot.id）',
  place_type        VARCHAR(30) NOT NULL COMMENT '場所の種類（COMPANY_SITE=会社のサイト / JINZAI_SERVICE_SITE=人材サービス総合サイト / OTHER=その他 / UNSPECIFIED=種類の記録なし。移行した行だけ）',
  published_date    DATE COMMENT '公開した日（移行した行だけ空があり得る）',
  published_url     VARCHAR(1000) COMMENT '公開した場所のURL',
  published_by      BIGINT COMMENT '記録したユーザーID',
  published_by_name VARCHAR(200) COMMENT '記録した人の名前（記録時点）',
  created_at        DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at        DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag      TINYINT NOT NULL DEFAULT 0,
  INDEX idx_dispatch_margin_publication_snapshot (tenant_id, snapshot_id),
  CONSTRAINT fk_dispatch_margin_publication_snapshot
    FOREIGN KEY (snapshot_id) REFERENCES t_dispatch_margin_snapshot(id),
  CONSTRAINT chk_dispatch_margin_publication_place
    CHECK (place_type IN ('COMPANY_SITE', 'JINZAI_SERVICE_SITE', 'OTHER', 'UNSPECIFIED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='マージン率等の情報提供 公開の記録（#1523）';

INSERT INTO t_dispatch_margin_publication
  (tenant_id, snapshot_id, place_type, published_date, published_url,
   published_by, published_by_name, deleted_flag)
SELECT tenant_id, id, 'UNSPECIFIED', published_date, published_url,
       published_by, published_by_name, deleted_flag
  FROM t_dispatch_margin_snapshot
 WHERE published_date IS NOT NULL OR published_url IS NOT NULL
 ORDER BY id;
