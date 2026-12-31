package com.ses.mapper.gl;

import java.util.List;

/**
 * 調査用ZIPへ書く業務データ・マスタの表と列（AC-15 #1579）。列の見出しと説明は、ZIPの columns.csv にもそのまま出る。
 *
 * <p>どの表も tenant と法人で絞る。自動仕訳の規則と経費区分だけは、全法人共通の初期値
 * （legal_entity_id = 0）もその法人の仕訳に使われるため、共通の行も含めて出す（#1665）。業務データは、日付が範囲に入る行と、範囲の仕訳の元になった行の両方を出す
 * （前月分の入力などで仕訳の日付と業務の日付がずれても、仕訳から元の行をたどれるようにするため）。
 * 連絡先・評価・暗号化した口座番号のような、帳簿に要らない列は出さない。</p>
 */
public enum GlAuditExportDataset {

    ENTRY_SOURCE("journal/journal_links.csv", "仕訳と元の業務データのつながり。仕訳番号は会計期間ごとの連番なので、期番号と組にして journal.csv と突き合わせる",
            "t_gl_entry x INNER JOIN t_gl_period p ON p.id = x.period_id LEFT JOIN t_gl_entry o ON o.id = x.original_entry_id LEFT JOIN t_gl_period op ON op.id = o.period_id",
            "x.tenant_id = #{tenantId} AND x.legal_entity_id = #{legalEntityId} AND x.transaction_date BETWEEN #{dateFrom} AND #{dateTo}",
            c("p.period_number", "期番号", ""),
            c("x.entry_number", "仕訳番号", ""),
            c("x.transaction_date", "取引日", ""),
            c("x.entered_at", "入力時刻", ""),
            c("x.entry_type", "仕訳種別", ""),
            c("x.source_type", "元データの種類", "INVOICE=請求、INVOICE_PAYMENT=入金、INVOICE_RETURN=返還請求、BP_PAYMENT=BP支払、EXPENSE_REQUEST=経費など。空欄は手入力"),
            c("x.source_id", "元データID", "元データの種類が INVOICE・INVOICE_PAYMENT・INVOICE_RETURN なら invoices.csv、BP_PAYMENT なら bp_payments.csv、EXPENSE_REQUEST なら expenses.csv の ID"),
            c("x.source_event", "元データの出来事", "PAYMENT:数字 は invoice_payments.csv の ID"),
            c("op.period_number", "元仕訳の期番号", "取消・訂正の仕訳だけ"),
            c("o.entry_number", "元仕訳番号", "取消・訂正の仕訳だけ"),
            c("x.total_debit", "借方合計", ""),
            c("x.total_credit", "貸方合計", ""),
            c("x.reason", "理由", "")),

    ENTRY_ATTACHMENT("journal/journal_attachments.csv", "仕訳に付けた証憑ファイルの一覧（ファイル本体は本システムの画面から開く）",
            "t_gl_entry_attachment x INNER JOIN t_gl_entry e ON e.id = x.entry_id INNER JOIN t_gl_period p ON p.id = e.period_id",
            "x.tenant_id = #{tenantId} AND x.legal_entity_id = #{legalEntityId} AND e.transaction_date BETWEEN #{dateFrom} AND #{dateTo}",
            c("p.period_number", "期番号", ""),
            c("e.entry_number", "仕訳番号", ""),
            c("x.original_name", "ファイル名", ""),
            c("x.uploaded_by", "登録者ID", ""),
            c("x.uploaded_at", "登録日時", "")),

