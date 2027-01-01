package com.ses.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.dto.proposal.ProposalKanbanDto;
import com.ses.entity.Proposal;
import com.ses.entity.ProposalHistory;
import com.ses.common.exception.BusinessException;
import com.ses.mapper.ProposalMapper;
import com.ses.mapper.ProposalHistoryMapper;
import com.ses.service.EngineerStatusService;
import com.ses.service.ProposalService;
import com.ses.service.ContractService;
import com.ses.service.NotificationService;
import com.ses.entity.Contract;
import com.ses.common.util.SecurityUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 提案サービス実装
 */
@Service
@RequiredArgsConstructor
public class ProposalServiceImpl extends ServiceImpl<ProposalMapper, Proposal> implements ProposalService {

    private final ProposalHistoryMapper proposalHistoryMapper;
    private final EngineerStatusService engineerStatusService;
    private final ContractService contractService;
    private final NotificationService notificationService;
    private final com.ses.mapper.ProjectPositionMapper positionMapper;
    private final com.ses.service.skillsheet.SkillSheetGenerator skillSheetGenerator;
    private final com.ses.service.FileStorageService fileStorageService;
    private final com.ses.service.ai.ProposalRuleScoreCalculator ruleScoreCalculator;

    @org.springframework.beans.factory.annotation.Autowired
    @org.springframework.context.annotation.Lazy
    private com.ses.service.security.DataScopeService dataScopeService;

    @org.springframework.beans.factory.annotation.Autowired
    @org.springframework.context.annotation.Lazy
    private com.ses.service.security.ProjectAccessService projectAccessService;

    @org.springframework.beans.factory.annotation.Autowired
    private com.ses.mapper.ProjectMapper projectMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.ai.AiOutcomeService> aiOutcomeService;

    /** 取引停止BPの新規提案除外（#1142）。未配線の単体テストでは判定を省く（本番では配線される）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.EngineerBpAffiliationMapper engineerBpAffiliationMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.BpCompanyMapper bpCompanyMapper;

    /** 休職中の新規提案除外（#1160）。未配線の単体テストでは判定を省く。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.lifecycle.EngineerOnLeaveResolver onLeaveResolver;

    private void assertEngineerNotOnLeave(Proposal proposal) {
        if (onLeaveResolver == null || proposal == null || proposal.getEngineerId() == null) {
            return;
        }
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.getExplicitTenantId();
        if (tenantId == null) {
            tenantId = SecurityUtils.currentTenantId();
        }
        if (tenantId != null && onLeaveResolver.isOnLeave(tenantId, proposal.getEngineerId())) {
            throw BusinessException.of(400, "error.proposal.engineerOnLeave");
        }
    }

    /**
     * 押し間違いで進めた時に直せるよう、選考中の段階は前の段階へも戻せる（#1754）。
     * 成約は契約の下書きを作り、見送りは要員の状態を戻すため、どちらも終わりの状態のままにする。
     */
    private static final Map<String, Set<String>> ALLOWED = Map.of(
        "書類選考中", Set.of("一次面接", "見送り"),
        "一次面接",   Set.of("二次面接", "結果待ち", "見送り", "書類選考中"),
        "二次面接",   Set.of("結果待ち", "見送り", "一次面接"),
        "結果待ち",   Set.of("成約", "見送り", "二次面接", "一次面接"),
        "成約", Set.of(),
        "見送り", Set.of()
    );

    /** staffing-capacity-planning: ポジション紐付けは案件配下の実在ポジションに限定する。 */
    @Override
    public boolean updateById(Proposal entity) {
        validatePosition(entity);
        applyRuleMatchScore(entity, true);
        return super.updateById(entity);
    }

    /**
     * #724 AI-02: {@code ai_match_score} は<b>提案時点</b>の規則スコアの保存列であり、
     * 画面から送られた値は使わない。作成時に要員×案件で計算し、更新では要員・案件の
     * 組が変わった時だけ再計算する。状態変更のたびに現在のスキル・単価で計算し直すと、
     * 成約時点のスコアが提案時点の値から変わってしまうため、組が同じ更新では既存値を保つ
     * （画面値では上書きしない）。既存値が無い行（旧データ等）は組が同じでも計算して埋める。
     * 計算できない（要員・案件が無い）場合は画面値を保存せず null にする
     * （更新時は not_null 戦略で既存値を保つ）。
     */
    private void applyRuleMatchScore(Proposal proposal, boolean loadExistingIds) {
        Long engineerId = proposal.getEngineerId();
        Long projectId = proposal.getProjectId();
        if (loadExistingIds && proposal.getId() != null) {
            Proposal existing = this.baseMapper.selectById(proposal.getId());
            if (existing != null) {
                if (engineerId == null) engineerId = existing.getEngineerId();
                if (projectId == null) projectId = existing.getProjectId();
                boolean samePair = java.util.Objects.equals(engineerId, existing.getEngineerId())
                        && java.util.Objects.equals(projectId, existing.getProjectId());
                if (samePair && existing.getAiMatchScore() != null) {
                    proposal.setAiMatchScore(existing.getAiMatchScore());
                    return;
                }
            }
        }
        proposal.setAiMatchScore(ruleScoreCalculator.calculate(engineerId, projectId)
                .map(score -> java.math.BigDecimal.valueOf(score.getTotalScore()))
                .orElse(null));
    }

