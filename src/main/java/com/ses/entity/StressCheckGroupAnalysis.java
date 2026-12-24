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
@TableName("t_stress_check_group_analysis")
public class StressCheckGroupAnalysis extends BaseEntity {
    private String tenantId;
    private Long roundId;
    private String groupName;
    private Integer takenCount;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long documentId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String improvementNote;
    @Version
    private Integer version;
}
