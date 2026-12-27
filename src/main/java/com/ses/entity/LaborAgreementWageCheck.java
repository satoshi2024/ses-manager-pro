package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/**
 * 労使協定の一般賃金の年度ごとの確認の記録（#1519）。追記だけで、同じ年度に複数あれば一番新しい記録を使う。
 * 確認書PDFは協定書と同じく文書台帳（LABOR_AGREEMENT）へ入れ、{@code documentId} と保存名を持つ。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_labor_agreement_wage_check")
public class LaborAgreementWageCheck extends BaseEntity {

    /** 協定の賃金は一般賃金と同等以上。 */
    public static final String RESULT_EQUAL_OR_ABOVE = "EQUAL_OR_ABOVE";
    /** 協定の賃金は一般賃金を下回る（協定の締結し直しが要る）。 */
    public static final String RESULT_BELOW = "BELOW";

    private String tenantId;
    private Long laborAgreementId;
    /** 確認した一般賃金の年度（例: 2027）。 */
    private Integer fiscalYear;
    private LocalDate confirmedDate;
    /** 確認した人（sys_user.id）。 */
    private Long confirmedBy;
    /** EQUAL_OR_ABOVE / BELOW。 */
    private String result;
    private Long documentId;
    /** 確認書の保存名（FileReferenceProvider照合用）。 */
    private String fileName;
}
