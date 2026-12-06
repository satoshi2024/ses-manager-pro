package com.ses.service.security;

/**
 * 対象が管理者の操作に、理由が要る（ENT-AUTH-E D1）。400 と業務の code（{@code data} と {@code X-SES-Error-Code}）で返し、画面は理由を
 * 入力させて同じ操作をやり直す。
 */
public class OperationReasonRequiredException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public static final String CODE = "OPERATION_REASON_REQUIRED";
    public static final String MESSAGE_KEY = "error.adminOperation.reasonRequired";

    public OperationReasonRequiredException() {
        super(MESSAGE_KEY);
    }
}
