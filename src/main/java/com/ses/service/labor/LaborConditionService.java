package com.ses.service.labor;

import com.ses.dto.labor.LaborConditionDto;
import com.ses.dto.labor.LaborConditionListDto;
import com.ses.dto.labor.LaborConditionSaveRequest;
import com.ses.entity.LaborConditionTemplate;

import java.time.LocalDate;
import java.util.List;

/** 労働条件台帳（#1257 MR-04）。 */
public interface LaborConditionService {

    LaborConditionListDto list(Long engineerId, Long candidateId, LocalDate asOf, Boolean undeliveredOnly);

    LaborConditionDto get(Long id);

    LaborConditionDto create(LaborConditionSaveRequest request);

    LaborConditionDto updateDraft(Long id, LaborConditionSaveRequest request);

    LaborConditionDto confirm(Long id, Integer version);

    void deleteDraft(Long id, Integer version);

    /** 前の版を写した新しい下書きを作る（理由必須）。 */
    LaborConditionDto copyAsNewDraft(Long id, String revisionReason, LocalDate effectiveFrom);

    List<LaborConditionTemplate> listTemplates(Long legalEntityId);

    LaborConditionTemplate saveTemplate(LaborConditionTemplate template);

    void deleteTemplate(Long id, Integer version);
}
