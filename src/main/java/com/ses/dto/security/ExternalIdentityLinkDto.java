package com.ses.dto.security;

import java.time.LocalDateTime;

/**
 * 外部 ID（シングルサインオンの利用者 ID）の登録の一覧の1行（管理者だけに返す）。
 *
 * @param id               登録の id
 * @param userId           登録先の利用者
 * @param username         登録先の利用者名（削除済みの利用者も名前を出す）
 * @param realName         登録先の氏名
 * @param role             登録先の role
 * @param userStatus       登録先の有効性（1 = 有効）
 * @param userDeleted      登録先が削除済みか
 * @param subject          IdP の利用者 ID（sub）
 * @param emailSnapshot    登録時のメールアドレス
 * @param reviewStatus     状態（APPROVED・QUARANTINED・PENDING_REVIEW・REVOKED）
 * @param linkedAt         登録した日時
 * @param reviewedAt       承認した日時
 * @param reviewerUsername 承認した管理者の利用者名
 * @param reviewerRealName 承認した管理者の氏名
 * @param self             操作者本人の登録か（本人の登録は解除できない）
 */
public record ExternalIdentityLinkDto(Long id, Long userId, String username, String realName, String role, Integer userStatus,
                                      boolean userDeleted, String subject, String emailSnapshot, String reviewStatus,
                                      LocalDateTime linkedAt, LocalDateTime reviewedAt, String reviewerUsername,
                                      String reviewerRealName, boolean self) {
}
