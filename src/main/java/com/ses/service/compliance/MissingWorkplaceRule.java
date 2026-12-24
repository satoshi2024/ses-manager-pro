package com.ses.service.compliance;

import com.ses.dto.compliance.ComplianceFinding;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.service.SystemConfigService;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * #1083: 派遣契約の就業事業所が未設定なら WORKPLACE_MISSING を出す。
 * 画面の表示名と文言はあったが、このコードを出すルールが無かった。
 * 就業事業所が無いと抵触日の計算も法定帳票の本番生成もできない。
 */
@Component
public class MissingWorkplaceRule extends AbstractComplianceRule {

    public static final String CODE = "WORKPLACE_MISSING";

    public MissingWorkplaceRule(SystemConfigService systemConfigService, MessageSource messageSource) {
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
        ContractComplianceProfile profile = context.profile();
        if (profile == null || profile.getWorkplaceId() == null) {
            return List.of(finding(context, CODE, contract.getId(), "workplace", null));
        }
        return List.of();
    }
}
