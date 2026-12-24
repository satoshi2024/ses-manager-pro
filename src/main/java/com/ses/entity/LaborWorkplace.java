package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 健康管理（#1260〜#1263）。指名者だけが見られる。 nullable列は updateStrategy=ALWAYS で、nullを送ると空に戻る（updateByIdがnullを書かない問題の対策）。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("m_labor_workplace")
public class LaborWorkplace extends BaseEntity {
    private String tenantId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long legalEntityId;
    private String name;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String address;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String industry;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate validFrom;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate validTo;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String industrialPhysicianName;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String industrialPhysicianAffiliation;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String referralName;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer confirmedHeadcount;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate headcountConfirmedOn;
    private String status;
    @Version
    private Integer version;
}
