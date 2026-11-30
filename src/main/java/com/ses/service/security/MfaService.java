package com.ses.service.security;

import com.ses.dto.security.MfaSetupResponse;
import org.springframework.security.core.Authentication;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/** local の認証アプリ（TOTP）と回復コードの service。 */
public interface MfaService {

    boolean isRequired(Authentication authentication);

    boolean isConfigured(Long userId);

    /** 本人の登録の状態（secret・回復コードは含まない）。 */
    MfaOverview overview(Long userId);

    /** 登録（し直し）を始める。新しい secret は pending に置き、今の登録は {@link #enable} が成功するまで使える。 */
    MfaSetupResponse setup(Long userId);

    /**
     * 新しい認証アプリの6桁を確かめて登録を切り替え、回復コードを作り直す。必須の監査も同じ transaction に書く（書けなければ切り替えない）。
     * 登録済みの人の登録し直しなら、この session 以外の全ての session を失効させる（盗まれた疑いで登録し直した時に、相手の session を
     * 残さない）。
     */
    MfaSetupResponse enable(Long userId, String code, MfaChangeContext context);

    /** 登録の途中の secret の有効な長さ。 */
    Duration SETUP_LIFETIME = Duration.ofMinutes(30);

    /** 回復コードから登録し直した登録を、権限の高い操作の確認に使えない長さ。 */
    Duration RECOVERY_ENROLLMENT_RESTRICTION = Duration.ofHours(24);

    /**
     * 今の登録を権限の高い操作の確認（step-up・修理権限）に使えるようになる日時（制限が無ければ null）。回復コードで入った session から
     * 登録し直した登録は、登録から {@link #RECOVERY_ENROLLMENT_RESTRICTION} の間は使えない。login と業務は制限しない。
     */
    LocalDateTime restrictedUntil(Long userId);

    /** 認証アプリの6桁か、未使用の回復コード（使用済みにする）を確かめる。 */
    MfaVerification authenticate(Long userId, String code);

    /** 認証アプリの6桁だけを確かめる（回復コードは受け付けない）。 */
    boolean verifyTotp(Long userId, String code);

    /**
     * 回復コードを全て作り直す（前の code は使えなくなる）。必須の監査と、この session 以外の全ての session の失効も同じ transaction で
     * 行う。
     */
    List<String> reissueRecoveryCodes(Long userId, MfaChangeContext context);

    void reset(Long userId, String reason);
}
