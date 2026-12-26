package com.ses.service.security;

import com.ses.entity.Quotation;

import java.util.Set;

/**
 * 見積を見てよいかの規則。見積の画面と、文書台帳の見積書（一覧・詳細・ダウンロード）が同じものを使う（#1507）。
 */
public final class QuotationScope {

    private QuotationScope() {
    }

    /** 顧客が範囲内、または要員が範囲内なら見てよい。範囲の制限が無い利用者は全件。 */
    public static boolean isVisible(DataScopeService dataScopeService, Quotation quotation) {
        if (quotation == null) {
            return false;
        }
        return !dataScopeService.isScoped()
                || contains(dataScopeService.allowedCustomerIds(), quotation.getCustomerId())
                || contains(dataScopeService.allowedEngineerIds(), quotation.getEngineerId());
    }

    private static boolean contains(Set<Long> allowed, Long id) {
        return id != null && allowed != null && allowed.contains(id);
    }
}
