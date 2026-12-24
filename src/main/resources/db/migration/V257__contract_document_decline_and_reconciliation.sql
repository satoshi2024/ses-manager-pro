-- #1181/#1182: 電子契約の却下理由・取消区分と、結果不明の手動照合結果を保存する。
-- decline_comment は CloudSign documentModel.decline_comment（最大1000文字）。
-- cancel_kind は DECLINED（却下理由あり）/ CANCELED_OR_DECLINED_NO_COMMENT（理由の登録なし）。
-- reconciliation_resolution は結果不明をどう解消したか（ATTACHED_EXTERNAL_ID / CONFIRMED_ABSENT_RESEND）。
ALTER TABLE t_contract_document
  ADD COLUMN decline_comment VARCHAR(1000) NULL COMMENT 'CloudSign却下理由(decline_comment)',
  ADD COLUMN cancel_kind VARCHAR(40) NULL COMMENT '取消・却下の区分(DECLINED/CANCELED_OR_DECLINED_NO_COMMENT)',
  ADD COLUMN reconciliation_resolution VARCHAR(40) NULL COMMENT '結果不明の解消方法',
  ADD COLUMN reconciled_at DATETIME NULL COMMENT '結果不明を手動照合で解消した日時';
