package com.ses.service.compliance;

import com.ses.dto.compliance.ComplianceFinding;
import com.ses.entity.Contract;
import com.ses.entity.EngineerDispatchEmployment;
import com.ses.service.SystemConfigService;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

/**
 * #1021 HK-02 rule: 派遣契約の要員について、雇用条件（無期・有期の別、雇用契約期間）・
 * 生年月日・性別が未登録なら MISSING_WORKER_EMPLOYMENT を出す。
 * 正社員・契約社員といった雇用形態から無期・有期を推測しない。
 * 不足がある間は派遣元管理台帳と派遣先通知書の本番生成も止まる
 * （ComplianceWorkerSnapshotWriter）。
 */
@Component
public class MissingWorkerEmploymentRule extends AbstractComplianceRule {

    public static final String CODE = "MISSING_WORKER_EMPLOYMENT";

    public MissingWorkerEmploymentRule(SystemConfigService systemConfigService, MessageSource messageSource) {
        super(systemConfigService, messageSource);
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public boolean appliesTo(Contract contract) {
        return ComplianceWorkerSnapshotWriter.isDispatch(contract);
    }

    @Override
    protected List<ComplianceFinding> evaluateEnabled(Contract contract, ComplianceRuleContext context) {
        LocalDate dispatchStart = ComplianceWorkerSnapshotWriter.dispatchStart(contract, context.profile());
        LocalDate referenceDate = ComplianceWorkerSnapshotWriter.employmentReferenceDate(
                contract, context.profile(), LocalDate.now());
        EngineerDispatchEmployment employment = WorkerSnapshotAssembler.selectValidAt(
                context.dispatchEmployments(), referenceDate);
        WorkerSnapshotAssembler.Assessment assessment = WorkerSnapshotAssembler.assess(
                context.engineer(), employment, context.profile(), dispatchStart, referenceDate, null);
        if (assessment.complete()) {
            return List.of();
        }
        // 項目名も指摘の文と同じ表示言語で出す（#1900）
        String labels = assessment.missing().stream()
                .map(item -> messageSource.getMessage("compliance.finding.missingWorkerItem." + item.code(),
                        null, item.labelJa(), LocaleContextHolder.getLocale()))
                .collect(Collectors.joining(messageSource.getMessage(
                        "compliance.finding.itemSeparator", null, "、", LocaleContextHolder.getLocale())));
        return List.of(finding(context, CODE, contract.getId(),
                assessment.missingFingerprint(), null, labels));
    }
}
