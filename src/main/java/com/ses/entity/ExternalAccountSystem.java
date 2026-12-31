package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import jakarta.validation.constraints.Size;
import lombok.*;

/**
 * 外部アカウントシステムマスタエンティティ (m_external_account_system)
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("m_external_account_system")
public class ExternalAccountSystem extends BaseEntity {

    /**
     * システムコード (例: GOOGLE_WORKSPACE, GITHUB, SLACK, AWS_IAM)
     */
    @Size(max = 64, message = "error.externalAccount.validation.systemCodeTooLong")
    private String systemCode;

    /**
     * システム名称
     */
    @Size(max = 128, message = "error.externalAccount.validation.systemNameTooLong")
    private String systemName;

    /**
     * システム種別: IDP, SAAS_MAIL, SAAS_COLLAB, CLOUD_INFRA, MDM
     */
    @Size(max = 32, message = "error.externalAccount.validation.systemTypeTooLong")
    private String systemType;

    /**
     * 認可方式: SAML_OIDC, OAUTH2, DIRECT_PROVISION
     */
    @Builder.Default
    @Size(max = 32, message = "error.externalAccount.validation.authTypeTooLong")
    private String authType = "SAML_OIDC";

    /**
     * 有効フラグ: 1=有効, 0=無効
     */
    @Builder.Default
    @jakarta.validation.constraints.Min(value = 0, message = "error.externalAccount.validation.isActiveInvalid")
    @jakarta.validation.constraints.Max(value = 1, message = "error.externalAccount.validation.isActiveInvalid")
    private Integer isActive = 1;

    /** 楽観ロック（#1696）。編集画面が開いた時の版を送り、古ければ409にする。 */
    @Version
    private Integer version;
}
