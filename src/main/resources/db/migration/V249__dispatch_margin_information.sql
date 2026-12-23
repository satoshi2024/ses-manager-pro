-- ============================================================
-- V249: マージン率等の情報提供（#1027 HK-08、派遣法23条5項・施行規則18条の2）
--
-- 1. t_dispatch_wage_monthly: 派遣労働者に払った賃金の月次履歴。
--    入れ方はCSV取込・手入力（freeeは後で足せるよう source に値を用意するだけ）。
--    同じ人・同じ月に派遣でない仕事があるときは派遣の分だけを入れてもらい、
--    自動で按分しない。賞与は支払った月に入れる。
--    import_key はCSV取込の自然キー（tenant・要員・契約・対象月）のhashで、
--    同じファイルを再取込しても2倍にならないための一意キー。手入力はNULL。
-- 2. t_dispatch_margin_snapshot: 派遣元事業所×事業年度の確定snapshot。
--    数字・説明文・元データhash・版を固定し、公開した版は書き換えない
--    （直すときは新しい版を作る）。公開日・URL・公開者は後から記録する。
-- 3. 設定: 料金の平均額の税込換算（billing_amount は税抜き前提のため、
--    初期値は事業報告書と同じ税込みとし税率で換算する。税込・税抜の別と
--    税率は設定で変えられる）と、未確定を知らせる期限（事業年度終了から
--    何か月か。法令は「なるべく早く」のため設定で変えられる）。
--    公開ページは作らない（貼り付けHTML・PDF・CSVの出力だけ）。
-- ============================================================

