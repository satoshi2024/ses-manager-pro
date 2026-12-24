package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * ポータルパスワード再設定token（t_portal_password_reset、#1202）。
 * 1時間有効・1回限り・tokenはSHA-256 hashのみ保存（平文は保存しない）。
 * 一回性はDB CAS（UPDATE ... WHERE used_at IS NULL）で保証する（招待tokenと同じ方式）。
 */
@Data
@TableName("t_portal_password_reset")
public class PortalPasswordReset {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** portal user ID */
    private Long userId;

    /** 再設定tokenのSHA-256 hash（平文は保存しない） */
    private String tokenHash;

    /** 有効期限（発行から1時間） */
    private LocalDateTime expiresAt;

    /** 使用日時。NULL=未使用（有効と同義ではない。期限を別途確認） */
    private LocalDateTime usedAt;

    /** 発行経路: SELF（本人申請）/ ADMIN（管理者送信） */
    private String requestedBy;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
