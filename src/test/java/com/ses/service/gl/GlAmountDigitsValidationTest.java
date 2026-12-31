package com.ses.service.gl;

import com.ses.dto.gl.GlAutoPostingDtos.BpPaymentTaxUpdateRequest;
import com.ses.dto.gl.GlAutoPostingDtos.ExpenseAccountingConfirmRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchInvoiceRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchPaymentsRequest;
import com.ses.dto.gl.GlFixedAssetDtos.DeferralSaveRequest;
import com.ses.dto.gl.GlFixedAssetDtos.DisposalRequest;
import com.ses.dto.gl.GlFixedAssetDtos.FixedAssetSaveRequest;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.dto.gl.GlYearEndDtos.AccrualDraftRequest;
import com.ses.dto.gl.GlYearEndDtos.DividendDraftRequest;
import com.ses.dto.gl.GlYearEndDtos.IncomeTaxDraftRequest;
import com.ses.dto.gl.GlYearEndDtos.TaxSettlementDraftRequest;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1677 会計の金額入力は DECIMAL(18,0) の18桁が上限。19桁はどの入口でも
 * 入力エラー（400）になり、DB例外（500）にならないことを確認する。
 */
class GlAmountDigitsValidationTest {

    private static final BigDecimal TOO_LARGE = new BigDecimal("9999999999999999999");
    private static final BigDecimal MAX = new BigDecimal("999999999999999999");
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private boolean hasTooLargeViolation(Object bean) {
        return validator.validate(bean).stream()
                .anyMatch(v -> v.getMessage().contains("amountTooLarge")
                        || v.getMessage().contains("numberTooLarge"));
    }

    @Test
    void 仕訳明細の金額と税額は18桁まで() {
        LineRequest line = new LineRequest();
        line.setSide("DEBIT");
        line.setAccountId(1L);
        line.setAmount(MAX);
        assertThat(hasTooLargeViolation(line)).isFalse();
        line.setAmount(TOO_LARGE);
        assertThat(hasTooLargeViolation(line)).isTrue();
        line.setAmount(BigDecimal.ONE);
        line.setTaxAmount(TOO_LARGE);
        assertThat(hasTooLargeViolation(line)).isTrue();
        line.setTaxAmount(null);
        line.setQuantity(new BigDecimal("999999999999.99"));
        assertThat(hasTooLargeViolation(line)).isFalse();
        line.setQuantity(new BigDecimal("9999999999999.99"));
        assertThat(hasTooLargeViolation(line)).isTrue();
    }

    @Test
    void 他の金額入口も19桁を断る() {
        BpPaymentTaxUpdateRequest bp = new BpPaymentTaxUpdateRequest();
        bp.setTaxAmount(TOO_LARGE);
        assertThat(hasTooLargeViolation(bp)).isTrue();
        bp.setTaxAmount(null);
        bp.setBankTransferFee(TOO_LARGE);
        assertThat(hasTooLargeViolation(bp)).isTrue();

        ExpenseAccountingConfirmRequest expense = new ExpenseAccountingConfirmRequest();
        expense.setTaxAmount(TOO_LARGE);
        assertThat(hasTooLargeViolation(expense)).isTrue();

        MatchInvoiceRequest matchInvoice = new MatchInvoiceRequest();
        matchInvoice.setInvoiceId(1L);
        matchInvoice.setFee(TOO_LARGE);
        assertThat(hasTooLargeViolation(matchInvoice)).isTrue();

        MatchPaymentsRequest matchPayments = new MatchPaymentsRequest();
        matchPayments.setFeeAmount(TOO_LARGE);
        assertThat(hasTooLargeViolation(matchPayments)).isTrue();

        FixedAssetSaveRequest asset = new FixedAssetSaveRequest();
        asset.setAcquisitionCost(TOO_LARGE);
        assertThat(hasTooLargeViolation(asset)).isTrue();
        asset.setAcquisitionCost(BigDecimal.ONE);
        asset.setResidualValue(TOO_LARGE);
        assertThat(hasTooLargeViolation(asset)).isTrue();

        DisposalRequest disposal = new DisposalRequest();
        disposal.setDisposalType("SALE");
        disposal.setDisposalDate(LocalDate.of(2026, 4, 1));
        disposal.setSalePriceExclTax(TOO_LARGE);
        assertThat(hasTooLargeViolation(disposal)).isTrue();

        DeferralSaveRequest deferral = new DeferralSaveRequest();
        deferral.setTotalAmount(TOO_LARGE);
        assertThat(hasTooLargeViolation(deferral)).isTrue();

        AccrualDraftRequest accrual = new AccrualDraftRequest();
        accrual.setAmount(TOO_LARGE);
        assertThat(hasTooLargeViolation(accrual)).isTrue();

        TaxSettlementDraftRequest taxSettlement = new TaxSettlementDraftRequest();
        taxSettlement.setOverridePayableAmount(TOO_LARGE);
        assertThat(hasTooLargeViolation(taxSettlement)).isTrue();

        IncomeTaxDraftRequest incomeTax = new IncomeTaxDraftRequest();
        incomeTax.setTaxAmount(TOO_LARGE);
        assertThat(hasTooLargeViolation(incomeTax)).isTrue();

        DividendDraftRequest dividend = new DividendDraftRequest();
        dividend.setAmount(TOO_LARGE);
        assertThat(hasTooLargeViolation(dividend)).isTrue();
    }
}
