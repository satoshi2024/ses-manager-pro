package com.ses.dto.reconciliation;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 入金1件に対する請求書突合候補（スコア降順で提示）。
 */
@Data
public class ReconciliationCandidateDto {
    private Long invoiceId;
    private String invoiceNo;
    private Long customerId;
    private String customerName;
    private LocalDate dueDate;
    private BigDecimal balance;
    private int score;
    private boolean amountMatch;
    private boolean nameMatch;
    private boolean dateNear;
    /**
     * 振込手数料を引かれた入金の候補か（#1709）。名義が合い、残高−入金額が
     * 設定した上限以下（0より大きい）ときに true。自動消込はせず、人が確かめてから消し込む。
     */
    private boolean feeCandidate;
    /** 手数料候補の差額（残高−入金額）。手数料欄の初期値。候補でなければ0。 */
    private BigDecimal suggestedFee;
    /**
     * 人が以前対応づけた振込名義として学習済みの候補か（#1712）。
     * 候補提示と範囲の証明には使うが、これだけでは自動消込しない。
     */
    private boolean learnedNameMatch;
    /** 顧客の会社名カナが未登録か（#1712。画面で知らせる）。 */
    private boolean customerNameKanaMissing;
}
