package com.ses.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 口座の安全の記録（知っている送信元・終わった設定コード・口座の安全の出来事。V207）の保存期間（ENT-AUTH-E2）。 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.security.account-records")
public class AccountRecordProperties {

    /** 「最近のログイン」と知っている送信元の期間（90日）より短いと、名前の変更の記録が先に消えて、前の人の記録を見せる。 */
    public static final int MIN_RETENTION_DAYS = 90;
    public static final int MAX_RETENTION_DAYS = 3650;

    /** 保存期間（日）。企業が {@code ACCOUNT_RECORD_RETENTION_DAYS} で変えられる。 */
    private int retentionDays = 400;
}
