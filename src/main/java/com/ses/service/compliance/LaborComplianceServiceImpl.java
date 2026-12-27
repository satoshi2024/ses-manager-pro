package com.ses.service.compliance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.dto.compliance.ComplianceFinding;
import com.ses.dto.compliance.ContractComplianceDto;
import com.ses.dto.compliance.ContractTierDto;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.ComplianceFindingMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.service.SystemConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 派遣・準委任コンプライアンス検査サービス（既存 / FR-10系）。
 * check() は既存4 rule（TIER_EXCEEDED / DIRECT_COMMAND / DOUBLE_DISPATCH / SETTLEMENT_MISMATCH）の
 * golden fixtureどおりの出力を保つ。一方 findCurrentRisks()（/compliance の一覧）は
 * ComplianceRuleEngine の全ruleを評価する（#1079。旧4ruleだけでは派遣の指摘が一覧に出なかった）。
 * 永続化（t_compliance_finding upsert）は ComplianceRuleEngine が行う。
 */
@Service
@RequiredArgsConstructor
public class LaborComplianceServiceImpl implements LaborComplianceService {

    private static final List<String> ACTIVE_CONTRACT_STATUSES = List.of(
            com.ses.common.constant.StatusConstants.CONTRACT_ACTIVE,
            com.ses.common.constant.StatusConstants.CONTRACT_PREPARING);

    private final ContractMapper contractMapper;
    private final BpPaymentMapper bpPaymentMapper;
    private final EngineerMapper engineerMapper;
    private final ProjectMapper projectMapper;
    private final SystemConfigService systemConfigService;
    private final MessageSource messageSource;
    private final ComplianceFindingMapper complianceFindingMapper;

