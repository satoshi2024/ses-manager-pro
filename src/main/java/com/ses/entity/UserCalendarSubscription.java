package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 面談・カレンダー連携（#1254〜#1256）。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_user_calendar_subscription")
public class UserCalendarSubscription extends BaseEntity {
    private String tenantId;
    private Long userId;
    private String tokenHash;
    private Integer enabledFlag;
    private Integer includeCustomerNameFlag;
    private Integer includeEngineerNameFlag;
    private Integer includeMeetingUrlFlag;
    private Integer version;
}