    INVOICE("business/invoices.csv", "請求書・返還請求書",
            "t_invoice x INNER JOIN m_customer c ON c.id = x.customer_id",
            "c.tenant_id = #{tenantId} AND x.legal_entity_id = #{legalEntityId} AND (x.issued_date BETWEEN #{dateFrom} AND #{dateTo} OR EXISTS (SELECT 1 FROM t_gl_entry g WHERE g.tenant_id = #{tenantId} AND g.legal_entity_id = #{legalEntityId} AND g.source_type IN ('INVOICE', 'INVOICE_PAYMENT', 'INVOICE_PAYMENT_TRANSFER', 'INVOICE_RETURN') AND g.source_id = x.id AND g.transaction_date BETWEEN #{dateFrom} AND #{dateTo}) OR EXISTS (SELECT 1 FROM t_invoice_payment ip WHERE ip.invoice_id = x.id AND ip.paid_date BETWEEN #{dateFrom} AND #{dateTo}))",
            c("x.id", "ID", ""),
            c("x.invoice_no", "請求書番号", ""),
            c("x.invoice_type", "種別", "NORMAL=請求書、RETURN=返還請求書"),
            c("x.original_invoice_id", "元の請求書ID", ""),
            c("x.customer_id", "顧客ID", ""),
            c("c.company_name", "顧客名", "出力した時点の名前。発行した時点の名前は仕訳帳の補助名"),
            c("x.billing_month", "請求月", ""),
            c("x.issued_date", "発行日", ""),
            c("x.sent_at", "送付日時", ""),
            c("x.due_date", "支払期限", ""),
            c("x.status", "状態", ""),
            c("x.subtotal", "税抜金額", ""),
            c("x.tax", "消費税", ""),
            c("x.total", "税込金額", ""),
            c("x.taxable_10", "10%対象", ""),
            c("x.tax_10", "10%消費税", ""),
            c("x.taxable_8", "8%対象", ""),
            c("x.tax_8", "8%消費税", ""),
            c("x.exempt_amount", "対象外・非課税合計", "対象外（不課税）＋非課税の合計。内訳は明細税区分 EXEMPT/NONTAX"),
            c("x.created_at", "作成日時", ""),
            c("x.deleted_flag", "削除の印", "1=削除")),

    INVOICE_ITEM("business/invoice_items.csv", "請求書の明細",
            "t_invoice_item x INNER JOIN t_invoice i ON i.id = x.invoice_id INNER JOIN m_customer c ON c.id = i.customer_id",
            "c.tenant_id = #{tenantId} AND i.legal_entity_id = #{legalEntityId} AND (i.issued_date BETWEEN #{dateFrom} AND #{dateTo} OR EXISTS (SELECT 1 FROM t_gl_entry g WHERE g.tenant_id = #{tenantId} AND g.legal_entity_id = #{legalEntityId} AND g.source_type IN ('INVOICE', 'INVOICE_PAYMENT', 'INVOICE_PAYMENT_TRANSFER', 'INVOICE_RETURN') AND g.source_id = i.id AND g.transaction_date BETWEEN #{dateFrom} AND #{dateTo}) OR EXISTS (SELECT 1 FROM t_invoice_payment ip WHERE ip.invoice_id = i.id AND ip.paid_date BETWEEN #{dateFrom} AND #{dateTo}))",
            c("x.id", "ID", ""),
            c("x.invoice_id", "請求書ID", ""),
            c("x.line_no", "行番号", ""),
            c("x.line_type", "行の種類", ""),
            c("x.item_name", "品名", ""),
            c("x.description", "内容", ""),
            c("x.quantity", "数量", ""),
            c("x.unit", "単位", ""),
            c("x.unit_price", "単価", ""),
            c("x.amount", "金額", ""),
            c("x.tax_category", "税区分", "10/8R/EXEMPT=対象外（不課税）/NONTAX=非課税"),
            c("x.work_period_from", "作業期間の始まり", ""),
            c("x.work_period_to", "作業期間の終わり", "")),

