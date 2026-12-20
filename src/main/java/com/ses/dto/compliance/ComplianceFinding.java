package com.ses.dto.compliance;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * コンプライアンス検査ruleの1件分のfinding（既存 / FR-10系）。
 * ブロックは表示用のみ。追加コードは
 * TIER_EXCEEDED / DIRECT_COMMAND / DOUBLE_DISPATCH / SETTLEMENT_MISMATCH に加え
 * MISSING_* / DEADLINE_* / RISK_* 系（F2）がある。
 * conditionFingerprint / dueDate は永続化（t_compliance_finding upsert）用のrule出力であり、
 * 既存画面は表示しない。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ComplianceFinding {
    private String code;
    private String severity;
    private String message;
    private Long contractId;
    private String conditionFingerprint;
    private LocalDate dueDate;

    /**
     * 永続化された対応ステータス（t_compliance_finding.status。OPEN/ACKNOWLEDGED/IN_PROGRESS/
     * RESOLVED/EXCEPTION_APPROVED）。ルール再実行でまだ同期されていない指摘はnull（#431）。
     * リスク一覧と契約詳細の「コンプライアンス指摘」欄で同じ状態を表示するために使う。
     */
    private String status;

    /** 例外承認の有効期限（永続化済みfindingから補う。一覧で期限を確認できるようにする。#844）。 */
    private LocalDateTime exceptionExpiresAt;

    /** rule評価結果用コンストラクタ（statusは永続化側で決まるため未設定）。 */
    public ComplianceFinding(String code, String severity, String message, Long contractId,
                             String conditionFingerprint, LocalDate dueDate) {
        this.code = code;
        this.severity = severity;
        this.message = message;
        this.contractId = contractId;
        this.conditionFingerprint = conditionFingerprint;
        this.dueDate = dueDate;
    }

    /** 既存呼び出し（表示用）互換コンストラクタ。 */
    public ComplianceFinding(String code, String severity, String message, Long contractId) {
        this.code = code;
        this.severity = severity;
        this.message = message;
        this.contractId = contractId;
    }
}
