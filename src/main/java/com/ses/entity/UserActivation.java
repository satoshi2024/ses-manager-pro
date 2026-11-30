package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;

import java.time.LocalDateTime;

/** 口座の設定コード（一度だけ使う。V207）。コードは HMAC だけを持つ。 */
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(exclude = {"codeHash", "pendingTotpSecret"})
@TableName("t_user_activation")
public class UserActivation extends BaseEntity {
    private String tenantId;
    private Long userId;
    private String purpose;
    /** 有効な間だけ purpose と同じ値。終わったら NULL（利用者と目的ごとに有効なのは1つ）。 */
    private String activePurpose;
    private String codeHash;
    private String hashKeyVersion;
    private Long issuedBy;
    /** 1: 本番初回の bootstrap の間の発行（使用を冷却に数えない）。 */
    private Integer bootstrap;
    private LocalDateTime issuedAt;
    private LocalDateTime expiresAt;
    private LocalDateTime closedAt;
    private String closedReason;
    private Long closedBy;
    private String pendingTotpSecret;
    private String pendingKeyVersion;
    private LocalDateTime pendingCreatedAt;
}
