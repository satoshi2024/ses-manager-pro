package com.ses.service.accounting;

import com.ses.entity.BpPayment;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #1565 BP支払の税抜・消費税・税込の解決。
 * 税列が無い旧データでも税込を出し、保存済みの税額へ二重に税を足さない。
 */
class BpPurchaseAmountResolverTest {

    private BpPurchaseAmountResolver resolver(String taxRate, String roundingMode) {
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getDecimal(eq("billing.tax-rate"), any()))
                .thenReturn(taxRate == null ? null : new BigDecimal(taxRate));
        when(config.getString(eq("billing.tax-rounding-mode"), any())).thenReturn(roundingMode);
        return new BpPurchaseAmountResolver(config);
    }

    private BpPayment bp(String amount) {
        BpPayment bp = new BpPayment();
        bp.setAmount(amount == null ? null : new BigDecimal(amount));
        return bp;
    }

    @Test
    void 税列が無い旧データは10パーセントを足して税込にする() {
        var amounts = resolver("0.10", "DOWN").resolve(bp("500000"));
        assertThat(amounts.taxExclusiveAmount()).isEqualByComparingTo("500000");
        assertThat(amounts.taxAmount()).isEqualByComparingTo("50000");
        assertThat(amounts.taxInclusiveAmount()).isEqualByComparingTo("550000");
        assertThat(amounts.source()).isEqualTo(BpPurchaseAmountResolver.Source.COMPUTED);
    }

    @Test
    void 非課税は税額0で税込が税抜と一致する() {
        BpPayment bp = bp("500000");
        bp.setTaxRate(BigDecimal.ZERO);
        var amounts = resolver("0.10", "DOWN").resolve(bp);
        assertThat(amounts.taxAmount()).isEqualByComparingTo("0");
        assertThat(amounts.taxInclusiveAmount()).isEqualByComparingTo("500000");
    }

    @Test
    void 端数は請求と同じ設定で1回だけ処理する() {
        // 税抜123,455円 × 10% = 12,345.5円（端数の例）
        assertThat(resolver("0.10", "DOWN").resolve(bp("123455")).taxAmount())
                .isEqualByComparingTo("12345");
        assertThat(resolver("0.10", "DOWN").resolve(bp("123455")).taxInclusiveAmount())
                .isEqualByComparingTo("135800");
        assertThat(resolver("0.10", "HALF_UP").resolve(bp("123455")).taxAmount())
                .isEqualByComparingTo("12346");
        assertThat(resolver("0.10", "HALF_UP").resolve(bp("123455")).taxInclusiveAmount())
                .isEqualByComparingTo("135801");
        assertThat(resolver("0.10", "UP").resolve(bp("123455")).taxAmount())
                .isEqualByComparingTo("12346");
    }

    @Test
    void 保存済みの税込額はそのまま使い二重に税を足さない() {
        BpPayment bp = bp("500000");
        bp.setTaxRate(new BigDecimal("0.1000"));
        bp.setTaxAmount(new BigDecimal("50000"));
        bp.setTaxInclusiveAmount(new BigDecimal("550000"));
        var amounts = resolver("0.10", "DOWN").resolve(bp);
        assertThat(amounts.taxAmount()).isEqualByComparingTo("50000");
        assertThat(amounts.taxInclusiveAmount()).isEqualByComparingTo("550000");
        assertThat(amounts.source()).isEqualTo(BpPurchaseAmountResolver.Source.STORED);
    }

    @Test
    void 税込列だけある場合は税額を差額で出す() {
        BpPayment bp = bp("500000");
        bp.setTaxInclusiveAmount(new BigDecimal("550000"));
        var amounts = resolver("0.10", "DOWN").resolve(bp);
        assertThat(amounts.taxAmount()).isEqualByComparingTo("50000");
        assertThat(amounts.taxInclusiveAmount()).isEqualByComparingTo("550000");
        assertThat(amounts.source()).isEqualTo(BpPurchaseAmountResolver.Source.STORED);
    }

    @Test
    void 税額列だけある場合は税抜へ足して税込にする() {
        BpPayment bp = bp("500000");
        bp.setTaxAmount(new BigDecimal("50000"));
        var amounts = resolver("0.10", "DOWN").resolve(bp);
        assertThat(amounts.taxInclusiveAmount()).isEqualByComparingTo("550000");
        assertThat(amounts.source()).isEqualTo(BpPurchaseAmountResolver.Source.STORED_TAX);
    }

    @Test
    void 請求書の税額を採用した行は税額を直し直さない() {
        // 税抜額が後から変わっても、相手請求書に書かれた税額を使う
        BpPayment bp = bp("510000");
        bp.setTaxAmount(new BigDecimal("50000"));
        bp.setTaxInclusiveAmount(new BigDecimal("550000"));
        bp.setTaxAmountFromInvoice(1);
        var amounts = resolver("0.10", "DOWN").resolve(bp);
        assertThat(amounts.taxAmount()).isEqualByComparingTo("50000");
        assertThat(amounts.taxInclusiveAmount()).isEqualByComparingTo("560000");
        assertThat(amounts.source()).isEqualTo(BpPurchaseAmountResolver.Source.INVOICE_TAX);
    }

    @Test
    void 税抜額の変更に追随していない税込列は計算し直す() {
        // 税抜500,000→510,000へ変わったのに税列が古いままの行。
        // 古い税込550,000を送ると買掛金が10,000円少なくなる。
        BpPayment bp = bp("510000");
        bp.setTaxRate(new BigDecimal("0.1000"));
        bp.setTaxAmount(new BigDecimal("50000"));
        bp.setTaxInclusiveAmount(new BigDecimal("550000"));
        var amounts = resolver("0.10", "DOWN").resolve(bp);
        assertThat(amounts.taxAmount()).isEqualByComparingTo("51000");
        assertThat(amounts.taxInclusiveAmount()).isEqualByComparingTo("561000");
        assertThat(amounts.source()).isEqualTo(BpPurchaseAmountResolver.Source.RECOMPUTED_STALE);
    }

    @Test
    void 行の税率が設定より優先される() {
        BpPayment bp = bp("500000");
        bp.setTaxRate(new BigDecimal("0.0800"));
        var amounts = resolver("0.10", "DOWN").resolve(bp);
        assertThat(amounts.taxAmount()).isEqualByComparingTo("40000");
        assertThat(amounts.taxInclusiveAmount()).isEqualByComparingTo("540000");
    }

    @Test
    void 設定が読めない場合は10パーセント切捨てに倒す() {
        var amounts = new BpPurchaseAmountResolver(null).resolve(bp("500000"));
        assertThat(amounts.taxInclusiveAmount()).isEqualByComparingTo("550000");
    }

    @Test
    void 金額が無い行は税込も無い() {
        var amounts = resolver("0.10", "DOWN").resolve(bp(null));
        assertThat(amounts.taxExclusiveAmount()).isNull();
        assertThat(amounts.taxAmount()).isNull();
        assertThat(amounts.taxInclusiveAmount()).isNull();
    }
}
