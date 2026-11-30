package com.ses.service.security;

/** session の local の第二要素の証拠を、何で得たか。 */
public enum MfaEvidenceMethod {
    /** 認証アプリの6桁（TOTP）。 */
    TOTP,
    /** 一回限りの回復コード。 */
    RECOVERY_CODE
}
