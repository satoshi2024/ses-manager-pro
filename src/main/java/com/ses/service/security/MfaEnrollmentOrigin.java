package com.ses.service.security;

/** 認証アプリの登録の由来（{@code t_user_mfa.enrollment_origin}。ENT-AUTH-D2 B3）。 */
public enum MfaEnrollmentOrigin {
    /** 初めての登録。 */
    INITIAL,
    /** 認証アプリで確かめた session からの登録し直し。 */
    TOTP,
    /** 回復コードで入った session からの登録し直し。24時間は権限の高い操作の確認に使えない。 */
    RECOVERY_CODE,
    /** 管理者が登録を解除した後の登録（解除された行にも、次の登録までこの値を置く）。 */
    ADMIN_RESET
}
