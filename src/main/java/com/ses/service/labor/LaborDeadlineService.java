package com.ses.service.labor;

import com.ses.dto.labor.LaborConversionRequest;
import com.ses.dto.labor.LaborDeadlineDto;
import com.ses.dto.labor.LaborDecisionRequest;
import com.ses.entity.LaborContractDecision;
import com.ses.entity.LaborConversionApplication;

import java.time.LocalDate;
import java.util.List;

/** 雇用契約の期限・更新判断・無期転換（#1259 MR-06）。 */
public interface LaborDeadlineService {

    List<LaborDeadlineDto> list(Integer withinDays, Boolean noticeRequiredOnly,
                                Boolean conversionOnly, Boolean undeliveredOnly, LocalDate today);

    LaborContractDecision saveDecision(LaborDecisionRequest request);

    List<LaborContractDecision> listDecisions(Long laborConditionId);

    /** 期限一覧と同じ取り方の「今の契約に付いた最新の判断」。無ければ null。 */
    LaborContractDecision latestDecision(Long laborConditionId);

    LaborConversionApplication applyConversion(LaborConversionRequest request);

    List<LaborConversionApplication> listConversions();

    /** 90・60・45日前の通知。段階ごとに1回だけ、判断を記録すると止まる。 */
    int runDeadlineReminders(LocalDate today);
}
