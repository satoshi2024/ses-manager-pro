package com.ses.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ログイン等の節流の値（ENT-AUTH-E C1）。全て既定で動き、本番で必須の設定は無い。既定は「1つの送信元（社内の NAT）に全社員が乗る」前提で、
 * 送信元だけの上限を大きく、送信元×口座の上限を小さくする。成功した試行は数えない（先払いを戻す）。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.security.login-throttle")
public class LoginThrottleProperties {

    /** 数える窓の長さと、上限に達した時に受け付けない長さ（秒）。 */
    private int windowSeconds = 900;
    private int blockSeconds = 900;
    /** 1つの送信元から1つの口座への失敗（login・再認証）。 */
    private int accountPerSource = 10;
    /** 1つの送信元からの失敗の合計（login・再認証・第二要素）。 */
    private int perSource = 300;
    /** 1つの送信元からの、設定コード・metrics の失敗の合計。 */
    private int perSourceRestricted = 30;
    /** 本人がログインに成功した送信元を「知っている」とみなす日数。 */
    private int knownSourceDays = 90;
}
