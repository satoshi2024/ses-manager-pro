package com.ses.service.labor;

import com.ses.dto.labor.LaborNoticeDto;
import com.ses.dto.labor.LaborNoticeGenerateRequest;

import java.time.LocalDate;
import java.util.List;

/** 労働条件通知書の生成・交付・受領（#1258 MR-05）。 */
public interface LaborNoticeService {

    LaborNoticeDto generateAndDeliver(Long laborConditionId, LaborNoticeGenerateRequest request);

    List<LaborNoticeDto> listForCondition(Long laborConditionId);

    List<LaborNoticeDto> listForPerson(Long engineerId, Long candidateId);

    byte[] download(Long deliveryId);

    /** 担当者が受け取りを記録する（候補者・書面交付など）。繰り返しても変わらない。 */
    LaborNoticeDto recordReceipt(Long deliveryId, LocalDate receivedDate, String note);

    /** 本人が「受け取りました」を押す。同意ではなく受領の記録。繰り返しても変わらない。 */
    LaborNoticeDto confirmOwnReceipt(Long engineerId, Long deliveryId);

    /** 渡し漏れ通知（契約を結ぶ日の7日前・当日・翌日など）。段階ごとに1回だけ。 */
    int runUndeliveredReminders(LocalDate today);
}
