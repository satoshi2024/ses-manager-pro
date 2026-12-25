package com.ses.dto.labor;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.time.LocalDate;

/** 雇用契約の期限一覧の1行（#1259）。賃金等の値は含めない。 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class LaborDeadlineDto {
    private Long laborConditionId;
    private Long engineerId;
    private String engineerName;
    private String termType;
    private LocalDate contractStartDate;
    private LocalDate contractEndDate;
    private LocalDate continuousStartDate;
    private Integer renewalCount;
    private Boolean nonRenewalNoticeRequired;
    private LocalDate nonRenewalNoticeDeadline;
    private Boolean conversionApplicable;
    private LocalDate conversionEligibleFrom;
    private Boolean coolingNeedsConfirmation;
    private String decision;
    private Boolean noticeDelivered;
    private Boolean overdue;
    private Long daysUntilEnd;
}
