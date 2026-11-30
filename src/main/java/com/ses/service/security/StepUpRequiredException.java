package com.ses.service.security;

/**
 * 権限の高い操作の直前の確認（step-up）が要る（ENT-AUTH-D C）。API は 403 と業務の code {@value #CODE} で返し、画面は共通の modal で
 * 認証アプリの6桁を確かめてから同じ操作をやり直す。
 */
public class StepUpRequiredException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 応答の {@code data} と {@code X-SES-Error-Code} に入れる業務の code。 */
    public static final String CODE = "STEP_UP_REQUIRED";
    public static final String MESSAGE_KEY = "error.stepUp.required";

    public StepUpRequiredException() {
        super(CODE);
    }
}
