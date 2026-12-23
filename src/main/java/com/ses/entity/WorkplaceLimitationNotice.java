package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/**
 * 派遣先からの抵触日の通知（派遣法26条4項）の記録。追記専用で、更新・削除のAPIは無い。
 * 抵触日の数え方は #1025 で扱う。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_workplace_limitation_notice")
public class WorkplaceLimitationNotice extends BaseEntity {

    private String tenantId;
    private Long workplaceId;
    /** 通知を受けた日。 */
    private LocalDate noticeReceivedDate;
    /** 起算日。通知に無いときはNULLのままにする。 */
    private LocalDate periodStartDate;
    /** 事業所単位の抵触日。 */
    private LocalDate limitationDate;
    /** 延長に係る通知か（1=延長）。 */
    private Integer extensionFlag;
    /** 通知の方法。 */
    private String noticeMethod;
    private String note;
}
