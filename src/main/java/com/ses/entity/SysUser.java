package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

/**
 * システムユーザーエンティティ
 * sys_userテーブルに対応するエンティティクラス
 * ログインユーザーの認証・認可情報を管理する
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(callSuper = true)
@TableName("sys_user")
public class SysUser extends BaseEntity {

    private static final long serialVersionUID = 1L;

    /** ユーザー母集団を資格期限通知のtenantへ固定する。 */
    private String tenantId;

    /**
     * ユーザー名（ログインID）。検証メッセージはキーにし、汎用文言ではなく項目と条件を示す（#515）
     */
    @NotBlank(message = "error.user.validation.usernameRequired")
    @Size(min = 4, max = 50, message = "error.user.validation.usernameLength")
    private String username;

    /**
     * パスワード（BCryptハッシュ）
     */
    private String password;

    /**
     * 実名（表示名）。sys_user.real_name VARCHAR(50)。超過は500ではなく項目別の入力エラーにする（#514）
     */
    @TableField("real_name")
    @Size(max = 50, message = "error.user.validation.realNameTooLong")
    private String realName;

    /**
     * ロール（管理者/営業/HR/マネージャー）
     */
    private String role;

    /**
     * メールアドレス（空欄可。入力時は形式を検証し、項目別メッセージで400にする。#213）
     */
    @Email(message = "error.user.email.invalid")
    @Size(max = 100, message = "error.user.validation.emailTooLong")
    private String email;

    /**
     * ステータス（1: 有効, 0: 無効）
     */
    @Builder.Default
    private Integer status = 1;

    /**
     * ログイン失敗回数
     */
    private Integer failedCount;

    /**
     * アカウントロック解除日時（未来日時ならロック中）
     */
    private java.time.LocalDateTime lockedUntil;

    /**
     * 初回ログイン時のパスワード変更要求（1: 本人が変更するまで変更画面・API以外を遮断、0: 通常）。
     * 本番の初期adminにだけ配備時のprod migrationが1を立て、本人のパスワード変更（ProfileApiController）で0へ戻す。
     * ユーザー管理APIの入力では変更しない（SysUserServiceImplが無視する）。
     */
    private Integer passwordChangeRequired;

    /** 操作の前に見た role。行の lock の下で今の role と違えば更新しない（並んだ昇格を記録なしに戻さない。保存しない）。 */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @com.baomidou.mybatisplus.annotation.TableField(exist = false)
    private String expectedRole;

    /** 楽観ロック（#1696）。編集画面が開いた時の版を送り、古ければ409にする。 */
    @Version
    private Integer version;
}
