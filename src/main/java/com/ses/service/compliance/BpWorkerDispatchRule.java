package com.ses.service.compliance;

import com.ses.dto.compliance.ComplianceFinding;
import com.ses.entity.Contract;
import com.ses.service.SystemConfigService;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * #1081: BP所属の要員を派遣する契約の指摘。
 * 派遣できるのは自社で雇用している人だけであり、BP要員には派遣の雇用条件も
 * 登録できないため、MISSING_WORKER_EMPLOYMENT だけでは直し方が分からない。
 * 新規登録・変更は契約保存側で拒否するが、既存契約や雇用形態の後変更でも
 * 気づけるよう指摘としても出す。
 */
@Component
public class BpWorkerDispatchRule extends AbstractComplianceRule {

    public static final String CODE = "BP_WORKER_DISPATCH";

    public BpWorkerDispatchRule(SystemConfigService systemConfigService, MessageSource messageSource) {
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
        if (context.engineer() != null && "BP".equals(context.engineer().getEmploymentType())) {
            return List.of(finding(context, CODE, contract.getId(), "bp-worker-dispatch", null));
        }
        return List.of();
    }
}
