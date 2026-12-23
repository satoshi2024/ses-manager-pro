-- ============================================================
-- V250: 労働者派遣事業報告書（様式第11号）の集計と年3報告の期限（#1028 HK-09）
--
-- 1. m_dispatch_business_classification: 事業報告の業務の分類
--    （日本標準職業分類の中分類。様式第11号第3面・第4面の並び）。
--    様式の年度ごとに変えられるよう form_year を持つ。2026年度・2027年度分を入れる。
--    profile へ business_classification_code を足し、契約ごとに選ぶ。空の契約は
--    集計画面の不足一覧で知らせる（推測で埋めない）。
-- 2. m_customer.related_dispatch_client_flag: 関係派遣先（グループ会社など）の印。
--    様式第12号-2 の割合（関係派遣先の総労働時間÷全部の総労働時間、
--    百分率で小数第2位以下切捨て、上限80%。派遣法23条の2・施行規則18条の3）に使う。
--    60歳以上の定年退職者分は手入力で除く（集計画面の手入力欄）。
-- 3. m_dispatch_report_field_layout: 様式の面・欄の並びの設定表。
--    年度が変わってもコードを変えずに並びを直せるようにする。
-- 4. t_dispatch_annual_report_draft: 手入力欄と手修正（理由付き）の下書き。
--    計算した数字と並べて見せ、確定snapshotにも両方を残す。
-- 5. t_dispatch_annual_report_snapshot: 確定snapshot。面・欄番号付きの数字、
--    様式の版（年度）、元データhashを固定し、確定した版は書き換えない。
--    様式PDFへ直接は書かず、書き写し用Excelを出す。
-- 6. t_dispatch_report_submission: 年3報告（様式第11号・第12号・第12号-2）の
--    提出記録。提出済みは人が日付と受付番号を入れて付ける。システムは自分で付けない。
-- 紹介予定派遣・日雇派遣は行わない初期値（#1019要判断5）のため欄は手入力の既定0。
-- ============================================================

