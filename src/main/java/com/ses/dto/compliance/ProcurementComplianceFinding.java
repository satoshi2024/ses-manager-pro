package com.ses.dto.compliance;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProcurementComplianceFinding {
    private String code;
    private String severity; // ERROR / WARNING / INFO
    private String message;
    private String field;
    private String sourceUrl;
    /** 支払日数超過（EXCEEDS_MAX_PAYMENT_DAYS）の起算日（受領日または締め日）。 */
    private java.time.LocalDate countFromDate;
    /** 支払日数超過の支払日。 */
    private java.time.LocalDate paymentDueDate;
    /** 支払日数超過の法務設定上限日数。 */
    private Integer maxPaymentDays;

    /**
     * 拒否文言へ渡す code 表現。日数超過は起算日・支払日・上限日数を
     * {@code CODE@起算日>支払日>上限} の形で付け、表示側（SafeErrorPolicy）が
     * 形を検証してから文言へ差し込む（#1141）。
     */
    public String codeWithDetail() {
        if ("EXCEEDS_MAX_PAYMENT_DAYS".equals(code)
                && countFromDate != null && paymentDueDate != null && maxPaymentDays != null) {
            return code + "@" + countFromDate + ">" + paymentDueDate + ">" + maxPaymentDays;
        }
        return code;
    }
}
