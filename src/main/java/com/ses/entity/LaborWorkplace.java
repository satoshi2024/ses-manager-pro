package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 健康管理（#1260〜#1263）。指名者だけが見られる。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("m_labor_workplace")
public class LaborWorkplace extends BaseEntity {
    private String tenantId;
    private Long legalEntityId;
    private String name;
    private String address;
    private String industry;
    private LocalDate validFrom;
    private LocalDate validTo;
    private String industrialPhysicianName;
    private String industrialPhysicianAffiliation;
    private String referralName;
    private Integer confirmedHeadcount;
    private LocalDate headcountConfirmedOn;
    private String status;
    @Version
    private Integer version;
}
