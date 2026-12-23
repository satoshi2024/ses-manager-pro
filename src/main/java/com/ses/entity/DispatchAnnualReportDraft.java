package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;


/** 事業報告書の手入力・手修正の下書き（#1028）。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_dispatch_annual_report_draft")
public class DispatchAnnualReportDraft extends BaseEntity {

    private String tenantId;
    private Long dispatchOfficeId;
    private Integer fiscalYear;
    private String manualJson;
    private String adjustmentJson;

    @Version
    private Integer version;
}