    INVOICE_PAYMENT("business/invoice_payments.csv", "請求の入金",
            "t_invoice_payment x INNER JOIN t_invoice i ON i.id = x.invoice_id INNER JOIN m_customer c ON c.id = i.customer_id",
            "c.tenant_id = #{tenantId} AND i.legal_entity_id = #{legalEntityId} AND (x.paid_date BETWEEN #{dateFrom} AND #{dateTo} OR EXISTS (SELECT 1 FROM t_gl_entry g WHERE g.tenant_id = #{tenantId} AND g.legal_entity_id = #{legalEntityId} AND g.source_type IN ('INVOICE_PAYMENT', 'INVOICE_PAYMENT_TRANSFER') AND g.source_id = i.id AND g.transaction_date BETWEEN #{dateFrom} AND #{dateTo}))",
            c("x.id", "ID", ""),
            c("x.invoice_id", "請求書ID", ""),
            c("i.invoice_no", "請求書番号", ""),
            c("x.paid_date", "入金日", ""),
            c("x.amount", "入金額", ""),
            c("x.fee", "振込手数料", ""),
            c("x.bank_account_id", "入金口座ID", ""),
            c("x.remarks", "備考", ""),
            c("x.created_by", "登録者ID", ""),
            c("x.created_at", "登録日時", ""),
            c("x.cancelled_flag", "取消の印", "1=取消"),
            c("x.cancelled_at", "取消日時", ""),
            c("x.cancelled_by", "取消した人のID", ""),
            c("x.cancel_reason", "取消の理由", "")),

    BP_PAYMENT("business/bp_payments.csv", "BP（外注先）への支払",
            "t_bp_payment x INNER JOIN t_work_record w ON w.id = x.work_record_id INNER JOIN t_contract k ON k.id = w.contract_id INNER JOIN m_customer c ON c.id = k.customer_id",
            "c.tenant_id = #{tenantId} AND k.legal_entity_id = #{legalEntityId} AND (x.service_end_date BETWEEN #{dateFrom} AND #{dateTo} OR x.paid_date BETWEEN #{dateFrom} AND #{dateTo} OR EXISTS (SELECT 1 FROM t_gl_entry g WHERE g.tenant_id = #{tenantId} AND g.legal_entity_id = #{legalEntityId} AND g.source_type IN ('BP_PAYMENT') AND g.source_id = x.id AND g.transaction_date BETWEEN #{dateFrom} AND #{dateTo}))",
            c("x.id", "ID", ""),
            c("x.bp_company_id", "BP会社ID", ""),
            c("x.payee_company_name", "支払先", ""),
            c("x.bp_company_name_snapshot", "支払先（登録した時点の名前）", ""),
            c("w.work_month", "対象月", ""),
            c("x.service_end_date", "役務の終わりの日", ""),
            c("x.amount", "税抜金額", ""),
            c("x.tax_rate", "税率", ""),
            c("x.tax_amount", "消費税", ""),
            c("x.tax_inclusive_amount", "税込金額", ""),
            c("x.invoice_reg_no_snapshot", "登録番号（登録した時点）", ""),
            c("x.deductible_ratio", "控除割合", ""),
            c("x.status", "状態", ""),
            c("x.paid_date", "支払日", ""),
            c("x.paid_bank_account_id", "支払口座ID", ""),
            c("x.bank_transfer_fee", "振込手数料", ""),
            c("x.created_at", "作成日時", ""),
            c("x.deleted_flag", "削除の印", "1=削除")),

    EXPENSE("business/expenses.csv", "経費精算",
            "t_expense_request x INNER JOIN t_engineer n ON n.id = x.engineer_id",
            "n.tenant_id = #{tenantId} AND n.legal_entity_id = #{legalEntityId} AND (x.expense_date BETWEEN #{dateFrom} AND #{dateTo} OR x.paid_date BETWEEN #{dateFrom} AND #{dateTo} OR EXISTS (SELECT 1 FROM t_gl_entry g WHERE g.tenant_id = #{tenantId} AND g.legal_entity_id = #{legalEntityId} AND g.source_type IN ('EXPENSE_REQUEST') AND g.source_id = x.id AND g.transaction_date BETWEEN #{dateFrom} AND #{dateTo}))",
            c("x.id", "ID", ""),
            c("x.expense_no", "経費番号", ""),
            c("x.expense_date", "使った日", ""),
            c("n.full_name", "申請者", ""),
            c("x.category", "区分", ""),
            c("x.amount", "金額（税込）", ""),
            c("x.tax_code", "税区分コード", ""),
            c("x.tax_amount", "消費税", ""),
            c("x.counterparty_name", "支払先", ""),
            c("x.invoice_reg_no", "登録番号", ""),
            c("x.ledger_only_reason", "帳簿だけで控除できる理由", ""),
            c("x.expense_account_code", "科目コード", ""),
            c("x.description", "内容", ""),
            c("x.receipt_document_id", "領収書の文書ID", ""),
            c("x.status", "状態", ""),
            c("x.paid_date", "精算日", ""),
            c("x.deleted_flag", "削除の印", "1=削除")),

