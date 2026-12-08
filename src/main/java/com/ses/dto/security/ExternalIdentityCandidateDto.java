package com.ses.dto.security;

/**
 * 外部 ID の登録先に選べる利用者（設定の tenant の、有効で削除されていない利用者）。
 *
 * @param id       利用者の id
 * @param username 利用者名
 * @param realName 氏名
 * @param role     role（管理者なら、登録に理由が要る）
 */
public record ExternalIdentityCandidateDto(Long id, String username, String realName, String role) {
}
