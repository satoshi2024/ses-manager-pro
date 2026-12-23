package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;


/** 事業報告の業務の分類（日本標準職業分類の中分類、様式年度別。#1028）。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("m_dispatch_business_classification")
public class DispatchBusinessClassification extends BaseEntity {

    private String tenantId;
    private Integer formYear;
    private String code;
    private String name;
    private Integer faceNo;
    private Integer sortOrder;
    private Integer activeFlag;

    @Version
    private Integer version;
}
