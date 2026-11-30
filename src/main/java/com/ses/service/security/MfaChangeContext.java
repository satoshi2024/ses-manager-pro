package com.ses.service.security;

/**
 * 本人が登録・回復コードを変える操作の文脈（ENT-AUTH-D2）。service が、切替えと同じ transaction で必須の監査と他の session の失効を行う。
 *
 * @param operator    操作した人（監査の利用者名）
 * @param auditCode   必須の監査の code（緊急の口座・bootstrap・一般の利用者で異なる）
 * @param provedBy    この session で本人を確かめた方法（まだ確かめていない初めての登録では null）
 * @param sessionHash この session の行の handle（失効させない。追跡されていない session では null）
 */
public record MfaChangeContext(String operator, String auditCode, MfaEvidenceMethod provedBy, String sessionHash) {
}
