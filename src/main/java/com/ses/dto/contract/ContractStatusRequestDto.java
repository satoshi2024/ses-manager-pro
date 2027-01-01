package com.ses.dto.contract;

import java.time.LocalDateTime;

/**
 * 契約の状態変更の、いちばん新しい申請（#1595）。承認が済んで反映されたものは返さない。
 *
 * @param requestedStatus 申請した変更後の状態
 * @param approvalStatus  承認の状態（requested / in_review / returned / rejected / withdrawn / conflict）
 * @param comment         却下・差戻しの理由
 * @param requestedAt     申請日時
 * @param requestId       申請のID（承認の詳細へ移る時に使う。#1751）
 * @param requestNo       申請番号
 */
public record ContractStatusRequestDto(String requestedStatus, String approvalStatus, String comment,
                                       LocalDateTime requestedAt, Long requestId, String requestNo) {
}
