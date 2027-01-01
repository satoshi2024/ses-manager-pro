package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.*;
import java.time.LocalDateTime;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
@EqualsAndHashCode(callSuper = true)
@TableName("t_freee_connection")
public class FreeeConnection extends BaseEntity {
    private Long companyId;
    private String companyName;
    private String accessTokenEncrypted;
    private String refreshTokenEncrypted;
    private LocalDateTime tokenExpiresAt;
    private Long connectedBy;
    /** 接続状態: CONNECTED / REAUTH_REQUIRED。DISCONNECTEDは行なし、MISCONFIGUREDは設定から導出。 */
    private String connectionStatus;
    /**
     * トークン更新世代番号（#1717）。会計接続（m_integration_connection）と同じく、
     * 複数台でのトークン更新のリース獲得・確定CAS・401時の観測版照合に使う。
     */
    @Builder.Default
    private Integer tokenVersion = 1;
    /** トークン更新排他リースUUID。NULL = リース非保有（#1717）。 */
    private String refreshLeaseToken;
    /** トークン更新排他リース期限。過ぎていれば他ノードが獲得できる（#1717）。 */
    private LocalDateTime refreshLeaseExpiresAt;
    /** 接続ごとの送信抑制期限（#1711）。この時刻までfreeeへ送らない。NULL = 抑制なし。 */
    private LocalDateTime sendSuspendedUntil;
    /**
     * 送信抑制の種別（#1711）: FORBIDDEN_SUSPECT（読み取りの403）/
     * FORBIDDEN_SUSPECT_WRITE（書き込みの403。書き込みの成功でだけ消える）/
     * FORBIDDEN_CONFIRMED（読み取りの権限確定。GET成功で消える）/
     * FORBIDDEN_CONFIRMED_WRITE（書き込みの権限確定。書き込みの成功でだけ消える）/
     * RATE_LIMITED。
     */
    private String sendSuspensionKind;
}
