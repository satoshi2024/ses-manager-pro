package com.ses.config;

import lombok.Getter;
import lombok.Setter;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ローカルbreak-glass向けMFA設定。secretの原文やrecovery codeは設定・ログへ出力しない。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.security.mfa")
public class MfaSecurityProperties {

    /** 判定には使わない（{@code MfaService.isRequired}）。prod の起動時検査が false を拒否するためだけに残す。 */
    private boolean enabled = true;
    /** {@link #enabled} と同じ。 */
    private boolean requiredForBreakGlass = true;
    private String issuer = "SES Manager Pro";
    private int digits = 6;
    private int periodSeconds = 30;
    private int clockSkewSteps = 1;
    private int recoveryCodeCount = 10;
    /** user/session/sourceごとの試行制限。 */
    private int maxAttempts = 5;
    private int attemptWindowSeconds = 300;
    private int lockSeconds = 900;
    /** 長い窓（24時間）の失敗の上限。短い窓で止まらない速さの推測を止める（ENT-AUTH-E B16）。 */
    private int longWindowMaxAttempts = 20;
    public static final java.time.Duration LONG_WINDOW = java.time.Duration.ofHours(24);
    /**
     * 旧い形式（AAD の無い TOTP の暗号文・鍵の無い回復コードの hash）を読むか。旧い形式は、DB を書ける者が別の利用者の行へ移したり自分で
     * 作ったりできる。prod は新規の DB で旧い行が無いため、既定で読まない（ENT-AUTH-E B12）。
     */
    private boolean legacyFormatsReadable = true;
    /** 新規暗号化に使う鍵version。既存payloadのversionとは独立にrotationできる。 */
    private String currentKeyVersion = "v1";
    /**
     * version→原文鍵（{@code MFA_KEYRING_V2}・{@code MFA_KEYRING_V3}。空の値は「無い」と同じ）。設定値・ログ・DBへsecretを出力しない。
     */
    private Map<String, String> keyring = new LinkedHashMap<>();
    private String encryptionKey = "dev-only-change-this-mfa-key";
}