    BANK_IMPORT("business/bank_statement_imports.csv", "銀行明細の取込",
            "t_bank_statement_import x",
            "x.tenant_id = #{tenantId} AND x.legal_entity_id = #{legalEntityId} AND EXISTS (SELECT 1 FROM t_bank_statement_line bl WHERE bl.import_id = x.id AND bl.tx_date BETWEEN #{dateFrom} AND #{dateTo})",
            c("x.id", "ID", ""),
            c("x.bank_account_id", "口座ID", ""),
            c("x.file_name", "ファイル名", ""),
            c("x.file_sha256", "ファイルのSHA-256", ""),
            c("x.period_from", "明細の始まり", ""),
            c("x.period_to", "明細の終わり", ""),
            c("x.opening_balance", "始めの残高", ""),
            c("x.closing_balance", "終わりの残高", ""),
            c("x.imported_line_count", "取り込んだ行数", ""),
            c("x.duplicate_line_count", "重複で飛ばした行数", ""),
            c("x.imported_by", "取り込んだ人のID", ""),
            c("x.imported_at", "取込日時", "")),

    BANK_LINE("business/bank_statement_lines.csv", "銀行明細の行",
            "t_bank_statement_line x",
            "x.tenant_id = #{tenantId} AND x.legal_entity_id = #{legalEntityId} AND x.tx_date BETWEEN #{dateFrom} AND #{dateTo}",
            c("x.id", "ID", ""),
            c("x.import_id", "取込ID", ""),
            c("x.bank_account_id", "口座ID", ""),
            c("x.line_no", "行番号", ""),
            c("x.tx_date", "取引日", ""),
            c("x.direction", "入出金", "DEPOSIT=入金、WITHDRAWAL=出金"),
            c("x.amount", "金額", ""),
            c("x.balance_after", "残高", ""),
            c("x.description", "摘要", ""),
            c("x.counterparty_name", "相手", ""),
            c("x.status", "状態", ""),
            c("x.exclude_reason", "対象外にした理由", "")),

    BANK_LINK("business/bank_statement_links.csv", "銀行明細と業務データのつながり",
            "t_bank_statement_line_link x INNER JOIN t_bank_statement_line b ON b.id = x.line_id",
            "x.tenant_id = #{tenantId} AND x.legal_entity_id = #{legalEntityId} AND b.tx_date BETWEEN #{dateFrom} AND #{dateTo}",
            c("x.id", "ID", ""),
            c("x.line_id", "明細ID", ""),
            c("x.link_type", "つながりの種類", ""),
            c("x.target_id", "相手のID", ""),
            c("x.amount", "金額", ""),
            c("x.fee_amount", "手数料", ""),
            c("x.created_by", "登録者ID", ""),
            c("x.created_at", "登録日時", "")),

    BANK_DEPOSIT("business/bank_deposits.csv", "入金の候補（消込の元）",
            "t_bank_deposit x",
            "x.tenant_id = #{tenantId} AND x.legal_entity_id = #{legalEntityId} AND x.deposit_date BETWEEN #{dateFrom} AND #{dateTo}",
            c("x.id", "ID", ""),
            c("x.source_type", "取得元", ""),
            c("x.bank_account_id", "口座ID", ""),
            c("x.deposit_date", "入金日", ""),
            c("x.amount", "金額", ""),
            c("x.payer_name", "振込人", ""),
            c("x.status", "状態", ""),
            c("x.matched_invoice_id", "消し込んだ請求書ID", ""),
            c("x.matched_payment_id", "消し込んだ入金ID", "")),

