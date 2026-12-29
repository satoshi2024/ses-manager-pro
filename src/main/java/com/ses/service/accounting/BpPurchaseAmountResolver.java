package com.ses.service.accounting;

import com.ses.dto.invoice.BpPaymentListDto;
import com.ses.entity.BpPayment;
import com.ses.service.SystemConfigService;
import com.ses.service.billing.SettlementCalculator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * BP支払の税抜・消費税・税込金額を1か所で解決する（#1565）。
 *
 * <p>{@code t_bp_payment.amount} は契約原価から計算した税抜の精算額である。
 * freee の取引明細 {@code amount} は税込指定のため、送信・プレビュー・支払同期・
 * 月次照合・会計CSV・資金繰り予測はすべてこの解決結果の税込額を使う。
 * 画面や経路ごとに税を足し直すと、端数や旧データの扱いがずれて
 * 正しい取引が金額不一致になる。</p>
 *
 * <p>税額列（V287: {@code tax_amount} / {@code tax_inclusive_amount}）は
 * 会計帳簿スイッチON時に作られた行と、税確認で直した行にだけ入る。
 * スイッチOFFの環境と古い行では NULL のため、次の順で解決する。</p>
 * <ol>
 *   <li>税込列があり、税額列と矛盾しない（税額列が無い、または
 *       税抜＋税額＝税込）場合は保存値をそのまま使う。税を足し直さない。
 *       税額列が無い行は古さを見分けられないが、税列の書き込み側は
 *       税額と税込を必ず一緒に書くため、税込だけ残る行は想定しない。
 *       税抜額の変更経路は税確認を未確認に戻すので、再確認で直る。</li>
 *   <li>相手請求書の税額を採用した行（{@code tax_amount_from_invoice=1}）は、
 *       税抜額が後から変わっても請求書の税額を使い、税込＝税抜＋その税額とする。</li>
 *   <li>税込列だけが税抜＋税額と食い違う行は、税抜額の変更に税列が追随していない
 *       古い値とみなし、税額を計算し直す（古い税込額を送らない）。</li>
 *   <li>税込列が無く税額列がある場合は、税込＝税抜＋税額。</li>
 *   <li>どちらも無い場合は、税率（行の {@code tax_rate}、無ければ設定
 *       {@code billing.tax-rate}、既定10%）で税額を計算する。端数は請求と同じ
 *       設定 {@code billing.tax-rounding-mode}（既定は切捨て）で1回だけ処理する。
 *       税率0%（非課税）は税額0・税込＝税抜になる。</li>
 * </ol>
 *
 * <p>原価を税込で入力しているBPはデータだけでは見分けられないため、
 * ここでは推測で税を引かない。送信プレビューに税抜・消費税・税込の3つを出し、
 * 人が確かめる（#1565）。送信済みの freee 取引はこの解決では書き換えない。</p>
 */
@Component
public class BpPurchaseAmountResolver {

    /** 既定の消費税率（設定が読めない場合）。 */
    static final BigDecimal DEFAULT_TAX_RATE = new BigDecimal("0.10");

    private final SystemConfigService systemConfigService;

    @Autowired
    public BpPurchaseAmountResolver(
            @Autowired(required = false) SystemConfigService systemConfigService) {
        this.systemConfigService = systemConfigService;
    }

    /** 解決結果。金額はすべて円単位（税額は端数処理済み）。 */
    public record Amounts(BigDecimal taxExclusiveAmount, BigDecimal taxAmount,
                          BigDecimal taxInclusiveAmount, BigDecimal taxRate, Source source) {
    }

    /** どの値から解決したか（旧データの扱いを画面・ログ・試験で区別するため）。 */
    public enum Source {
        /** 保存済みの税込額をそのまま使った。 */
        STORED,
        /** 相手請求書の税額を採用した行の税額を使った。 */
        INVOICE_TAX,
        /** 税込列が税抜額の変更に追随しておらず、税額を計算し直した。 */
        RECOMPUTED_STALE,
        /** 保存済みの税額から税込を出した。 */
        STORED_TAX,
        /** 税列が無く、税率から計算した（旧データ・スイッチOFF）。 */
        COMPUTED
    }

    public Amounts resolve(BpPayment bpPayment) {
        if (bpPayment == null) {
            return new Amounts(null, null, null, null, Source.COMPUTED);
        }
        return resolve(bpPayment.getAmount(), bpPayment.getTaxRate(), bpPayment.getTaxAmount(),
                bpPayment.getTaxInclusiveAmount(),
                Integer.valueOf(1).equals(bpPayment.getTaxAmountFromInvoice()));
    }

    public Amounts resolve(BpPaymentListDto dto) {
        if (dto == null) {
            return new Amounts(null, null, null, null, Source.COMPUTED);
        }
        return resolve(dto.getAmount(), dto.getTaxRate(), dto.getTaxAmount(),
                dto.getTaxInclusiveAmount(),
                Integer.valueOf(1).equals(dto.getTaxAmountFromInvoice()));
    }

    public Amounts resolve(BigDecimal amount, BigDecimal taxRate, BigDecimal taxAmount,
                           BigDecimal taxInclusiveAmount, boolean taxAmountFromInvoice) {
        BigDecimal rate = normalizeRate(taxRate != null ? taxRate : configuredTaxRate());
        if (amount == null) {
            return new Amounts(null, null, null, rate, Source.COMPUTED);
        }
        if (taxInclusiveAmount != null
                && (taxAmount == null || amount.add(taxAmount).compareTo(taxInclusiveAmount) == 0)) {
            BigDecimal tax = taxAmount != null ? taxAmount : taxInclusiveAmount.subtract(amount);
            return new Amounts(amount, tax, taxInclusiveAmount, rate, Source.STORED);
        }
        if (taxAmountFromInvoice && taxAmount != null) {
            return new Amounts(amount, taxAmount, amount.add(taxAmount), rate, Source.INVOICE_TAX);
        }
        if (taxInclusiveAmount == null && taxAmount != null) {
            return new Amounts(amount, taxAmount, amount.add(taxAmount), rate, Source.STORED_TAX);
        }
        BigDecimal tax = SettlementCalculator.taxAmount(amount, rate, roundingMode());
        Source source = taxInclusiveAmount != null ? Source.RECOMPUTED_STALE : Source.COMPUTED;
        return new Amounts(amount, tax, amount.add(tax), rate, source);
    }

    private BigDecimal configuredTaxRate() {
        if (systemConfigService == null) {
            return DEFAULT_TAX_RATE;
        }
        BigDecimal configured = systemConfigService.getDecimal("billing.tax-rate", DEFAULT_TAX_RATE);
        return configured != null ? configured : DEFAULT_TAX_RATE;
    }

    private RoundingMode roundingMode() {
        String value = systemConfigService == null ? null
                : systemConfigService.getString("billing.tax-rounding-mode", "DOWN");
        return SettlementCalculator.taxRoundingMode(value);
    }

    /** 税率は0.10形式を正とし、旧データの百分数（10）も許容する。 */
    static BigDecimal normalizeRate(BigDecimal rate) {
        if (rate == null) {
            return DEFAULT_TAX_RATE;
        }
        return rate.compareTo(BigDecimal.ONE) > 0
                ? rate.divide(new BigDecimal("100")) : rate;
    }
}