CREATE TABLE t_dispatch_wage_monthly (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '賃金月次ID',
  tenant_id     VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  engineer_id   BIGINT NOT NULL COMMENT '要員ID（t_engineer.id）',
  contract_id   BIGINT COMMENT '派遣契約ID（t_contract.id。任意。賞与など実績の無い月に払った分は契約を指定する）',
  target_month  VARCHAR(7) NOT NULL COMMENT '対象月（YYYY-MM。賞与は支払った月）',
  wage_amount   DECIMAL(14,2) NOT NULL COMMENT '賃金の総額（円。手当・賞与を含む派遣の分だけ）',
  labor_hours   DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '対象の労働時間（時間）',
  source        VARCHAR(20) NOT NULL COMMENT '入れ方（CSV / MANUAL / FREEE）',
  note          TEXT COMMENT '備考',
  import_key    VARCHAR(64) COMMENT 'CSV取込の自然キーhash（再取込の冪等用。手入力・freeeはNULL）',
  version       INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag  TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_dispatch_wage_import_key (import_key),
  INDEX idx_dispatch_wage_engineer_month (tenant_id, engineer_id, target_month),
  INDEX idx_dispatch_wage_month (tenant_id, target_month),
  INDEX idx_dispatch_wage_contract (contract_id),
  CONSTRAINT chk_dispatch_wage_source CHECK (source IN ('CSV', 'MANUAL', 'FREEE')),
  CONSTRAINT chk_dispatch_wage_amount CHECK (wage_amount >= 0),
  CONSTRAINT chk_dispatch_wage_hours CHECK (labor_hours >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='派遣労働者の賃金月次（#1027）';

CREATE TABLE t_dispatch_margin_snapshot (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '情報提供snapshotID',
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  dispatch_office_id    BIGINT NOT NULL COMMENT '派遣元事業所ID（m_dispatch_office.id）',
  office_name           VARCHAR(200) NOT NULL COMMENT '確定時点の事業所名',
  fiscal_year           INT NOT NULL COMMENT '事業年度（年度の始まる年。末月12月のときはその年）',
  period_start_month    VARCHAR(7) NOT NULL COMMENT '事業年度の始めの月（YYYY-MM）',
  period_end_month      VARCHAR(7) NOT NULL COMMENT '事業年度の終わりの月（YYYY-MM）',
  version_no            INT NOT NULL COMMENT '版（事業所×事業年度の中で1から）',
  no_result_flag        TINYINT NOT NULL DEFAULT 0 COMMENT '実績なし（労働時間の合計が0）か',
  worker_count          INT NOT NULL DEFAULT 0 COMMENT '派遣労働者の数',
  worker_count_as_of    DATE NOT NULL COMMENT '派遣労働者の数がいつの数か',
  worker_count_basis    VARCHAR(20) NOT NULL COMMENT '数の取り方（LATEST=直近 / JUNE1=6月1日）',
  client_count          INT NOT NULL DEFAULT 0 COMMENT '派遣先の数（年度の中で派遣した先の実数）',
  fee_total             DECIMAL(16,2) NOT NULL DEFAULT 0 COMMENT '派遣料金の合計（円。税込換算後の値）',
  wage_total            DECIMAL(16,2) NOT NULL DEFAULT 0 COMMENT '賃金の合計（円）',
  labor_hours_total     DECIMAL(12,2) NOT NULL DEFAULT 0 COMMENT '労働時間の合計（時間。料金側）',
  wage_hours_total      DECIMAL(12,2) NOT NULL DEFAULT 0 COMMENT '賃金の対象労働時間の合計（時間）',
  fee_average           BIGINT COMMENT '派遣料金の平均額（円。1人1日8時間換算、四捨五入。実績なしはNULL）',
  wage_average          BIGINT COMMENT '賃金の平均額（円。1人1日8時間換算、四捨五入。実績なしはNULL）',
  margin_rate           DECIMAL(5,1) COMMENT 'マージン率（%。丸めた平均額から計算、小数第1位。実績なしはNULL）',
  fee_tax_included_flag TINYINT NOT NULL DEFAULT 1 COMMENT '料金の平均額が税込みか（1=税込み）',
  fee_tax_rate_percent  DECIMAL(5,2) NOT NULL DEFAULT 0 COMMENT '税込換算に使った税率（%）',
  labor_agreement_id    BIGINT COMMENT '労使協定ID（m_labor_agreement.id。任意）',
  agreement_flag        TINYINT NOT NULL DEFAULT 0 COMMENT '労使協定を結んでいるか（1=結んでいる）',
  agreement_scope       TEXT COMMENT '協定の対象の範囲',
  agreement_valid_to    DATE COMMENT '協定の有効期間の末日',
  training_content      TEXT COMMENT '教育訓練の内容',
  consultation_contact  TEXT COMMENT 'キャリアコンサルティングの相談窓口',
  other_note            TEXT COMMENT 'その他参考になること（福利厚生など）',
  source_hash           VARCHAR(64) NOT NULL COMMENT '確定に使った元データのhash（確定後の変更検知用）',
  confirmed_by          BIGINT COMMENT '確定したユーザーID',
  confirmed_by_name     VARCHAR(200) COMMENT '確定した人の名前（確定時点）',
  confirmed_at          DATETIME NOT NULL COMMENT '確定した日時',
  published_date        DATE COMMENT '公開した日',
  published_url         VARCHAR(1000) COMMENT '公開した場所のURL',
  published_by          BIGINT COMMENT '公開したユーザーID',
  published_by_name     VARCHAR(200) COMMENT '公開した人の名前（記録時点）',
  version               INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版（公開記録の更新用）',
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_dispatch_margin_snapshot_version
    (tenant_id, dispatch_office_id, fiscal_year, version_no),
  INDEX idx_dispatch_margin_snapshot_office (tenant_id, dispatch_office_id, fiscal_year),
  CONSTRAINT chk_dispatch_margin_worker_basis CHECK (worker_count_basis IN ('LATEST', 'JUNE1'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='マージン率等の情報提供 確定snapshot（#1027）';

-- 料金の平均額は初期値を税込みとし、税抜き前提の billing_amount を税率で換算する。
-- 税込・税抜の扱いは社労士・労働局への確認点のため、設定で切り替えられるようにする。
INSERT IGNORE INTO m_system_config (config_key, config_value, description) VALUES
  ('dispatch.margin.fee-tax-included', 'true',
   'マージン率等の情報提供: 派遣料金の平均額を税込みにするか（billing_amountは税抜き前提のため税率で換算する）'),
  ('dispatch.margin.fee-tax-rate-percent', '10',
   'マージン率等の情報提供: 税込換算に使う税率（%）'),
  ('dispatch.margin.deadline-months', '1',
   'マージン率等の情報提供: 事業年度の終わりから何か月で未確定をHRに知らせるか');