    /**
     * 取引停止中のBP会社に所属する要員の新規提案は受け付けない（#1142。
     * 仕様「取引停止は新規提案/発注選択から除外する」）。候補一覧（autocomplete）は
     * 既にACTIVE限定だが、要員を直接選ぶ提案作成でも止める。
     */
    private void assertBpNotSuspendedForNewProposal(Proposal proposal) {
        if (engineerBpAffiliationMapper == null || bpCompanyMapper == null
                || proposal == null || proposal.getEngineerId() == null) {
            return;
        }
        java.time.LocalDate today = java.time.LocalDate.now();
        com.ses.entity.EngineerBpAffiliation affiliation = engineerBpAffiliationMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.ses.entity.EngineerBpAffiliation>()
                        .eq(com.ses.entity.EngineerBpAffiliation::getEngineerId, proposal.getEngineerId())
                        .le(com.ses.entity.EngineerBpAffiliation::getValidFrom, today)
                        .and(w -> w.isNull(com.ses.entity.EngineerBpAffiliation::getValidTo)
                                .or().ge(com.ses.entity.EngineerBpAffiliation::getValidTo, today))
                        .orderByDesc(com.ses.entity.EngineerBpAffiliation::getValidFrom)
                        .orderByDesc(com.ses.entity.EngineerBpAffiliation::getId)
                        .last("LIMIT 1"));
        if (affiliation == null || affiliation.getBpCompanyId() == null) {
            return;
        }
        com.ses.entity.BpCompany company = bpCompanyMapper.selectById(affiliation.getBpCompanyId());
        if (company != null && "SUSPENDED".equalsIgnoreCase(company.getStatus())) {
            throw BusinessException.of(400, "error.proposal.bpCompanySuspended");
        }
    }

    private void validatePosition(Proposal proposal) {
        if (proposal.getPositionId() == null) {
            return;
        }
        com.ses.entity.ProjectPosition position = positionMapper.selectById(proposal.getPositionId());
        if (position == null) {
            throw BusinessException.of(404, "error.staffing.positionNotFound");
        }
        if (proposal.getProjectId() != null
                && !java.util.Objects.equals(position.getProjectId(), proposal.getProjectId())) {
            throw BusinessException.of(400, "error.staffing.positionProjectMismatch");
        }
    }

    @Override
    public List<ProposalKanbanDto> getKanbanList() {
        return this.baseMapper.selectKanbanList();
    }

    @Override
    public com.baomidou.mybatisplus.extension.plugins.pagination.Page<ProposalKanbanDto> getKanbanPage(String status, Long current, Long size, String keyword) {
        // status / keyword / データスコープを SQL WHERE へ下し、全件 selectKanbanList + subList を禁止する。
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<ProposalKanbanDto> page =
                com.ses.common.util.PageUtils.safePage(current == null ? 1L : current, size == null ? 20L : size, 20L, 100L);
        java.util.Collection<Long> allowedIds = null;
        if (dataScopeService != null && dataScopeService.isScoped()) {
            allowedIds = dataScopeService.allowedProposalIds();
        }
        String statusFilter = (status == null || status.isBlank()) ? null : status.trim();
        String keywordFilter = (keyword == null || keyword.isBlank()) ? null : keyword.trim();
        return this.baseMapper.selectKanbanPage(page, statusFilter, keywordFilter, allowedIds);
    }

    /**
     * 提案の新規作成。
     * 保存に加えて、Bench中の要員を「提案中」へ連動させる。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean save(Proposal proposal) {
        assertEngineerNotOnLeave(proposal);
        assertBpNotSuspendedForNewProposal(proposal);
        validatePosition(proposal);
        applyRuleMatchScore(proposal, false);
        if (proposal.getStatus() == null || proposal.getStatus().isBlank()) {
            proposal.setStatus("書類選考中");
        } else if (!"書類選考中".equals(proposal.getStatus())) {
            throw BusinessException.of("error.proposal.statusTransitionInvalid", "新規", proposal.getStatus());
        }
        proposal.setProposedAt(LocalDateTime.now());
        proposal.setProposedBy(SecurityUtils.currentUserId());

        boolean result;
        try {
            result = super.save(proposal);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            if (e.getMessage() != null && e.getMessage().contains("uk_proposal_active_engineer_project")) {
                throw com.ses.common.exception.BusinessException.of(409, "error.proposal.alreadyProposed");
            }
            throw e;
        }

        if (result && proposal.getEngineerId() != null) {
            engineerStatusService.onProposalCreated(proposal.getEngineerId());
        }
        if (result) {
            recordOutcome(svc -> svc.onProposalSaved(proposal));
        }
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void changeStatus(Long id, String newStatus) {
        Proposal proposal = this.baseMapper.selectByIdForUpdate(id);
        if (proposal == null) {
            throw BusinessException.of("error.proposal.notFound");
        }
        if (dataScopeService != null) {
            if (proposal.getEngineerId() != null) {
                dataScopeService.assertAllowedEngineer(proposal.getEngineerId());
            }
            if (proposal.getProjectId() != null && dataScopeService.isScoped()) {
                projectAccessService.assertViewable(proposal.getProjectId());
            }
        }
        
        String oldStatus = proposal.getStatus();
        if (!ALLOWED.getOrDefault(oldStatus, Set.of()).contains(newStatus)) {
            throw BusinessException.of("error.proposal.statusTransitionInvalid", oldStatus, newStatus);
        }
        
        // 提案ステータスの更新
        proposal.setStatus(newStatus);
        if ("成約".equals(newStatus) || "見送り".equals(newStatus)) {
            proposal.setClosedAt(LocalDateTime.now());
        }
        // 状態変更も版CASで書く。並行編集で版が進んでいれば履歴だけ残さず409で全体を戻す（#1696）。
        if (!this.updateById(proposal)) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }

        // 提案履歴の作成
        ProposalHistory history = new ProposalHistory();
        history.setProposalId(id);
        history.setFromStatus(oldStatus);
        history.setToStatus(newStatus);
        history.setChangedAt(LocalDateTime.now());
        history.setChangedBy(SecurityUtils.currentUserId());
        history.setRemarks("ステータス変更");
        proposalHistoryMapper.insert(history);
        
        if ("見送り".equals(newStatus)) {
            engineerStatusService.releaseIfIdle(proposal.getEngineerId());
        }

        // 成約時: 契約ドラフト(準備中)を同一トランザクションで自動生成し、確認を促す通知を発行する。
        // トランザクション失敗時は成約遷移ごとロールバックされる。
        if ("成約".equals(newStatus)) {
            Contract draft = contractService.createDraftFromProposal(proposal);
            boolean unattributed = draft.getSalesUserId() == null;
            String msgKey = unattributed
                    ? "notification.msg.CONTRACT_DRAFT_UNATTRIBUTED"
                    : "notification.msg.CONTRACT_DRAFT";
            notificationService.publishToUser(
                    draft.getSalesUserId(),
                    "CONTRACT_DRAFT",
                    "契約ドラフト作成",
                    "[\"" + msgKey + "\", \"" + draft.getContractNo() + "\"]",
                    com.ses.common.constant.NotificationLinks.contract(draft.getId()),
                    "contract-draft:" + proposal.getId());
        }
        recordOutcome(svc -> svc.onProposalStatusChanged(proposal));
    }

    private void recordOutcome(java.util.function.Consumer<com.ses.service.ai.AiOutcomeService> action) {
        if (aiOutcomeService == null) {
            return;
        }
        com.ses.service.ai.AiOutcomeService svc = aiOutcomeService.getIfAvailable();
        if (svc != null) {
            action.accept(svc);
        }
    }

    /**
     * 見送りの提案を削除する（#1753）。誤登録・試しの登録を一覧から消すためのもので、行と履歴は論理削除で残す。
     * 選考中と成約は消さない。契約・見積・面談が元の提案として参照している間も消さず、理由を返す。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteClosed(Long id) {
        Proposal proposal = this.baseMapper.selectByIdForUpdate(id);
        if (proposal == null) {
            throw BusinessException.of(404, "error.proposal.notFound");
        }
        if (!"見送り".equals(proposal.getStatus())) {
            throw BusinessException.of(400, "error.proposal.deleteNotRejected");
        }
        long contracts = this.baseMapper.countContractsOfProposal(id);
        if (contracts > 0) {
            throw BusinessException.of(400, "error.proposal.deleteHasContracts", contracts);
        }
        long quotations = this.baseMapper.countQuotationsOfProposal(id);
        if (quotations > 0) {
            throw BusinessException.of(400, "error.proposal.deleteHasQuotations", quotations);
        }
        // 提案が消えると、つながった面談を開くことも取り消すこともできなくなる。
        long interviews = this.baseMapper.countInterviewsOfProposal(id);
        if (interviews > 0) {
            throw BusinessException.of(400, "error.proposal.deleteHasInterviews", interviews);
        }
        if (this.baseMapper.deleteById(id) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    @Override
    public List<ProposalKanbanDto> findActiveDuplicates(Long engineerId, Long customerId, Long excludeId) {
        if (dataScopeService != null && dataScopeService.isScoped()) {
            dataScopeService.assertAllowedEngineer(engineerId);
            dataScopeService.assertAllowedCustomer(customerId);
        }
        return selectActiveDuplicates(engineerId, customerId, excludeId);
    }

    @Override
    public List<ProposalKanbanDto> findActiveDuplicatesForProject(Long engineerId, Long projectId, Long excludeId) {
        if (dataScopeService != null && dataScopeService.isScoped()) {
            dataScopeService.assertAllowedEngineer(engineerId);
            projectAccessService.assertViewable(projectId);
        }
        com.ses.entity.Project project = projectMapper.selectById(projectId);
        return project == null || project.getCustomerId() == null ? List.of()
                : selectActiveDuplicates(engineerId, project.getCustomerId(), excludeId);
    }

    private List<ProposalKanbanDto> selectActiveDuplicates(Long engineerId, Long customerId, Long excludeId) {
        return this.baseMapper.selectActiveDuplicates(engineerId, customerId, excludeId, com.ses.common.constant.StatusConstants.PROPOSAL_ACTIVE_STATUSES);
    }

    @Override
    public List<ProposalKanbanDto> getProposalHistory(Long engineerId) {
        // 自分の要員を範囲外の顧客の案件へ提案できるため、カンバンと同じく要員の範囲だけで絞る（#1505）。
        if (dataScopeService != null && dataScopeService.isScoped()) {
            dataScopeService.assertAllowedEngineer(engineerId);
        }
        return this.baseMapper.selectProposalHistory(engineerId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String exportAndSaveSkillSheet(Long proposalId, boolean anonymize, String template, String format) {
        com.ses.dto.skillsheet.SkillSheetOptions options = new com.ses.dto.skillsheet.SkillSheetOptions();
        options.setAnonymize(anonymize);
        if (template != null) {
            options.setTemplate(template);
        }
        return exportAndSaveSkillSheet(proposalId, options, format);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String exportAndSaveSkillSheet(Long proposalId,
                                          com.ses.dto.skillsheet.SkillSheetOptions options, String format) {
        Proposal proposal = getById(proposalId);
        if (proposal == null) {
            throw BusinessException.of(404, "error.proposal.notFound");
        }
        if (proposal.getEngineerId() == null) {
            throw BusinessException.of(400, "error.proposal.noEngineer");
        }

        if (options == null) {
            options = new com.ses.dto.skillsheet.SkillSheetOptions();
        }

        byte[] data;
        String ext;
        if ("EXCEL".equalsIgnoreCase(format)) {
            data = skillSheetGenerator.generateExcel(proposal.getEngineerId(), options);
            ext = "xlsx";
        } else {
            data = skillSheetGenerator.generatePdf(proposal.getEngineerId(), options);
            ext = "pdf";
        }

        String originalName = "skillsheet-" + proposal.getEngineerId() + "." + ext;
        com.ses.dto.file.StoredFile storedFile = fileStorageService.store(
                data, originalName, com.ses.common.enums.FileKind.SKILL_SHEET);

        // #1687: 生成中に別の操作で変わった status・単価・メール文・備考等を、読取時点の
        // 古い行全体で書き戻さない。書くのは skill_sheet_path（と更新日時）だけにする。
        int updated = this.baseMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Proposal>()
                        .eq("id", proposalId)
                        .eq("deleted_flag", 0)
                        .set("skill_sheet_path", storedFile.getStoredName())
                        .setSql("version = version + 1")
                        .set("updated_at", LocalDateTime.now()));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        return storedFile.getStoredName();
    }
}



