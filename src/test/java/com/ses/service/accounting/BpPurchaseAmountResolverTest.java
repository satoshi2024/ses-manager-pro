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
    void 請求書税額の転記行だけ未確認を検出する() {
        // PR #1607 中2: 税抜額変更で未確認に戻った転記行は古い税額を持つ
        BpPayment invoiceTax = bp("300000");
        invoiceTax.setTaxRate(new BigDecimal("0.1000"));
        invoiceTax.setTaxAmount(new BigDecimal("50000"));
        invoiceTax.setTaxInclusiveAmount(new BigDecimal("550000"));
        invoiceTax.setTaxAmountFromInvoice(1);
        invoiceTax.setTaxConfirmedFlag(0);
        assertThat(BpPurchaseAmountResolver.isInvoiceTaxUnconfirmed(invoiceTax)).isTrue();

        // 確認し直した転記行は対象外
        invoiceTax.setTaxConfirmedFlag(1);
        assertThat(BpPurchaseAmountResolver.isInvoiceTaxUnconfirmed(invoiceTax)).isFalse();

        // 転記でない未確認行は税込列が古ければ計算し直すため対象外
        invoiceTax.setTaxAmountFromInvoice(0);
        invoiceTax.setTaxConfirmedFlag(0);
        assertThat(BpPurchaseAmountResolver.isInvoiceTaxUnconfirmed(invoiceTax)).isFalse();

        // 税列が無い行（会計帳簿OFF・旧データ）は税率から計算するため対象外
        BpPayment noTaxColumns = bp("500000");
        noTaxColumns.setTaxAmountFromInvoice(1);
        noTaxColumns.setTaxConfirmedFlag(0);
        assertThat(BpPurchaseAmountResolver.isInvoiceTaxUnconfirmed(noTaxColumns)).isFalse();
        assertThat(BpPurchaseAmountResolver.isInvoiceTaxUnconfirmed(null)).isFalse();
    }

    @Test
    void 税率と税額の明らかな矛盾だけを検出する() {
        // PR #1607 中3: 税率10%・税額0円
        assertThat(BpPurchaseAmountResolver.hasTaxRateAmountContradiction(
                new BigDecimal("500000"), new BigDecimal("0.1000"), BigDecimal.ZERO)).isTrue();
        // 税率0%なのに税額がある／負数
        assertThat(BpPurchaseAmountResolver.hasTaxRateAmountContradiction(
                new BigDecimal("500000"), BigDecimal.ZERO, new BigDecimal("50000"))).isTrue();
        assertThat(BpPurchaseAmountResolver.hasTaxRateAmountContradiction(
                new BigDecimal("500000"), new BigDecimal("0.1000"), new BigDecimal("-1"))).isTrue();
        // 非課税（税率0%・税額0円）と経過措置（税額は全額）は矛盾ではない
        assertThat(BpPurchaseAmountResolver.hasTaxRateAmountContradiction(
                new BigDecimal("500000"), BigDecimal.ZERO, BigDecimal.ZERO)).isFalse();
        assertThat(BpPurchaseAmountResolver.hasTaxRateAmountContradiction(
                new BigDecimal("500000"), new BigDecimal("0.1000"), new BigDecimal("50000"))).isFalse();
        // 端数で税額0円になる少額（税抜9円×10%<1円）は矛盾ではないが、10円は1円になる
        assertThat(BpPurchaseAmountResolver.hasTaxRateAmountContradiction(
                new BigDecimal("9"), new BigDecimal("0.1000"), BigDecimal.ZERO)).isFalse();
        assertThat(BpPurchaseAmountResolver.hasTaxRateAmountContradiction(
                new BigDecimal("10"), new BigDecimal("0.1000"), BigDecimal.ZERO)).isTrue();
        // 転記税額が税抜額×税率と多少ずれるのは正当なため、差では判定しない
        assertThat(BpPurchaseAmountResolver.hasTaxRateAmountContradiction(
                new BigDecimal("510000"), new BigDecimal("0.1000"), new BigDecimal("50000"))).isFalse();
        // 金額が無い・0円以下の行は金額側のガードが扱う
        assertThat(BpPurchaseAmountResolver.hasTaxRateAmountContradiction(
                null, new BigDecimal("0.1000"), BigDecimal.ZERO)).isFalse();
        assertThat(BpPurchaseAmountResolver.hasTaxRateAmountContradiction(
                BigDecimal.ZERO, new BigDecimal("0.1000"), BigDecimal.ZERO)).isFalse();
    }

    @Test
    void 金額が無い行は税込も無い() {
        var amounts = resolver("0.10", "DOWN").resolve(bp(null));
        assertThat(amounts.taxExclusiveAmount()).isNull();
        assertThat(amounts.taxAmount()).isNull();
        assertThat(amounts.taxInclusiveAmount()).isNull();
    }
}