CREATE TABLE m_dispatch_business_classification (
  id          BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '業務分類ID',
  tenant_id   VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  form_year   INT NOT NULL COMMENT '様式の年度（提出する年）',
  code        VARCHAR(10) NOT NULL COMMENT '分類番号（日本標準職業分類の中分類。様式の並び）',
  name        VARCHAR(200) NOT NULL COMMENT '分類名',
  face_no     INT NOT NULL COMMENT '様式第11号の面（3または4）',
  sort_order  INT NOT NULL DEFAULT 0 COMMENT '並び順',
  active_flag TINYINT NOT NULL DEFAULT 1 COMMENT '有効か（1=有効）',
  version     INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at  DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at  DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_dispatch_business_classification (tenant_id, form_year, code),
  INDEX idx_dispatch_business_classification_year (tenant_id, form_year, sort_order)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='事業報告の業務の分類（日本標準職業分類の中分類、様式年度別）';

INSERT INTO m_dispatch_business_classification
  (tenant_id, form_year, code, name, face_no, sort_order) VALUES
  ('default', 2026, '01', '管理的公務員', 3, 1),
  ('default', 2026, '02', '法人・団体役員', 3, 2),
  ('default', 2026, '03', '法人・団体管理職員', 3, 3),
  ('default', 2026, '04', 'その他の管理的職業従事者', 3, 4),
  ('default', 2026, '05', '研究者', 3, 5),
  ('default', 2026, '06', '農林水産技術者', 3, 6),
  ('default', 2026, '07', '製造技術者（開発）', 3, 7),
  ('default', 2026, '08', '製造技術者（開発を除く）', 3, 8),
  ('default', 2026, '09', '建築・土木・測量技術者', 3, 9),
  ('default', 2026, '10', '情報処理・通信技術者', 3, 10),
  ('default', 2026, '11', 'その他の技術者', 3, 11),
  ('default', 2026, '12-1', '医師', 3, 12),
  ('default', 2026, '12-2', '薬剤師', 3, 13),
  ('default', 2026, '12-3', '歯科医師・獣医師', 3, 14),
  ('default', 2026, '13-1', '看護師', 3, 15),
  ('default', 2026, '13-2', '准看護師', 3, 16),
  ('default', 2026, '13-3', '保健師・助産師', 3, 17),
  ('default', 2026, '14-1', '診療放射線技師', 3, 18),
  ('default', 2026, '14-2', '臨床検査技師', 3, 19),
  ('default', 2026, '14-3', 'その他の医療技術者', 3, 20),
  ('default', 2026, '15', 'その他の保健医療従事者', 3, 21),
  ('default', 2026, '16', '社会福祉専門職業従事者', 3, 22),
  ('default', 2026, '17', '法務従事者', 3, 23),
  ('default', 2026, '18', '経営・金融・保険専門職業従事者', 3, 24),
  ('default', 2026, '19', '教員', 3, 25),
  ('default', 2026, '20', '宗教家', 3, 26),
  ('default', 2026, '21', '著述家・記者・編集者', 3, 27),
  ('default', 2026, '22', '美術家・デザイナー・写真家・映像撮影者', 3, 28),
  ('default', 2026, '23', '音楽家・舞台芸術家', 3, 29),
  ('default', 2026, '24', 'その他の専門的職業従事者', 3, 30),
  ('default', 2026, '25', '一般事務従事者', 3, 31),
  ('default', 2026, '26', '会計事務従事者', 3, 32),
  ('default', 2026, '27', '生産関連事務従事者', 3, 33),
  ('default', 2026, '28', '営業・販売事務従事者', 3, 34),
  ('default', 2026, '29', '外勤事務従事者', 3, 35),
  ('default', 2026, '30', '運輸・郵便事務従事者', 3, 36),
  ('default', 2026, '31', '事務用機器操作員', 3, 37),
  ('default', 2026, '32', '商品販売従事者', 4, 38),
  ('default', 2026, '33', '販売類似職業従事者', 4, 39),
  ('default', 2026, '34', '営業職業従事者', 4, 40),
  ('default', 2026, '35', '家庭生活支援サービス職業従事者', 4, 41),
  ('default', 2026, '36', '介護サービス職業従事者', 4, 42),
  ('default', 2026, '37', '保健医療サービス職業従事者', 4, 43),
  ('default', 2026, '38', '生活衛生サービス職業従事者', 4, 44),
  ('default', 2026, '39', '飲食物調理従事者', 4, 45),
  ('default', 2026, '40', '接客・給仕職業従事者', 4, 46),
  ('default', 2026, '41', '居住施設・ビル等管理人', 4, 47),
  ('default', 2026, '42', 'その他のサービス職業従事者', 4, 48),
  ('default', 2026, '43-45', '自衛官・司法警察職員等', 4, 49),
  ('default', 2026, '46', '農業従事者', 4, 50),
  ('default', 2026, '47', '林業従事者', 4, 51),
  ('default', 2026, '48', '漁業従事者', 4, 52),
  ('default', 2026, '49-50', '生産設備制御・監視従事者', 4, 53),
  ('default', 2026, '51-52', '機械組立設備制御・監視従事者', 4, 54),
  ('default', 2026, '53', '製品製造・加工処理従事者', 4, 55),
  ('default', 2026, '54', '機械組立従事者', 4, 56),
  ('default', 2026, '55', '機械整備・修理従事者', 4, 57),
  ('default', 2026, '56-57', '製品検査従事者', 4, 58),
  ('default', 2026, '58', '機械検査従事者', 4, 59),
  ('default', 2026, '59', '生産関連・生産類似作業従事者', 4, 60),
  ('default', 2026, '60', '鉄道運転従事者', 4, 61),
  ('default', 2026, '61', '自動車運転従事者', 4, 62),
  ('default', 2026, '62', '船舶・航空機運転従事者', 4, 63),
  ('default', 2026, '63', 'その他の輸送従事者', 4, 64),
  ('default', 2026, '64', '定置・建設機械運転従事者', 4, 65),
  ('default', 2026, '65', '建設躯体工事従事者', 4, 66),
  ('default', 2026, '66', '建設従事者（建設躯体工事従事者を除く）', 4, 67),
  ('default', 2026, '67', '電気工事従事者', 4, 68),
  ('default', 2026, '68', '土木作業従事者', 4, 69),
  ('default', 2026, '69', '採掘従事者', 4, 70),
  ('default', 2026, '70', '運搬従事者', 4, 71),
  ('default', 2026, '71', '清掃従事者', 4, 72),
  ('default', 2026, '72', '包装従事者', 4, 73),
  ('default', 2026, '73', 'その他の運搬・清掃・包装等従事者', 4, 74),
  ('default', 2026, '99', '分類不能の職業', 4, 75),
  ('default', 2027, '01', '管理的公務員', 3, 1),
  ('default', 2027, '02', '法人・団体役員', 3, 2),
  ('default', 2027, '03', '法人・団体管理職員', 3, 3),
  ('default', 2027, '04', 'その他の管理的職業従事者', 3, 4),
  ('default', 2027, '05', '研究者', 3, 5),
  ('default', 2027, '06', '農林水産技術者', 3, 6),
  ('default', 2027, '07', '製造技術者（開発）', 3, 7),
  ('default', 2027, '08', '製造技術者（開発を除く）', 3, 8),
  ('default', 2027, '09', '建築・土木・測量技術者', 3, 9),
  ('default', 2027, '10', '情報処理・通信技術者', 3, 10),
  ('default', 2027, '11', 'その他の技術者', 3, 11),
  ('default', 2027, '12-1', '医師', 3, 12),
  ('default', 2027, '12-2', '薬剤師', 3, 13),
  ('default', 2027, '12-3', '歯科医師・獣医師', 3, 14),
  ('default', 2027, '13-1', '看護師', 3, 15),
  ('default', 2027, '13-2', '准看護師', 3, 16),
  ('default', 2027, '13-3', '保健師・助産師', 3, 17),
  ('default', 2027, '14-1', '診療放射線技師', 3, 18),
  ('default', 2027, '14-2', '臨床検査技師', 3, 19),
  ('default', 2027, '14-3', 'その他の医療技術者', 3, 20),
  ('default', 2027, '15', 'その他の保健医療従事者', 3, 21),
  ('default', 2027, '16', '社会福祉専門職業従事者', 3, 22),
  ('default', 2027, '17', '法務従事者', 3, 23),
  ('default', 2027, '18', '経営・金融・保険専門職業従事者', 3, 24),
  ('default', 2027, '19', '教員', 3, 25),
  ('default', 2027, '20', '宗教家', 3, 26),
  ('default', 2027, '21', '著述家・記者・編集者', 3, 27),
  ('default', 2027, '22', '美術家・デザイナー・写真家・映像撮影者', 3, 28),
  ('default', 2027, '23', '音楽家・舞台芸術家', 3, 29),
  ('default', 2027, '24', 'その他の専門的職業従事者', 3, 30),
  ('default', 2027, '25', '一般事務従事者', 3, 31),
  ('default', 2027, '26', '会計事務従事者', 3, 32),
  ('default', 2027, '27', '生産関連事務従事者', 3, 33),
  ('default', 2027, '28', '営業・販売事務従事者', 3, 34),
  ('default', 2027, '29', '外勤事務従事者', 3, 35),
  ('default', 2027, '30', '運輸・郵便事務従事者', 3, 36),
  ('default', 2027, '31', '事務用機器操作員', 3, 37),
  ('default', 2027, '32', '商品販売従事者', 4, 38),
  ('default', 2027, '33', '販売類似職業従事者', 4, 39),
  ('default', 2027, '34', '営業職業従事者', 4, 40),
  ('default', 2027, '35', '家庭生活支援サービス職業従事者', 4, 41),
  ('default', 2027, '36', '介護サービス職業従事者', 4, 42),
  ('default', 2027, '37', '保健医療サービス職業従事者', 4, 43),
  ('default', 2027, '38', '生活衛生サービス職業従事者', 4, 44),
  ('default', 2027, '39', '飲食物調理従事者', 4, 45),
  ('default', 2027, '40', '接客・給仕職業従事者', 4, 46),
  ('default', 2027, '41', '居住施設・ビル等管理人', 4, 47),
  ('default', 2027, '42', 'その他のサービス職業従事者', 4, 48),
  ('default', 2027, '43-45', '自衛官・司法警察職員等', 4, 49),
  ('default', 2027, '46', '農業従事者', 4, 50),
  ('default', 2027, '47', '林業従事者', 4, 51),
  ('default', 2027, '48', '漁業従事者', 4, 52),
  ('default', 2027, '49-50', '生産設備制御・監視従事者', 4, 53),
  ('default', 2027, '51-52', '機械組立設備制御・監視従事者', 4, 54),
  ('default', 2027, '53', '製品製造・加工処理従事者', 4, 55),
  ('default', 2027, '54', '機械組立従事者', 4, 56),
  ('default', 2027, '55', '機械整備・修理従事者', 4, 57),
  ('default', 2027, '56-57', '製品検査従事者', 4, 58),
  ('default', 2027, '58', '機械検査従事者', 4, 59),
  ('default', 2027, '59', '生産関連・生産類似作業従事者', 4, 60),
  ('default', 2027, '60', '鉄道運転従事者', 4, 61),
  ('default', 2027, '61', '自動車運転従事者', 4, 62),
  ('default', 2027, '62', '船舶・航空機運転従事者', 4, 63),
  ('default', 2027, '63', 'その他の輸送従事者', 4, 64),
  ('default', 2027, '64', '定置・建設機械運転従事者', 4, 65),
  ('default', 2027, '65', '建設躯体工事従事者', 4, 66),
  ('default', 2027, '66', '建設従事者（建設躯体工事従事者を除く）', 4, 67),
  ('default', 2027, '67', '電気工事従事者', 4, 68),
  ('default', 2027, '68', '土木作業従事者', 4, 69),
  ('default', 2027, '69', '採掘従事者', 4, 70),
  ('default', 2027, '70', '運搬従事者', 4, 71),
  ('default', 2027, '71', '清掃従事者', 4, 72),
  ('default', 2027, '72', '包装従事者', 4, 73),
  ('default', 2027, '73', 'その他の運搬・清掃・包装等従事者', 4, 74),
  ('default', 2027, '99', '分類不能の職業', 4, 75);

ALTER TABLE t_contract_compliance_profile
  ADD COLUMN business_classification_code VARCHAR(10)
    COMMENT '事業報告の業務の分類（日本標準職業分類の中分類の番号。空なら集計で不足として知らせる）',
  ADD INDEX idx_profile_business_classification (business_classification_code);

ALTER TABLE m_customer
  ADD COLUMN related_dispatch_client_flag TINYINT NOT NULL DEFAULT 0
    COMMENT '関係派遣先か（1=関係派遣先。様式第12号-2の割合に使う）';

CREATE TABLE m_dispatch_report_field_layout (
  id          BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '欄並びID',
  tenant_id   VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  form_year   INT NOT NULL COMMENT '様式の年度（提出する年）',
  report_kind VARCHAR(20) NOT NULL COMMENT '報告の種類（FORM11/FORM12/FORM12_2）',
  face_no     INT NOT NULL COMMENT '面の番号',
  field_key   VARCHAR(100) NOT NULL COMMENT '欄のキー（FACE_n は面の並び）',
  label       VARCHAR(300) NOT NULL COMMENT '欄の名前',
  sort_order  INT NOT NULL DEFAULT 0 COMMENT '並び順',
  version     INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at  DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at  DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_dispatch_report_field_layout (tenant_id, form_year, report_kind, field_key),
  INDEX idx_dispatch_report_field_layout (tenant_id, form_year, report_kind, sort_order),
  CONSTRAINT chk_dispatch_report_layout_kind CHECK (report_kind IN ('FORM11', 'FORM12', 'FORM12_2'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='事業報告書の面・欄の並び（様式年度別の設定表）';

INSERT INTO m_dispatch_report_field_layout
  (tenant_id, form_year, report_kind, face_no, field_key, label, sort_order) VALUES
  ('default', 2026, 'FORM11', 1, 'FACE_1', '第1面 事業所・報告対象期間', 100),
  ('default', 2026, 'FORM11', 2, 'FACE_2', '第2面 年度報告（人数・売上・派遣先・訓練・紹介予定・雇用安定措置）', 200),
  ('default', 2026, 'FORM11', 3, 'FACE_3', '第3面 業務別派遣料金・賃金', 300),
  ('default', 2026, 'FORM11', 4, 'FACE_4', '第4面 業務別派遣料金・賃金（続）', 400),
  ('default', 2026, 'FORM11', 5, 'FACE_5', '第5面 日雇派遣・情報提供', 500),
  ('default', 2026, 'FORM11', 6, 'FACE_6', '第6面 キャリアアップ措置', 600),
  ('default', 2026, 'FORM11', 7, 'FACE_7', '第7面 6月1日現在の状況', 700),
  ('default', 2026, 'FORM11', 8, 'FACE_8', '第8面 6月1日現在の状況（続）', 800),
  ('default', 2026, 'FORM11', 9, 'FACE_9', '第9面 6月1日現在の状況（日雇・登録者・保険）', 900),
  ('default', 2026, 'FORM12_2', 1, 'FACE_1', '様式第12号-2 関係派遣先派遣割合', 100),
  ('default', 2027, 'FORM11', 1, 'FACE_1', '第1面 事業所・報告対象期間', 100),
  ('default', 2027, 'FORM11', 2, 'FACE_2', '第2面 年度報告（人数・売上・派遣先・訓練・紹介予定・雇用安定措置）', 200),
  ('default', 2027, 'FORM11', 3, 'FACE_3', '第3面 業務別派遣料金・賃金', 300),
  ('default', 2027, 'FORM11', 4, 'FACE_4', '第4面 業務別派遣料金・賃金（続）', 400),
  ('default', 2027, 'FORM11', 5, 'FACE_5', '第5面 日雇派遣・情報提供', 500),
  ('default', 2027, 'FORM11', 6, 'FACE_6', '第6面 キャリアアップ措置', 600),
  ('default', 2027, 'FORM11', 7, 'FACE_7', '第7面 6月1日現在の状況', 700),
  ('default', 2027, 'FORM11', 8, 'FACE_8', '第8面 6月1日現在の状況（続）', 800),
  ('default', 2027, 'FORM11', 9, 'FACE_9', '第9面 6月1日現在の状況（日雇・登録者・保険）', 900),
  ('default', 2027, 'FORM12_2', 1, 'FACE_1', '様式第12号-2 関係派遣先派遣割合', 100);

CREATE TABLE t_dispatch_annual_report_draft (
  id                 BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '事業報告下書きID',
  tenant_id          VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  dispatch_office_id BIGINT NOT NULL COMMENT '派遣元事業所ID（m_dispatch_office.id）',
  fiscal_year        INT NOT NULL COMMENT '事業年度（年度の始まる年）',
  manual_json        TEXT COMMENT '手入力欄（JSON。紹介予定・海外・全労働者など）',
  adjustment_json    TEXT COMMENT '手修正（JSON。欄キー・値・理由。計算値と並べて残す）',
  version            INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at         DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag       TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_dispatch_annual_report_draft (tenant_id, dispatch_office_id, fiscal_year)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='事業報告書の手入力・手修正の下書き（#1028）';

CREATE TABLE t_dispatch_annual_report_snapshot (
  id                 BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '事業報告snapshotID',
  tenant_id          VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  dispatch_office_id BIGINT NOT NULL COMMENT '派遣元事業所ID（m_dispatch_office.id）',
  office_name        VARCHAR(200) NOT NULL COMMENT '確定時点の事業所名',
  fiscal_year        INT NOT NULL COMMENT '事業年度（年度の始まる年）',
  form_year          INT NOT NULL COMMENT '様式の版（提出する年）',
  version_no         INT NOT NULL COMMENT '版（事業所×事業年度の中で1から）',
  no_result_flag     TINYINT NOT NULL DEFAULT 0 COMMENT '労働者派遣事業の実績無か（1=実績無）',
  period_start_date  DATE NOT NULL COMMENT '報告対象期間の始め',
  period_end_date    DATE NOT NULL COMMENT '報告対象期間の終わり',
  june1_as_of_date   DATE NOT NULL COMMENT '6月1日現在の状況の日（土曜6/3・日曜6/2）',
  deadline_date      DATE NOT NULL COMMENT '様式第11号の提出期限（6/30。土曜7/2・日曜7/1）',
  cells_json         TEXT NOT NULL COMMENT '面・欄番号付きの数字（JSON。計算値・手修正・理由・元一覧件数を含む）',
  manual_json        TEXT COMMENT '確定時点の手入力欄（JSON）',
  adjustment_json    TEXT COMMENT '確定時点の手修正（JSON）',
  layout_json        TEXT COMMENT '確定時点の面・欄の並び（JSON）',
  source_hash        VARCHAR(64) NOT NULL COMMENT '確定に使った元データのhash（確定後の変更検知用）',
  confirmed_by       BIGINT COMMENT '確定したユーザーID',
  confirmed_by_name  VARCHAR(200) COMMENT '確定した人の名前（確定時点）',
  confirmed_at       DATETIME NOT NULL COMMENT '確定した日時',
  version            INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at         DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag       TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_dispatch_annual_report_snapshot_version
    (tenant_id, dispatch_office_id, fiscal_year, version_no),
  INDEX idx_dispatch_annual_report_snapshot_office (tenant_id, dispatch_office_id, fiscal_year)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='事業報告書の確定snapshot（#1028）';

CREATE TABLE t_dispatch_report_submission (
  id                 BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '提出記録ID',
  tenant_id          VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  dispatch_office_id BIGINT NOT NULL DEFAULT 0 COMMENT '派遣元事業所ID（0=事業主単位）',
  report_kind        VARCHAR(20) NOT NULL COMMENT '報告の種類（FORM11/FORM12/FORM12_2）',
  fiscal_year        INT NOT NULL COMMENT '事業年度（年度の始まる年）',
  deadline_date      DATE COMMENT '期限（記録時点）',
  submitted_date     DATE NOT NULL COMMENT '提出した日（人が入れる）',
  receipt_number     VARCHAR(100) NOT NULL COMMENT '受付番号（人が入れる）',
  submitted_by       BIGINT COMMENT '記録したユーザーID',
  submitted_by_name  VARCHAR(200) COMMENT '記録した人の名前（記録時点）',
  note               TEXT COMMENT '備考',
  version            INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at         DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag       TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_dispatch_report_submission
    (tenant_id, dispatch_office_id, report_kind, fiscal_year),
  INDEX idx_dispatch_report_submission_office (tenant_id, dispatch_office_id, fiscal_year),
  CONSTRAINT chk_dispatch_report_submission_kind
    CHECK (report_kind IN ('FORM11', 'FORM12', 'FORM12_2'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='年3報告の提出記録（提出済みは人が付ける。#1028）';