    DEPRECIATION("books/fixed_asset_depreciation.csv", "固定資産の償却",
            "t_fixed_asset_depreciation x INNER JOIN t_fixed_asset a ON a.id = x.fixed_asset_id INNER JOIN t_gl_period p ON p.id = x.period_id LEFT JOIN t_gl_entry e ON e.id = x.entry_id",
            "x.tenant_id = #{tenantId} AND x.legal_entity_id = #{legalEntityId} AND p.start_date <= #{dateTo} AND p.end_date >= #{dateFrom}",
            c("p.period_number", "期番号", ""),
            c("a.asset_code", "管理番号", ""),
            c("a.name", "資産名", ""),
            c("x.target_month_key", "対象月", ""),
            c("x.opening_book_value", "期首簿価", ""),
            c("x.depreciation_limit", "償却限度額", ""),
            c("x.depreciation_amount", "償却額", ""),
            c("x.closing_book_value", "期末簿価", ""),
            c("x.period_months", "期の月数", ""),
            c("x.used_months", "使った月数", ""),
            c("x.applied_rate", "償却率", ""),
            c("x.status", "状態", ""),
            c("e.entry_number", "仕訳番号", "")),

    ACCOUNT("masters/accounts.csv", "勘定科目",
            "m_gl_account x",
            "x.tenant_id = #{tenantId} AND x.legal_entity_id = #{legalEntityId}",
            c("x.code", "科目コード", ""),
            c("x.name", "科目名", ""),
            c("x.category", "区分", ""),
            c("x.display_section", "決算書の表示区分", ""),
            c("x.normal_balance", "残高の側", ""),
            c("x.subledger_type", "補助区分", ""),
            c("x.default_tax_code", "初期の税区分", ""),
            c("x.valid_from", "使い始め", ""),
            c("x.valid_to", "使い終わり", ""),
            c("x.enabled", "有効の印", "")),

    TAX_CODE("masters/tax_codes.csv", "税区分",
            "m_gl_tax_code x",
            "x.tenant_id = #{tenantId}",
            c("x.code", "税区分コード", ""),
            c("x.name", "税区分名", ""),
            c("x.tax_category", "区分", ""),
            c("x.tax_rate", "税率", ""),
            c("x.national_rate", "国税の率", ""),
            c("x.local_rate", "地方税の率", ""),
            c("x.deductible_ratio", "控除割合", ""),
            c("x.effective_from", "使い始め", ""),
            c("x.effective_to", "使い終わり", ""),
            c("x.enabled", "有効の印", "")),

    SETTING("masters/settings.csv", "会計の設定",
            "m_gl_setting x",
            "x.tenant_id = #{tenantId} AND x.legal_entity_id = #{legalEntityId}",
            c("x.effective_from", "適用の始まり", ""),
            c("x.bookkeeping_start_date", "記帳の始まり", ""),
            c("x.auto_posting_start_date", "自動仕訳の始まり", ""),
            c("x.tax_accounting_method", "消費税の経理方式", ""),
            c("x.tax_payer_type", "課税の種類", ""),
            c("x.tax_calculation_method", "消費税の計算方法", ""),
            c("x.tax_rounding_mode", "消費税の端数処理", ""),
            c("x.depreciation_posting_frequency", "償却の計上の単位", ""),
            c("x.normal_business_cycle_months", "業務処理の通常の期間（月）", ""),
            c("x.normal_business_cycle_days", "その後の入力の日数", ""),
            c("x.updated_at", "更新日時", "")),

    PERIOD("masters/periods.csv", "会計期間",
            "t_gl_period x",
            "x.tenant_id = #{tenantId} AND x.legal_entity_id = #{legalEntityId}",
            c("x.period_number", "期番号", ""),
            c("x.name", "期の名前", ""),
            c("x.start_date", "始まり", ""),
            c("x.end_date", "終わり", ""),
            c("x.status", "状態", ""),
            c("x.finalized_at", "確定日時", ""),
            c("x.finalized_by", "確定した人のID", ""),
            c("x.tax_filed_date", "申告日", "")),

