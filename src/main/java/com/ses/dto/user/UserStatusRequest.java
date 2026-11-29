package com.ses.dto.user;

/** 利用者の有効化・無効化の入力（理由は、対象が管理者の有効化の時だけ要る。URL に載せない）。 */
public record UserStatusRequest(String operationReason) {
}
