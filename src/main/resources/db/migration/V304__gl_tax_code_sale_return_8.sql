-- ============================================================
-- V304: 売上返還 8%（軽減）の税区分（GL-R24 #1646）
--   これまで 8% の売上返還は課税売上（SALE_8_REDUCED）の借方で計上していたため、集計の純額は合うが、
--   消費税の集計表の「返還等対価」に 8% 分が出なかった。10% の返還（SALE_RETURN_10）と同じ形で足す。
--   既に計上した仕訳は追記専用なので変えない。
-- ============================================================

INSERT INTO m_gl_tax_code
    (tenant_id, code, name, tax_category, tax_rate, national_rate, local_rate, deductible_ratio, requires_invoice_reg, effective_from, effective_to, sort_order, enabled)
SELECT src.tenant_id, 'SALE_RETURN_8', '売上返還 8%（軽減）', 'SALES_REFUND', 0.0800, 0.0624, 0.0176, 1.0000, 0,
       src.effective_from, src.effective_to, 35, src.enabled
FROM m_gl_tax_code src
WHERE src.code = 'SALE_RETURN_10'
  AND NOT EXISTS (SELECT 1 FROM (SELECT tenant_id FROM m_gl_tax_code WHERE code = 'SALE_RETURN_8') x
                  WHERE x.tenant_id = src.tenant_id);