    PERIOD_EVENT("masters/period_events.csv", "締め・再開・確定の記録",
            "t_gl_period_event x INNER JOIN t_gl_period p ON p.id = x.period_id",
            "x.tenant_id = #{tenantId} AND x.legal_entity_id = #{legalEntityId}",
            c("p.period_number", "期番号", ""),
            c("x.work_month", "対象月", ""),
            c("x.event_type", "出来事", ""),
            c("x.from_status", "前の状態", ""),
            c("x.to_status", "後の状態", ""),
            c("x.actor_name", "操作した人", ""),
            c("x.event_at", "日時", ""),
            c("x.reason", "理由", "")),

    POSTING_RULE("masters/posting_rules.csv", "自動仕訳の規則（全法人共通の初期値を含む）",
            "m_gl_posting_rule x",
            "x.tenant_id = #{tenantId} AND x.legal_entity_id IN (0, #{legalEntityId})",
            c("x.rule_code", "規則コード", ""),
            c("x.legal_entity_id", "法人ID", "0=全法人共通の初期値。同じ規則コードが両方にあるときは、この法人の行が優先される"),
            c("x.event_type", "出来事", ""),
            c("x.name", "名前", ""),
            c("x.debit_account_code", "借方科目", ""),
            c("x.credit_account_code", "貸方科目", ""),
            c("x.tax_code", "税区分コード", ""),
            c("x.date_basis", "日付の決め方", ""),
            c("x.enabled", "有効の印", "")),

    EXPENSE_CATEGORY("masters/expense_categories.csv", "経費区分と科目の対応（全法人共通の初期値を含む）",
            "m_gl_expense_category x",
            "x.tenant_id = #{tenantId} AND x.legal_entity_id IN (0, #{legalEntityId})",
            c("x.category_code", "区分コード", ""),
            c("x.legal_entity_id", "法人ID", "0=全法人共通の初期値。同じ区分コードが両方にあるときは、この法人の行が優先される"),
            c("x.name", "区分名", ""),
            c("x.account_code", "科目コード", ""),
            c("x.default_tax_code", "初期の税区分", ""),
            c("x.enabled", "有効の印", "")),

    CUSTOMER("masters/customers.csv", "顧客",
            "m_customer x",
            "x.tenant_id = #{tenantId} AND x.legal_entity_id = #{legalEntityId}",
            c("x.id", "顧客ID", ""),
            c("x.company_name", "名称", ""),
            c("x.address", "住所", ""),
            c("x.payment_closing_day", "締め日", ""),
            c("x.payment_month_offset", "支払月", ""),
            c("x.payment_day", "支払日", ""),
            c("x.deleted_flag", "削除の印", "1=削除")),

    BP_COMPANY("masters/bp_companies.csv", "BP会社（この法人の支払があるもの）",
            "m_bp_company x",
            "EXISTS (SELECT 1 FROM t_bp_payment bp INNER JOIN t_work_record w ON w.id = bp.work_record_id INNER JOIN t_contract k ON k.id = w.contract_id INNER JOIN m_customer c ON c.id = k.customer_id WHERE bp.bp_company_id = x.id AND k.legal_entity_id = #{legalEntityId} AND c.tenant_id = #{tenantId})",
            c("x.id", "BP会社ID", ""),
            c("x.legal_name", "名称", ""),
            c("x.entity_type", "区分", ""),
            c("x.address", "住所", ""),
            c("x.corporate_number", "法人番号", ""),
            c("x.invoice_registration_number", "登録番号", ""),
            c("x.invoice_reg_date", "登録日", ""),
            c("x.invoice_cancel_date", "取消日", ""),
            c("x.status", "状態", ""),
            c("x.deleted_flag", "削除の印", "1=削除")),

