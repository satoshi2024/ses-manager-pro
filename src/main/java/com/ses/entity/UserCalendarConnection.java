package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import java.time.LocalDateTime;

/** 面談・カレンダー連携（#1254〜#1256）。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_user_calendar_connection")
public class UserCalendarConnection extends BaseEntity {
    private String tenantId;
    private Long userId;
    private String provider;
    private String encryptedTokens;
    private String grantedScopes;
    private String externalCalendarId;
    private String status;
    private LocalDateTime expiresAt;
    private String lastErrorKind;
    private Integer version;
}
