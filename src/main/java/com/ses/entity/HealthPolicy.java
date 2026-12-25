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
@TableName("t_health_policy")
public class HealthPolicy extends BaseEntity {
    private String tenantId;
    private String versionLabel;
    private LocalDate decidedOn;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate notifiedOn;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate effectiveFrom;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate effectiveTo;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long documentId;
    private String status;
    @Version
    private Integer version;
}
