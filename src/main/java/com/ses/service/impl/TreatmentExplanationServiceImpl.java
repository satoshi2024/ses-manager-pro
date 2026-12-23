package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.entity.TreatmentExplanationHistory;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.TreatmentExplanationHistoryMapper;
import com.ses.service.compliance.ComplianceTenantResolver;
import com.ses.service.compliance.TreatmentAccess;
import com.ses.service.compliance.TreatmentDocumentRegistrar;
import com.ses.service.security.DataScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.util.List;

/**
 * 待遇の説明の記録（#1026、派遣法31条の2第4・5項）。
 * 管理者とHRだけ。追記専用で、訂正は訂正対象と理由を持つ
 * 新しい行を足す（元の行は書き換えない）。
 * 使った資料は文書台帳（TREATMENT_EXPLANATION_MATERIAL）へ入れる。
 */
@Service
@RequiredArgsConstructor
public class TreatmentExplanationServiceImpl {

    private final TreatmentExplanationHistoryMapper historyMapper;
    private final EngineerMapper engineerMapper;
    private final ContractMapper contractMapper;
    private final DataScopeService dataScopeService;
    private final TreatmentDocumentRegistrar documentRegistrar;
    private final ComplianceTenantResolver tenantResolver;

    public List<TreatmentExplanationHistory> list(Long engineerId) {
        TreatmentAccess.assertAdminOrHr();
        requireEngineer(engineerId);
        return historyMapper.selectList(new LambdaQueryWrapper<TreatmentExplanationHistory>()
                .eq(TreatmentExplanationHistory::getTenantId, tenantId())
                .eq(TreatmentExplanationHistory::getEngineerId, engineerId)
                .orderByAsc(TreatmentExplanationHistory::getRequestedDate)
                .orderByAsc(TreatmentExplanationHistory::getId));
    }

    @Transactional(rollbackFor = Exception.class)
    public TreatmentExplanationHistory create(Long engineerId, Long contractId,
                                              LocalDate requestedDate, LocalDate explainedDate,
                                              String explainerName, String content,
                                              MultipartFile materialFile) {
        requireOwnContract(engineerId, contractId);
        return append(engineerId, contractId, requestedDate, explainedDate,
                explainerName, content, materialFile, null, null);
    }

    /**
     * 訂正は元の行を書き換えず、訂正対象と理由を持つ新しい行を足す。
     * 1つの記録への訂正は1件だけで、もう一度直すときは最新の訂正の行を訂正する。
     */
    @Transactional(rollbackFor = Exception.class)
    public TreatmentExplanationHistory correct(Long engineerId, Long historyId,
                                               LocalDate requestedDate, LocalDate explainedDate,
                                               String explainerName, String content,
                                               String correctionReason,
                                               MultipartFile materialFile) {
        TreatmentAccess.assertAdminOrHr();
        requireEngineer(engineerId);
        TreatmentExplanationHistory original = historyId == null ? null
                : historyMapper.selectOne(new LambdaQueryWrapper<TreatmentExplanationHistory>()
                        .eq(TreatmentExplanationHistory::getTenantId, tenantId())
                        .eq(TreatmentExplanationHistory::getEngineerId, engineerId)
                        .eq(TreatmentExplanationHistory::getId, historyId));
        if (original == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (!StringUtils.hasText(correctionReason)) {
            throw BusinessException.of(400, "treatmentExplanation.error.correctionReasonRequired");
        }
        if (historyMapper.selectCount(new LambdaQueryWrapper<TreatmentExplanationHistory>()
                .eq(TreatmentExplanationHistory::getTenantId, tenantId())
                .eq(TreatmentExplanationHistory::getCorrectionOfId, original.getId())) > 0) {
            throw BusinessException.of(409, "treatmentExplanation.error.alreadyCorrected");
        }
        return append(engineerId, original.getContractId(),
                requestedDate == null ? original.getRequestedDate() : requestedDate,
                explainedDate, explainerName, content, materialFile,
                original.getId(), correctionReason.trim());
    }

    private TreatmentExplanationHistory append(Long engineerId, Long contractId,
                                               LocalDate requestedDate, LocalDate explainedDate,
                                               String explainerName, String content,
                                               MultipartFile materialFile,
                                               Long correctionOfId, String correctionReason) {
        TreatmentAccess.assertAdminOrHr();
        requireEngineer(engineerId);
        if (requestedDate == null) {
            throw BusinessException.of(400, "treatmentExplanation.error.requestedDateRequired");
        }
        if (explainedDate != null && explainedDate.isBefore(requestedDate)) {
            throw BusinessException.of(400, "treatmentExplanation.error.dateOrder");
        }
        TreatmentExplanationHistory history = new TreatmentExplanationHistory();
        history.setTenantId(tenantId());
        history.setEngineerId(engineerId);
        history.setContractId(contractId);
        history.setRequestedDate(requestedDate);
        history.setExplainedDate(explainedDate);
        history.setExplainerName(StringUtils.hasText(explainerName) ? explainerName.trim() : null);
        history.setContent(StringUtils.hasText(content) ? content.trim() : null);
        history.setCorrectionOfId(correctionOfId);
        history.setCorrectionReason(correctionReason);
        history.setRecordedBy(SecurityUtils.currentUserId());
        if (materialFile != null && !materialFile.isEmpty()) {
            TreatmentDocumentRegistrar.Registered registered = documentRegistrar.register(
                    "TREATMENT_EXPLANATION_MATERIAL", "INTERNAL", "待遇説明資料",
                    explainedDate == null ? requestedDate : explainedDate,
                    "ENGINEER", engineerId, materialFile);
            history.setMaterialDocumentId(registered.documentId());
            history.setMaterialFileName(registered.fileName());
        }
        try {
            historyMapper.insert(history);
        } catch (DuplicateKeyException e) {
            // 同時に訂正された場合は correction_of_id の一意制約（V246）で1件に限る。
            throw BusinessException.of(409, "treatmentExplanation.error.alreadyCorrected");
        }
        return historyMapper.selectById(history.getId());
    }

    /** 契約を指定するなら、その要員の契約でなければならない。 */
    private void requireOwnContract(Long engineerId, Long contractId) {
        TreatmentAccess.assertAdminOrHr();
        requireEngineer(engineerId);
        if (contractId == null) {
            return;
        }
        Contract contract = contractMapper.selectByIdForTenant(contractId, tenantId());
        if (contract == null || !engineerId.equals(contract.getEngineerId())) {
            throw BusinessException.of(400, "treatmentExplanation.error.contractMismatch");
        }
        dataScopeService.assertAllowedContract(contractId);
    }

    private Engineer requireEngineer(Long engineerId) {
        dataScopeService.assertAllowedEngineer(engineerId);
        Engineer engineer = engineerId == null ? null : engineerMapper.selectById(engineerId);
        if (engineer == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return engineer;
    }

    private String tenantId() {
        return tenantResolver.currentTenantId();
    }
}
