package com.ses.service;

import com.ses.entity.BpTerms;
import com.ses.entity.Contract;

import java.time.LocalDate;
import java.time.YearMonth;

/**
 * BP向け支払期日の単一解決経路（#827）。
 *
 * <p>コンプライアンス検査（受領日から法務設定上限日以内か）と注文書の印字・
 * snapshot が必ず同じ期日を見るよう、解決はここだけに置く。優先順位は
 * BpTerms の支払規則（作業月の{offset}か月後の{day}日）が先で、契約の
 * 具体的な支払期日（{@code contract.paymentDueDate}）は有効な規則が無い
 * 場合の fallback とする。</p>
 *
 * <p>理由: BpTerms の規則は作業月ごとに繰り返し適用される支払条件そのもの
 * であり、注文書に明示すべき支払期日もその規則である。一方
 * {@code paymentDueDate} は単一の具体日で、複数月にわたる契約の毎月の
 * 支払期日を表せない。検査だけ具体日で通し印字が規則（60日超）になる
 * 状態は、法令（受領から60日以内に支払期日を定めること）の趣旨に反する
 * ため、検査・印字とも規則を正とする。</p>
 */
public final class BpPaymentDueDateResolver {

    private BpPaymentDueDateResolver() {
    }

    /**
     * 解決結果。
     *
     * @param dueDate     対象作業月に対する具体的な支払期日（未定ならNULL）
     * @param monthOffset 規則由来の場合の月オフセット（具体日由来・未定ならNULL）
     * @param paymentDay  規則由来の場合の支払日（具体日由来・未定ならNULL）
     */
    public record Resolved(LocalDate dueDate, Integer monthOffset, Integer paymentDay) {

        /** BpTerms の支払規則から解決されたか。 */
        public boolean fromTermsRule() {
            return monthOffset != null && paymentDay != null;
        }
    }

    /** BpTerms に有効な支払日（1〜31日）が設定されているか。 */
    public static boolean hasValidPaymentDay(BpTerms terms) {
        return terms != null && terms.getPaymentDay() != null
                && terms.getPaymentDay() > 0 && terms.getPaymentDay() <= 31;
    }

    /**
     * 作業月に対する支払期日を解決する。有効な BpTerms 規則があれば規則から
     * 計算し、無ければ契約の具体的支払期日、どちらも無ければ未定（dueDate=NULL）。
     */
    public static Resolved resolve(Contract contract, BpTerms terms, YearMonth workMonth) {
        if (hasValidPaymentDay(terms) && workMonth != null) {
            int offset = terms.getPaymentMonthOffset() != null ? terms.getPaymentMonthOffset() : 1;
            int day = terms.getPaymentDay();
            YearMonth dueMonth = workMonth.plusMonths(offset);
            LocalDate dueDate = dueMonth.atDay(Math.min(day, dueMonth.lengthOfMonth()));
            return new Resolved(dueDate, offset, day);
        }
        if (contract != null && contract.getPaymentDueDate() != null) {
            return new Resolved(contract.getPaymentDueDate(), null, null);
        }
        return new Resolved(null, null, null);
    }
}
