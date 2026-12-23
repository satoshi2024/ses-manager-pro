package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import java.time.LocalDate;

/** 年3報告の提出記録（#1028）。提出済みは人が日付と受付番号を入れて付ける。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_dispatch_report_submission")
public class DispatchReportSubmission extends BaseEntity {

    public static final String KIND_FORM11 = "FORM11";
    public static final String KIND_FORM12 = "FORM12";
    public static final String KIND_FORM12_2 = "FORM12_2";

    private String tenantId;
    private Long dispatchOfficeId;
    private String reportKind;
    private Integer fiscalYear;
    private LocalDate deadlineDate;
    private LocalDate submittedDate;
    private String receiptNumber;
    private Long submittedBy;
    private String submittedByName;
    private String note;

    @Version
    private Integer version;
}
