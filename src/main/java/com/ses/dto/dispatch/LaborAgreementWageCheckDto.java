package com.ses.dto.dispatch;

import lombok.Data;

import java.time.LocalDate;

/** 労使協定の一般賃金の年度ごとの確認の記録（#1519）。 */
@Data
public class LaborAgreementWageCheckDto {

    private Long id;
    private Integer fiscalYear;
    private LocalDate confirmedDate;
    private String confirmedByName;
    /** EQUAL_OR_ABOVE / BELOW。 */
    private String result;
    private Long documentId;
}
