package com.ses.service;

import com.ses.entity.BpPriceNegotiation;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * BP価格協議記録（#858 項目14）。
 * 協議日時・相手担当者・協議内容・結果を記録し、BP会社詳細から参照できる。
 * 更新系APIの監査は ApiAuditFilter が記録し、記録者・回答記録者は行自体にも残す。
 */
public interface BpPriceNegotiationService {

    /** 協議記録の登録内容。counterpartName と summary は必須（取適法の記録として）。 */
    record RequestCommand(Long bpCompanyId, BigDecimal requestedAmount, String summary,
                          Long documentId, LocalDateTime negotiatedAt, String counterpartName,
                          BigDecimal currentAmount, Long contractId) {
    }

    /** 回答・結果の記録内容。AGREED は agreedAmount と resultSummary が必須。 */
    record RespondCommand(Long bpCompanyId, Long negotiationId, String status,
                          BigDecimal agreedAmount, String resultSummary) {
    }

    BpPriceNegotiation requestNegotiation(RequestCommand command);

    /** 旧経路互換。相手・協議日時は未設定で記録する（画面・APIは RequestCommand を使う）。 */
    BpPriceNegotiation requestNegotiation(Long bpCompanyId, BigDecimal requestedAmount, String summary, Long documentId);

    BpPriceNegotiation respondNegotiation(RespondCommand command);

    /** 旧経路互換。summary は結果内容（resultSummary）として記録する。 */
    BpPriceNegotiation respondNegotiation(Long negotiationId, String status, BigDecimal agreedAmount, String summary);

    List<BpPriceNegotiation> getNegotiationsByBpCompany(Long bpCompanyId);
}
