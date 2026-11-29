package com.ses.service.security;

import com.ses.dto.security.MfaSetupResponse;
import org.springframework.security.core.Authentication;

import java.util.List;

/** local の認証アプリ（TOTP）と回復コードの service。 */
public interface MfaService {

    boolean isRequired(Authentication authentication);

    boolean isConfigured(Long userId);

    /** 本人の登録の状態（secret・回復コードは含まない）。 */
    MfaOverview overview(Long userId);

    /** 登録（し直し）を始める。新しい secret は pending に置き、今の登録は {@link #enable} が成功するまで使える。 */
    MfaSetupResponse setup(Long userId);

    /** 新しい認証アプリの6桁を確かめて登録を切り替え、回復コードを作り直す。 */
    MfaSetupResponse enable(Long userId, String code);

    /** 認証アプリの6桁か、未使用の回復コード（使用済みにする）を確かめる。 */
    MfaVerification authenticate(Long userId, String code);

    /** 認証アプリの6桁だけを確かめる（回復コードは受け付けない）。 */
    boolean verifyTotp(Long userId, String code);

    /** 回復コードを全て作り直す（前の code は使えなくなる）。 */
    List<String> reissueRecoveryCodes(Long userId);

    void reset(Long userId, String reason);
}
