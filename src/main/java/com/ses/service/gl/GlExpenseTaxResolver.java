package com.ses.service.gl;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 経費の仕入税額控除・帳簿のみ保存の特例判定（#1572）。
 *
 * <p>根拠（2026-12-28 国税庁 No.6496・インボイス制度Q&A・令和8年度税制改正 原文確認済み）:
 * <ul>
 *   <li>適格請求書登録番号（T+13桁）あり → 100%控除。</li>
 *   <li>出張旅費等特例（{@code BUSINESS_TRIP}）: 従業員に支給する通常必要と認められる出張旅費・日当・通勤手当 → 帳簿のみで100%控除。</li>
 *   <li>公共交通機関特例（{@code PUBLIC_TRANSIT}）: 鉄道・バス・船舶による旅客運送で税込 30,000 円未満 → 帳簿のみで100%控除
 *       （タクシー・航空機は対象外）。</li>
 *   <li>少額特例（{@code SMALL_AMOUNT}）: 税込 10,000 円未満、2023-10-01〜2029-09-30（基準期間の課税売上高1億円以下等）→ 帳簿のみで100%控除。</li>
 *   <li>上記以外で登録番号なし → 取引日基準の経過措置（80%/70%/50%/30%/0%）。</li>
 * </ul></p>
 */
public final class GlExpenseTaxResolver {

    public static final String REASON_NONE = "NONE";
    public static final String REASON_PUBLIC_TRANSIT = "PUBLIC_TRANSIT";
    public static final String REASON_BUSINESS_TRIP = "BUSINESS_TRIP";
    public static final String REASON_COMMUTE = "COMMUTE";
    public static final String REASON_VENDING = "VENDING";
    public static final String REASON_SMALL_AMOUNT = "SMALL_AMOUNT";

    public static final BigDecimal PUBLIC_TRANSIT_LIMIT = new BigDecimal("30000");
    public static final BigDecimal SMALL_AMOUNT_LIMIT = new BigDecimal("10000");
    public static final LocalDate SMALL_AMOUNT_START = LocalDate.of(2023, 10, 1);
    public static final LocalDate SMALL_AMOUNT_END = LocalDate.of(2029, 9, 30);

    private GlExpenseTaxResolver() {
    }

    public record Resolution(
            String effectiveTaxCode,
            String appliedExceptionReason,
            boolean fullyDeductibleByException,
            String ledgerNote
    ) {
    }

    /**
     * 経費の税区分コード・特例理由・金額・取引日から、実際に適用する税区分と帳簿記載メモを決定する。
     *
     * @param requestedTaxCode            会計が指定した税区分（未指定は標準10%）
     * @param requestedLedgerOnlyReason   指定された特例理由（PUBLIC_TRANSIT / BUSINESS_TRIP / SMALL_AMOUNT / NONE）
     * @param hasInvoiceReg               1=T番号あり / 0=なし / null=未回答
     * @param amountInclusive             税込金額（円）
     * @param expenseDate                 取引日
     * @param smallAmountExceptionEnabled 法人の少額特例適用可否設定
     */
    public static Resolution resolve(String requestedTaxCode,
                                     String requestedLedgerOnlyReason,
                                     Integer hasInvoiceReg,
                                     BigDecimal amountInclusive,
                                     LocalDate expenseDate,
                                     boolean smallAmountExceptionEnabled) {
        String baseTax = (requestedTaxCode == null || requestedTaxCode.isBlank())
                ? "PUR_10_INV" : requestedTaxCode.trim();
        // 非課税・免税・不課税は特例・経過措置の判定を行わずそのまま採用
        if ("NON_TAXABLE".equals(baseTax) || "EXEMPT_EXPORT".equals(baseTax) || "OUT_OF_SCOPE".equals(baseTax)) {
            return new Resolution(baseTax, REASON_NONE, false, null);
        }

        boolean isFood = "PUR_FOOD_INV".equals(baseTax) || "PUR_FOOD_NO_INV".equals(baseTax);
        boolean isReduced8 = "PUR_8_REDUCED".equals(baseTax) || "PUR_NEWSPAPER_8".equals(baseTax);
        String invTax = isFood ? "PUR_FOOD_INV" : (isReduced8 ? baseTax : "PUR_10_INV");
        String noInvTax = isFood ? "PUR_FOOD_NO_INV" : "PUR_10_NO_INV";

        if (Integer.valueOf(1).equals(hasInvoiceReg)) {
            return new Resolution(invTax, REASON_NONE, false, null);
        }

        String reason = requestedLedgerOnlyReason == null ? REASON_NONE : requestedLedgerOnlyReason.trim();
        BigDecimal amt = amountInclusive == null ? BigDecimal.ZERO : amountInclusive;

        // 1. 出張旅費等特例・通勤手当特例（金額上限なし、通常必要な範囲）
        if (REASON_BUSINESS_TRIP.equals(reason)) {
            return new Resolution(invTax, REASON_BUSINESS_TRIP, true, "帳簿のみ保存特例（出張旅費等）");
        }
        if (REASON_COMMUTE.equals(reason)) {
            return new Resolution(invTax, REASON_COMMUTE, true, "帳簿のみ保存特例（通勤手当）");
        }
        // 2. 公共交通機関特例・自動販売機特例（税込3万円未満）
        if (REASON_PUBLIC_TRANSIT.equals(reason) && amt.compareTo(PUBLIC_TRANSIT_LIMIT) < 0) {
            return new Resolution(invTax, REASON_PUBLIC_TRANSIT, true, "帳簿のみ保存特例（3万円未満公共交通機関）");
        }
        if (REASON_VENDING.equals(reason) && amt.compareTo(PUBLIC_TRANSIT_LIMIT) < 0) {
            return new Resolution(invTax, REASON_VENDING, true, "帳簿のみ保存特例（3万円未満自動販売機等）");
        }
        // 3. 少額特例（税込1万円未満、2023-10-01〜2029-09-30）
        if (smallAmountExceptionEnabled
                && expenseDate != null
                && !expenseDate.isBefore(SMALL_AMOUNT_START)
                && !expenseDate.isAfter(SMALL_AMOUNT_END)
                && amt.compareTo(SMALL_AMOUNT_LIMIT) < 0) {
            return new Resolution(invTax, REASON_SMALL_AMOUNT, true, "帳簿のみ保存特例（少額特例・1万円未満）");
        }
        // 4. 登録番号なし・特例対象外 → 取引日基準の経過措置（未定義の軽減8%区分は10%へ推測変換せず停止させる）
        if (isReduced8) {
            throw new IllegalArgumentException(
                    "軽減税率8%（" + baseTax + "）で適格請求書登録番号が無い場合は自動換算できません。飲食料品区分または登録番号を確認してください");
        }
        return new Resolution(noInvTax, REASON_NONE, false, null);
    }
}
