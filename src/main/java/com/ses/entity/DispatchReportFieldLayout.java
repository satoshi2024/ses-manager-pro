package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;


/** 事業報告書の面・欄の並び（様式年度別の設定表。#1028）。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("m_dispatch_report_field_layout")
public class DispatchReportFieldLayout extends BaseEntity {

    private String tenantId;
    private Integer formYear;
    private String reportKind;
    private Integer faceNo;
    private String fieldKey;
    private String label;
    private Integer sortOrder;

    @Version
    private Integer version;
}