    /** 組織scope ∩ DataScope（#638）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.DataScopeService dataScopeService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    /** 全rule評価（#1079）。テストslice互換のため任意注入で、無ければ既存4ruleへ倒す。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ComplianceRuleEngine complianceRuleEngine;

    @Override
    public List<ComplianceFinding> check(Contract contract) {
        if (contract == null || contract.getId() == null) {
            return List.of();
        }
        Integer maxLayer = bpPaymentMapper.selectMaxLayerOrderByContractId(contract.getId());
        return evaluate(contract, maxLayer != null ? maxLayer : 0);
    }

    @Override
    public List<ContractComplianceDto> findCurrentRisks() {
        // 現在の「リスク一覧」はdesign §2のとおり、常時実行で算出する表示用のため、契約や勤怠の業務状態は変更しない。
        // 契約一覧と同じ実効母集団で絞る（#638）。絞らないと他部門の要員名・案件名・指摘が返る。
        java.util.Set<Long> allowedContractIds =
                com.ses.service.security.EffectiveScopeIds.isScoped(dataScopeService, organizationScopeService)
                        ? com.ses.service.security.EffectiveScopeIds.contractIds(
                                dataScopeService, organizationScopeService, java.time.LocalDate.now())
                        : null;
        if (allowedContractIds != null && allowedContractIds.isEmpty()) {
            return List.of();
        }
        LambdaQueryWrapper<Contract> contractQuery = new LambdaQueryWrapper<Contract>()
                .in(Contract::getStatus, ACTIVE_CONTRACT_STATUSES);
        if (allowedContractIds != null) {
            contractQuery.in(Contract::getId, allowedContractIds);
        }
        List<Contract> contracts = contractMapper.selectListForTenant(contractQuery,
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        if (contracts.isEmpty()) {
            return List.of();
        }
        Map<Long, Integer> tierByContract = bpPaymentMapper.selectMaxLayerOrderGroupedByContract().stream()
                .collect(Collectors.toMap(ContractTierDto::getContractId, ContractTierDto::getMaxLayer, (a, b) -> a));

        List<Long> engineerIds = contracts.stream().map(Contract::getEngineerId).filter(java.util.Objects::nonNull).distinct().toList();
        List<Long> projectIds = contracts.stream().map(Contract::getProjectId).filter(java.util.Objects::nonNull).distinct().toList();
        Map<Long, String> engineerNames = engineerIds.isEmpty() ? Map.of() : engineerMapper.selectBatchIds(engineerIds).stream()
                .collect(Collectors.toMap(Engineer::getId, Engineer::getFullName, (a, b) -> a));
        Map<Long, String> projectNames = projectIds.isEmpty() ? Map.of() : projectMapper.selectBatchIds(projectIds).stream()
                .collect(Collectors.toMap(Project::getId, Project::getProjectName, (a, b) -> a));

        // #431: 契約詳細の「コンプライアンス指摘」欄（t_compliance_finding）と対応ステータスを一致させるため、
        // 永続化済みfindingのstatusを契約+code+fingerprintで突き合わせる。未同期（再実行前）はnullのまま。
        List<Long> contractIds = contracts.stream().map(Contract::getId).distinct().toList();
        Map<String, com.ses.entity.ComplianceFinding> persistedByKey = complianceFindingMapper.selectList(
                        new LambdaQueryWrapper<com.ses.entity.ComplianceFinding>()
                                .in(com.ses.entity.ComplianceFinding::getContractId, contractIds)).stream()
                .collect(Collectors.toMap(
                        f -> f.getContractId() + "|" + f.getCode() + "|"
                                + (f.getConditionFingerprint() == null ? "" : f.getConditionFingerprint()),
                        f -> f, (a, b) -> a));

        boolean adminOrHr = TreatmentAccess.isAdminOrHr();
        List<ContractComplianceDto> result = new ArrayList<>();
        for (Contract c : contracts) {
            // 一覧は「ルール再実行」と同じ全ruleで評価し、保存済み指摘と食い違わせない（#1079）。
            // 永続化済みの対応ステータスは下で突き合わせる。評価はread-onlyで、ここでは保存しない。
            List<ComplianceFinding> findings = complianceRuleEngine != null
                    ? complianceRuleEngine.evaluate(c)
                    : evaluate(c, tierByContract.getOrDefault(c.getId(), 0));
            for (ComplianceFinding finding : findings) {
                com.ses.entity.ComplianceFinding persisted = persistedByKey.get(
                        c.getId() + "|" + finding.getCode() + "|"
                                + (finding.getConditionFingerprint() == null ? "" : finding.getConditionFingerprint()));
                if (persisted != null) {
                    finding.setStatus(persisted.getStatus());
                    // 例外承認の有効期限も一覧で確認できるよう補う（#844）。
                    finding.setExceptionExpiresAt(persisted.getExceptionExpiresAt());
                }
                ClientNoticeChangeRule.maskForViewer(finding, adminOrHr, messageSource);
            }
            if (findings.isEmpty()) {
                continue;
            }
            ContractComplianceDto dto = new ContractComplianceDto();
            dto.setContractId(c.getId());
            dto.setContractNo(c.getContractNo());
            dto.setEngineerName(engineerNames.get(c.getEngineerId()));
            dto.setProjectName(projectNames.get(c.getProjectId()));
            // 契約形態は表示言語の表示名で返す（DB格納値の日本語をそのまま出さない。#432）
            dto.setContractType(AbstractComplianceRule.localizedContractType(messageSource, c.getContractType()));
            dto.setFindings(findings);
            result.add(dto);
        }
        return result;
    }

    /**
     * 既存4 ruleをgolden fixtureの出力順で実行する。
     * rule有効化・message解決は各rule（AbstractComplianceRule）へ移管済みで、出力は従来と同一。
     */
    private List<ComplianceFinding> evaluate(Contract contract, int maxLayer) {
        ComplianceRuleContext context = ComplianceRuleContext.builder()
                .maxLayer(maxLayer)
                .build();
        List<ComplianceFinding> findings = new ArrayList<>();
        for (ComplianceRule rule : legacyRules()) {
            findings.addAll(rule.evaluate(contract, context));
        }
        return findings;
    }

    private List<ComplianceRule> legacyRules() {
        return List.of(
                new TierExceededRule(systemConfigService, messageSource),
                new DirectCommandRule(systemConfigService, messageSource),
                new DoubleDispatchRule(systemConfigService, messageSource),
                new SettlementMismatchRule(systemConfigService, messageSource));
    }
}
