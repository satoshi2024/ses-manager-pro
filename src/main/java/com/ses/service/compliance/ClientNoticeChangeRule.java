package com.ses.service.compliance;

import com.ses.dto.compliance.ComplianceFinding;
import com.ses.entity.Contract;
import com.ses.entity.DocumentDelivery;
import com.ses.entity.EngineerDispatchEmployment;
import com.ses.service.SystemConfigService;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 派遣先への変更通知の指摘（#1518）。
 * 最後に交付した派遣先通知書の無期・有期の別か60歳以上の別が、今の内容と違うときだけ1件出す。
 * 通知書を作り直して交付すると、最後の交付の内容が今と同じになり解消する。
 * 今の内容は帳票一覧の「交付後に内容が変わっています」と同じ組み立て（WorkerSnapshotAssembler）で作り、
 * 別の変更検知は持たない。交付済みの通知書が無い契約には出さない（未交付の指摘は別ruleが出す）。
 */
@Component
public class ClientNoticeChangeRule extends AbstractComplianceRule {

    public static final String CODE = "CLIENT_NOTICE_CHANGE_REQUIRED";

    public ClientNoticeChangeRule(SystemConfigService systemConfigService, MessageSource messageSource) {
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

    /** 最後に交付した派遣先通知書。 */
    static Optional<DocumentDelivery> latestNotice(List<DocumentDelivery> deliveries) {
        return deliveries.stream()
                .filter(d -> ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE.equals(d.getDocumentType())
                        && "DELIVERED".equals(d.getDeliveryStatus()))
                .max(Comparator.comparing(DocumentDelivery::getDeliveredAt,
                                Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(d -> d.getId() == null ? 0L : d.getId()));
    }

    @Override
    protected List<ComplianceFinding> evaluateEnabled(Contract contract, ComplianceRuleContext context) {
        if (context.deliveredNoticeWorker() == null) {
            return List.of();
        }
        LocalDate referenceDate = ComplianceWorkerSnapshotWriter.employmentReferenceDate(
                contract, context.profile(), LocalDate.now());
        EngineerDispatchEmployment employment = WorkerSnapshotAssembler.selectValidAt(
                context.dispatchEmployments(), referenceDate);
        List<String> changes = WorkerSnapshotAssembler.clientNoticeChanges(
                context.deliveredNoticeWorker(),
                WorkerSnapshotAssembler.assess(context.engineer(), employment, context.profile(),
                        ComplianceWorkerSnapshotWriter.dispatchStart(contract, context.profile()),
                        referenceDate, null).candidate());
        if (changes.isEmpty()) {
            return List.of();
        }
        String labels = changes.stream()
                .map(change -> messageSource.getMessage("compliance.finding.clientNoticeChange." + change,
                        null, change, LocaleContextHolder.getLocale()))
                .collect(Collectors.joining("、"));
        return List.of(finding(context, CODE, contract.getId(), String.join(",", changes), null, labels));
    }
}
