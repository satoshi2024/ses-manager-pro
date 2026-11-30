package com.ses.service.security;

/** 第二要素の確認の結果。 */
public enum MfaVerification {
    /** 認証アプリの6桁で一致した。 */
    TOTP,
    /** 未使用の回復コードで一致し、使用済みにした。 */
    RECOVERY_CODE,
    /** 一致しない（登録が無い・使用済みを含む）。 */
    REJECTED;

    public boolean accepted() {
        return this != REJECTED;
    }

    /** 一致した方法（{@link #REJECTED} なら例外）。 */
    public MfaEvidenceMethod method() {
        return switch (this) {
            case TOTP -> MfaEvidenceMethod.TOTP;
            case RECOVERY_CODE -> MfaEvidenceMethod.RECOVERY_CODE;
            case REJECTED -> throw new IllegalStateException("一致していない確認に方法はありません");
        };
    }
}
