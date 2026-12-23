package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/** 就業事業所の組織単位（m_workplace の子）。1つの事業所に複数の組織単位を持てる。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("m_workplace_unit")
public class WorkplaceUnit extends BaseEntity {

    private String tenantId;
    private Long workplaceId;
    private String name;

    /** 組織の長の職名。値が無いときはNULLのままにする（推測で埋めない）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String headTitle;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String phone;
    private LocalDate validFrom;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate validTo;
    private String status;

    @Version
    private Integer version;
}
