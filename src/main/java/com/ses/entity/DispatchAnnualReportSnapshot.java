package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 事業報告書の確定snapshot（#1028）。確定した版は書き換えない。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_dispatch_annual_report_snapshot")
public class DispatchAnnualReportSnapshot extends BaseEntity {

    private String tenantId;
    private Long dispatchOfficeId;
    private String officeName;
    private Integer fiscalYear;
    private Integer formYear;
    private Integer versionNo;
    private Integer noResultFlag;
    private LocalDate periodStartDate;
    private LocalDate periodEndDate;
    private LocalDate june1AsOfDate;
    private LocalDate deadlineDate;
    private String cellsJson;
    private String manualJson;
    private String adjustmentJson;
    private String layoutJson;
    private String sourceHash;
    private Long confirmedBy;
    private String confirmedByName;
    private LocalDateTime confirmedAt;

    @Version
    private Integer version;
}
