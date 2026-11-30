package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** ユーザーのMFA設定。TOTP secretは暗号化済み値だけを保持する。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_user_mfa")
public class UserMfa extends BaseEntity {
    private String tenantId;
    private Long userId;
    private String encryptedTotpSecret;
    private String secretKeyVersion;
    private LocalDateTime enabledAt;
    private Long lastUsedStep;
    /** 登録（し直し）の途中の secret。確認が済むまで認証には使わない（V206）。 */
    private String pendingTotpSecret;
    private String pendingKeyVersion;
    private LocalDateTime pendingCreatedAt;
    /** 今の登録の由来（{@code MfaEnrollmentOrigin} の名前。V206）と、記録した日時。 */
    private String enrollmentOrigin;
    private LocalDateTime enrollmentOriginAt;
}
