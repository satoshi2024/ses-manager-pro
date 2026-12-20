-- ============================================================
-- V230: 発行法人プロフィールと帳票（請求書）明細・税区分の列（#823 / #824）
-- ============================================================
-- #823: 発行者情報をシステム設定 company.* / legal_entity.{id}.* の2系統から
--       法人ごとのプロフィール（t_issuer_profile）と振込先口座
--       （t_issuer_bank_account）へ一本化する。発行済み帳票は発行時点の値を
--       issuer_snapshot_json に固定し、プロフィール変更の影響を受けない。
-- #824: 請求書明細に基本/超過/控除/立替/調整の行種別・税区分・精算内訳を
--       持たせ、税率別集計と返還請求書（invoice_type=RETURN）を支える。
-- 移行seed: legal_entity.{id}.* は id ごとに写す。company.* は組織の
--       legal_entity_id が1種類に決まる場合だけ写す（決まらなければ写さず、
--       IssuerProfileService の legacy fallback が初回保存まで効く）。
--       company.bank-info は自由文のため口座へ分解せず、口座が未登録の間は
--       legacy fallback が振込先として使い続ける。
-- ============================================================

CREATE TABLE t_issuer_profile (
    id                  BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    legal_entity_id     BIGINT NOT NULL COMMENT '法人ID（m_organization_unit.legal_entity_id）',
    legal_name          VARCHAR(200) NOT NULL COMMENT '正式名称（帳票の発行者名。組織マスタの表示名とは分ける）',
    postal_code         VARCHAR(10) NULL COMMENT '郵便番号',
    address_line1       VARCHAR(200) NULL COMMENT '住所1行目',
    address_line2       VARCHAR(200) NULL COMMENT '住所2行目',
    phone               VARCHAR(20) NULL COMMENT '電話番号',
    fax                 VARCHAR(20) NULL COMMENT 'FAX（任意）',
    representative_title VARCHAR(50) NULL COMMENT '代表者役職',
    representative_name VARCHAR(100) NULL COMMENT '代表者氏名',
    registration_number VARCHAR(14) NULL COMMENT '適格請求書発行事業者 登録番号（T+13桁）',
    logo_document_id    BIGINT NULL COMMENT 'ロゴ画像のdocument ID（任意）',
    seal_document_id    BIGINT NULL COMMENT '角印画像のdocument ID（任意。あれば印字）',
    default_remarks_json TEXT NULL COMMENT '帳票種別ごとの既定備考JSON（INVOICE/QUOTATION/SALES_ORDER/TIMESHEET）',
    staff_name          VARCHAR(100) NULL COMMENT '自社担当者名（帳票の担当欄）',
    effective_from      DATE NULL COMMENT '有効開始日（NULLは無期限に有効）',
    effective_to        DATE NULL COMMENT '有効終了日（NULLは無期限）',
    profile_version     INT NOT NULL DEFAULT 1 COMMENT 'プロフィールの版（保存ごとに+1。楽観ロックのversionとは別）',
    created_at          DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '作成日時',
    updated_at          DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新日時',
    deleted_flag        TINYINT NOT NULL DEFAULT 0 COMMENT '論理削除フラグ',
    version             INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
    -- 有効なプロフィールは法人ごとに1件。論理削除後の再作成を妨げないよう deleted_flag を含める（V106 と同じ形）。
    UNIQUE KEY uk_issuer_profile_legal_entity (legal_entity_id, deleted_flag)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='発行法人プロフィール（#823。帳票の発行者情報の正本）';

CREATE TABLE t_issuer_bank_account (
    id                  BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    legal_entity_id     BIGINT NOT NULL COMMENT '法人ID',
    bank_name           VARCHAR(100) NOT NULL COMMENT '銀行名',
    branch_name         VARCHAR(100) NULL COMMENT '支店名',
    account_type        VARCHAR(20) NULL COMMENT '口座種別（普通/当座等）',
    account_number      VARCHAR(20) NULL COMMENT '口座番号',
    account_holder_kana VARCHAR(100) NULL COMMENT '口座名義カナ',
    default_flag        TINYINT NOT NULL DEFAULT 0 COMMENT '既定口座フラグ（法人ごとに1件）',
    sort_order          INT NOT NULL DEFAULT 0 COMMENT '表示順',
    created_at          DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '作成日時',
    updated_at          DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新日時',
    deleted_flag        TINYINT NOT NULL DEFAULT 0 COMMENT '論理削除フラグ',
    INDEX idx_issuer_bank_account_legal_entity (legal_entity_id, deleted_flag, sort_order)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='発行法人の振込先口座（#823。複数可・既定1件）';

-- 請求書: 件名・返還・発行時点snapshot・税率別集計（#824）
-- status に返還済を追加する（V28 の ENUM のままでは返還時の UPDATE が
-- strict mode で必ず失敗する。既存値はそのまま残す）。
ALTER TABLE t_invoice
    MODIFY status ENUM('未送付','送付済','一部入金','入金済','返還済')
        DEFAULT '未送付' COMMENT 'ステータス';

ALTER TABLE t_invoice
    ADD COLUMN subject VARCHAR(200) NULL COMMENT '件名',
    ADD COLUMN invoice_type VARCHAR(10) NOT NULL DEFAULT 'NORMAL' COMMENT 'NORMAL/RETURN（返還請求書）',
    ADD COLUMN original_invoice_id BIGINT NULL COMMENT '返還請求書の元請求書ID',
    ADD COLUMN issuer_snapshot_json LONGTEXT NULL COMMENT '発行時点の発行者snapshot（IssuerSnapshot JSON）',
    ADD COLUMN billing_contact_snapshot_json LONGTEXT NULL COMMENT '発行時点の請求先担当者snapshot（AddresseeSnapshot JSON）',
    ADD COLUMN bank_account_snapshot_json LONGTEXT NULL COMMENT '発行時点の振込先snapshot（顧客上書き適用後のIssuerSnapshot JSON）',
    ADD COLUMN tax_rounding_mode VARCHAR(10) NULL COMMENT '消費税端数処理（DOWN/HALF_UP/UP。生成時点の設定値）',
    ADD COLUMN taxable_10 DECIMAL(14,0) NULL COMMENT '10%対象 税抜合計（円）',
    ADD COLUMN tax_10 DECIMAL(14,0) NULL COMMENT '10%対象 消費税額（円）',
    ADD COLUMN taxable_8 DECIMAL(14,0) NULL COMMENT '8%（軽減）対象 税抜合計（円）',
    ADD COLUMN tax_8 DECIMAL(14,0) NULL COMMENT '8%（軽減）対象 消費税額（円）',
    ADD COLUMN exempt_amount DECIMAL(14,0) NULL COMMENT '対象外（不課税・非課税）合計（円）',
    ADD INDEX idx_invoice_original (original_invoice_id);

-- 同じ原請求書への有効な返還請求書は1枚だけ（全額反転のため2枚目は必ず過大な返還）。
-- 未送付の返還請求書を取り消す（論理削除）と生成列がNULLへ戻り、出し直せる。
-- 既存行は invoice_type が既定の NORMAL のため生成列は全てNULLで、重複はあり得ない。
ALTER TABLE t_invoice
    ADD COLUMN active_return_original_id BIGINT
        GENERATED ALWAYS AS (IF(invoice_type = 'RETURN' AND COALESCE(deleted_flag, 0) = 0,
                                original_invoice_id, CAST(NULL AS SIGNED))) VIRTUAL
        COMMENT '有効な返還請求書の元請求書ID（生成列。一意制約用）',
    ADD UNIQUE KEY uk_invoice_active_return_original (active_return_original_id);

-- 請求書明細: 基本/超過/控除/立替/調整の行と税区分・精算内訳（#824）。
-- 1実績から基本行+超過/控除行を作るため work_record_id 単列UNIQUEを外し、
-- (invoice_id, work_record_id, line_type) のUNIQUEへ替える。手入力行は work_record_id がNULL。
-- 請求書を跨いだ二重請求は active_work_record_id の一意制約で止める（下記）。
-- 既存行は line_type がNULLのまま旧形（摘要・金額）で表示し、再計算しない。
ALTER TABLE t_invoice_item
    ADD COLUMN line_type VARCHAR(10) NULL COMMENT 'BASE/OVER/UNDER/EXPENSE/ADJUST（既存行はNULL=旧形）',
    ADD COLUMN line_no INT NULL COMMENT '明細の並び順',
    ADD COLUMN item_name VARCHAR(200) NULL COMMENT '品目名',
    ADD COLUMN detail_text VARCHAR(1000) NULL COMMENT '内容（案件名・期間・実績時間等の補足）',
    ADD COLUMN quantity DECIMAL(10,2) NULL COMMENT '数量',
    ADD COLUMN unit VARCHAR(20) NULL COMMENT '単位（式/h等）',
    ADD COLUMN unit_price DECIMAL(14,2) NULL COMMENT '単価（控除行は負）',
    ADD COLUMN tax_category VARCHAR(10) NULL COMMENT '税区分（10/8R/EXEMPT）',
    ADD COLUMN engineer_display_name VARCHAR(100) NULL COMMENT '発行時点の要員表示名（イニシャル）',
    ADD COLUMN work_period_from DATE NULL COMMENT '作業期間開始日',
    ADD COLUMN work_period_to DATE NULL COMMENT '作業期間終了日',
    ADD COLUMN actual_hours DECIMAL(6,2) NULL COMMENT '実績時間（h）',
    ADD COLUMN settlement_min DECIMAL(6,2) NULL COMMENT '精算幅下限（h）',
    ADD COLUMN settlement_max DECIMAL(6,2) NULL COMMENT '精算幅上限（h）';

ALTER TABLE t_invoice_item
    MODIFY COLUMN work_record_id BIGINT NULL COMMENT '対象実績ID（手入力行はNULL）',
    ADD INDEX idx_invoice_item_work_record (work_record_id);

-- 単列UNIQUE（V5 のインラインUNIQUE。索引名は列名）は FK の索引としても使われているため、
-- 上で代替索引を足してから外す。
ALTER TABLE t_invoice_item
    DROP INDEX work_record_id,
    ADD UNIQUE KEY uk_invoice_item_work_record_line (invoice_id, work_record_id, line_type);

-- 二重請求防止の請求権（claim）。有効な（返還済でない）請求書の基本行だけが
-- active_work_record_id = work_record_id を持ち、一意制約で請求書を跨いだ重複を止める。
-- 超過/控除行・手入力行・返還請求書の明細はNULL。返還時は原請求書の明細をNULLへ戻して
-- 実績を未請求へ解放し（再請求可）、返還取消時は基本行へ戻す（再請求済みなら一意制約で失敗）。
-- 既存行は V5 の単列UNIQUEにより実績ごとに最大1行しか無いため、backfill で重複は生じない。
-- 論理削除済み請求書の明細（取消時は明細を物理削除するため通常は残らない）には付けない。
ALTER TABLE t_invoice_item
    ADD COLUMN active_work_record_id BIGINT NULL
        COMMENT '二重請求防止の請求権（有効な請求書の基本行のみ実績ID。それ以外はNULL）';

UPDATE t_invoice_item it
  JOIN t_invoice i ON i.id = it.invoice_id AND COALESCE(i.deleted_flag, 0) = 0
   SET it.active_work_record_id = it.work_record_id
 WHERE it.work_record_id IS NOT NULL;

ALTER TABLE t_invoice_item
    ADD UNIQUE KEY uk_invoice_item_active_work_record (active_work_record_id);

-- 実績: 超過/控除の内訳を確定時に固定する（#824。計算式は変えない）
ALTER TABLE t_work_record
    ADD COLUMN applied_selling_price DECIMAL(14,0) NULL COMMENT '適用月額単価（円。billing_amount計算時の単価。請求明細の基本行に使う）',
    ADD COLUMN over_hours DECIMAL(6,2) NULL COMMENT '超過時間（h。実績>上限のとき）',
    ADD COLUMN under_hours DECIMAL(6,2) NULL COMMENT '不足時間（h。実績<下限のとき）',
    ADD COLUMN over_unit_price DECIMAL(14,2) NULL COMMENT '超過単価（円/h）',
    ADD COLUMN under_unit_price DECIMAL(14,2) NULL COMMENT '控除単価（円/h。正の値）';

-- 顧客: 支払サイト・既定件名・振込先上書き（#824。顧客側の設定を優先する）
ALTER TABLE m_customer
    ADD COLUMN payment_closing_day INT NULL COMMENT '支払サイト締め日（1-31、99=月末）',
    ADD COLUMN payment_month_offset INT NULL COMMENT '支払サイト支払月（締め月からの月数。1=翌月）',
    ADD COLUMN payment_day INT NULL COMMENT '支払サイト支払日（1-31、99=月末）',
    ADD COLUMN default_subject VARCHAR(200) NULL COMMENT '請求書の既定件名',
    ADD COLUMN bank_name_override VARCHAR(100) NULL COMMENT '振込先上書き 銀行名',
    ADD COLUMN branch_name_override VARCHAR(100) NULL COMMENT '振込先上書き 支店名',
    ADD COLUMN account_type_override VARCHAR(20) NULL COMMENT '振込先上書き 口座種別',
    ADD COLUMN account_number_override VARCHAR(20) NULL COMMENT '振込先上書き 口座番号',
    ADD COLUMN account_holder_kana_override VARCHAR(100) NULL COMMENT '振込先上書き 口座名義カナ';

-- 見積書・注文請書: 発行時点の発行者snapshot（#823）
ALTER TABLE t_quotation
    ADD COLUMN issuer_snapshot_json LONGTEXT NULL COMMENT '発行時点の発行者snapshot（IssuerSnapshot JSON）';
ALTER TABLE t_sales_order
    ADD COLUMN issuer_snapshot_json LONGTEXT NULL COMMENT '発行時点の発行者snapshot（IssuerSnapshot JSON）';

-- 消費税の端数処理設定（#824。税率ごとに1回だけ処理する。既定は従来どおり切捨て）
INSERT IGNORE INTO m_system_config (config_key, config_value, description) VALUES
  ('billing.tax-rounding-mode', 'DOWN', '消費税端数処理(DOWN=切捨て/HALF_UP=四捨五入/UP=切上げ。税率ごとに1回)');

-- 移行seed 1: legal_entity.{id}.address / .invoice-registration-number を id ごとに写す。
-- 正式名称はその法人の最上位組織名（無ければ空。管理画面で直す）。
INSERT INTO t_issuer_profile (legal_entity_id, legal_name, address_line1, registration_number, profile_version)
SELECT ids.legal_entity_id,
       COALESCE((SELECT ou.name FROM m_organization_unit ou
                  WHERE ou.legal_entity_id = ids.legal_entity_id AND ou.deleted_flag = 0
                  ORDER BY (ou.parent_id IS NOT NULL), ou.id LIMIT 1), ''),
       NULLIF(MAX(CASE WHEN c.config_key LIKE '%.address' THEN c.config_value END), ''),
       NULLIF(MAX(CASE WHEN c.config_key LIKE '%.invoice-registration-number' THEN c.config_value END), ''),
       1
  FROM (SELECT DISTINCT CAST(SUBSTRING_INDEX(SUBSTRING_INDEX(config_key, '.', 2), '.', -1) AS UNSIGNED)
                AS legal_entity_id
          FROM m_system_config
         WHERE config_key REGEXP '^legal_entity\\.[0-9]+\\.(address|invoice-registration-number)$') ids
  JOIN m_system_config c
    ON c.config_key IN (CONCAT('legal_entity.', ids.legal_entity_id, '.address'),
                        CONCAT('legal_entity.', ids.legal_entity_id, '.invoice-registration-number'))
 GROUP BY ids.legal_entity_id;

-- 移行seed 2: company.* は組織の legal_entity_id が1種類に決まる場合だけ写す。
-- 決まらない場合は写さない（どの法人の値か判別できないため。legacy fallback が効く）。
INSERT INTO t_issuer_profile (legal_entity_id, legal_name, address_line1, registration_number, profile_version)
SELECT ou.legal_entity_id,
       COALESCE(NULLIF((SELECT config_value FROM m_system_config WHERE config_key = 'company.name'), ''), ''),
       NULLIF((SELECT config_value FROM m_system_config WHERE config_key = 'company.address'), ''),
       NULLIF((SELECT config_value FROM m_system_config WHERE config_key = 'company.invoice-registration-number'), ''),
       1
  FROM (SELECT DISTINCT legal_entity_id FROM m_organization_unit
         WHERE deleted_flag = 0 AND legal_entity_id IS NOT NULL) ou
 WHERE (SELECT COUNT(DISTINCT legal_entity_id) FROM m_organization_unit
         WHERE deleted_flag = 0 AND legal_entity_id IS NOT NULL) = 1
   AND NOT EXISTS (SELECT 1 FROM t_issuer_profile p
                    WHERE p.legal_entity_id = ou.legal_entity_id AND p.deleted_flag = 0)
   AND EXISTS (SELECT 1 FROM m_system_config
                WHERE config_key IN ('company.name', 'company.address', 'company.invoice-registration-number')
                  AND config_value IS NOT NULL AND config_value <> '');

-- 移行seed 3: seed 1 で作ったプロフィールの空項目を、単一法人の場合だけ company.* で補う。
-- （legal_entity.{id}.address だけ設定された環境で、これまで印字されていた
--   company.name / company.invoice-registration-number が消えるのを防ぐ）
-- 正式名称だけは company.name を優先する。seed 1 の名称は組織名からの推定で、
-- これまで請求書に印字されていたのは company.name のため（単一法人では同一法人の値）。
-- 住所・登録番号は legal_entity.{id}.*（注文請書が使っていた法人別の値）を優先し、
-- 空の場合だけ company.* で補う。
UPDATE t_issuer_profile p
   SET p.legal_name = COALESCE(
        NULLIF((SELECT config_value FROM m_system_config WHERE config_key = 'company.name'), ''),
        p.legal_name),
       p.address_line1 = COALESCE(p.address_line1,
        NULLIF((SELECT config_value FROM m_system_config WHERE config_key = 'company.address'), '')),
       p.registration_number = COALESCE(p.registration_number,
        NULLIF((SELECT config_value FROM m_system_config WHERE config_key = 'company.invoice-registration-number'), ''))
 WHERE p.deleted_flag = 0
   AND (SELECT COUNT(DISTINCT legal_entity_id) FROM m_organization_unit
         WHERE deleted_flag = 0 AND legal_entity_id IS NOT NULL) = 1;