    BP_BANK_ACCOUNT("masters/bp_bank_accounts.csv", "BP会社の口座（番号は下の桁だけ）",
            "t_bp_bank_account x",
            "EXISTS (SELECT 1 FROM t_bp_payment bp INNER JOIN t_work_record w ON w.id = bp.work_record_id INNER JOIN t_contract k ON k.id = w.contract_id INNER JOIN m_customer c ON c.id = k.customer_id WHERE bp.bp_company_id = x.bp_company_id AND k.legal_entity_id = #{legalEntityId} AND c.tenant_id = #{tenantId})",
            c("x.id", "ID", ""),
            c("x.bp_company_id", "BP会社ID", ""),
            c("x.bank_name", "銀行", ""),
            c("x.branch_name", "支店", ""),
            c("x.account_type", "種別", ""),
            c("x.masked_label", "口座番号（一部）", ""),
            c("x.account_holder", "名義", ""),
            c("x.valid_from", "使い始め", ""),
            c("x.valid_to", "使い終わり", ""),
            c("x.approval_status", "承認の状態", "")),

    ISSUER_PROFILE("masters/issuer_profiles.csv", "自社（請求書の発行元）",
            "t_issuer_profile x",
            "x.legal_entity_id = #{legalEntityId}",
            c("x.id", "ID", ""),
            c("x.legal_name", "名称", ""),
            c("x.postal_code", "郵便番号", ""),
            c("x.address_line1", "住所1", ""),
            c("x.address_line2", "住所2", ""),
            c("x.registration_number", "登録番号", ""),
            c("x.effective_from", "適用の始まり", ""),
            c("x.effective_to", "適用の終わり", ""),
            c("x.deleted_flag", "削除の印", "1=削除")),

    ISSUER_BANK_ACCOUNT("masters/issuer_bank_accounts.csv", "自社の口座",
            "t_issuer_bank_account x",
            "x.legal_entity_id = #{legalEntityId}",
            c("x.id", "口座ID", ""),
            c("x.bank_name", "銀行", ""),
            c("x.branch_name", "支店", ""),
            c("x.branch_number", "支店番号", ""),
            c("x.account_type", "種別", ""),
            c("x.account_number", "口座番号", ""),
            c("x.account_holder_kana", "名義", ""),
            c("x.deposit_source", "入金の取得元", ""),
            c("x.deleted_flag", "削除の印", "1=削除")),

    MASTER_HISTORY("masters/master_history.csv", "マスタの変更前後（全ての期間）",
            "m_gl_master_history x",
            "x.tenant_id = #{tenantId} AND (x.legal_entity_id = #{legalEntityId} OR x.legal_entity_id IS NULL)",
            c("x.id", "ID", ""),
            c("x.master_type", "対象", "SETTING=設定、PERIOD=会計期間、ACCOUNT=科目、TAX_CODE=税区分、CUSTOMER=顧客、BP_COMPANY=BP会社、LEGAL_ENTITY=自社、ISSUER_BANK_ACCOUNT=自社の口座、BP_BANK_ACCOUNT=BPの口座、FIXED_ASSET=固定資産"),
            c("x.master_id", "対象のID", ""),
            c("x.operation", "操作", ""),
            c("x.before_json", "変更前", ""),
            c("x.after_json", "変更後", ""),
            c("x.changed_by_name", "変更した人", ""),
            c("x.changed_at", "変更日時", ""),
            c("x.reason", "理由", ""));

    private final String fileName;
    private final String title;
    private final String from;
    private final String where;
    private final List<Column> columns;

    GlAuditExportDataset(String fileName, String title, String from, String where, Column... columns) {
        this.fileName = fileName;
        this.title = title;
        this.from = from;
        this.where = where;
        this.columns = List.of(columns);
    }

    public String fileName() {
        return fileName;
    }

    public String title() {
        return title;
    }

    String from() {
        return from;
    }

    String where() {
        return where;
    }

    public List<Column> columns() {
        return columns;
    }

    /** SELECTの式・CSVの見出し・説明（見出しだけで分かる列は空）。 */
    public record Column(String expression, String header, String description) {

        /** 結果のkey。結合した表の同じ名前の列とぶつからないよう、表の別名を付ける。 */
        public String alias() {
            return "c_" + expression.replace('.', '_');
        }
    }

    private static Column c(String expression, String header, String description) {
        return new Column(expression, header, description);
    }
}
