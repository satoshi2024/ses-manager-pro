package com.ses.dto.compliance;

import java.time.LocalDateTime;

/**
 * イベント履歴の1行（#1085）。状態変更・担当割当・外部確認・確認・採用・
 * 内部承認を時系列に並べるための allow-list DTO。
 * 人は内部の番号ではなく表示名で出し、hash・理由・根拠文書の中身は含めない。
 *
 * @param category         status / assignment / externalReview / verification / adoption / approval
 * @param action           状態の遷移先・操作コードなど（画面で表示名へ直す）
 * @param occurredAt       発生日時
 * @param actorDisplayName 実行者の表示名（解決できない場合は null）
 * @param detail           対象者・種別・結果などの補足（表示用の文字列）
 */
public record ComplianceMappingHistoryEventDto(
        String category,
        String action,
        LocalDateTime occurredAt,
        String actorDisplayName,
        String detail) {
}
