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
@TableName("t_stress_check_group_viewer")
public class StressCheckGroupViewer extends BaseEntity {
    private String tenantId;
    private Long analysisId;
    private Long userId;
    private LocalDate expiresOn;
    @Version
    private Integer version;
}
