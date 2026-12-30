package com.ses.dto.accounting.canonical;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * BP仕入（再委託費用）の標準DTO。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CanonicalPurchaseDeal {
    private Long bpPaymentId;
    private Long workRecordId;
    private Long bpCompanyId;
    private String bpCompanyCode;
    /** 照合済みBP_PARTNERマッピングのfreee取引先ID。freeeへは partner_id として送る。 */
    private String partnerExternalId;
    private String bpCompanyName;
    private LocalDate issueDate;
    private LocalDate dueDate;
    /**
     * freeeへ送る取引金額（税込、#1565）。freeeの明細amountは税込指定のため、
     * 税抜の精算額（t_bp_payment.amount）をそのまま入れない。
     */
    private BigDecimal amount;
    /** 税抜金額（送信プレビューで税・税込と並べて人が確かめるため）。 */
    private BigDecimal taxExclusiveAmount;
    /** 消費税額（税込－税抜）。 */
    private BigDecimal taxAmount;
    /**
     * freee明細のvatへ指定する消費税額。全額控除の課税仕入10%で税額が
     * 分かっている場合だけ入れる。経過措置（控70等）や税の無い区分では
     * null（指定すると税額が誤る・400になる。#1565の実測）。
     */
    private BigDecimal vat;
    private BigDecimal taxRate;
    private String accountItemCode;
    private String taxCode;
    /**
     * 税区分に使ったマッピングの種別。10%の全額控除（従来の種別）は null で出力しない。
     * ジョブを作った後に税率・登録の有無が変わった送信を止めるために残す（#1610）。
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String taxMappingType;
    private String sectionCode;
    private String remarks;

    /**
     * 前の世代の送信ジョブが外部へ送信した後に取消された（freeeに取引が作成されたか確定できない）。
     * trueのときproviderは作成前に同じ管理番号の取引が無いことを確認し、あれば作成しない（二重作成防止）。
     * 通常の送信ではnull（スナップショットに出力しない）。
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private Boolean verifyNoExistingDeal;

    /**
     * 外部へ送信した後に取消された前の世代ごとの走査範囲（取引先・発生日）。既存取引の確認は、
     * 今回の取引先・発生日に加えてこの範囲も走査する（取消の前に別の取引先・発生日で作成された取引を見落とさない）。
     * 通常の送信では空（スナップショットに出力しない）。
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
    private List<PriorDealScope> priorDealScopes;
}
