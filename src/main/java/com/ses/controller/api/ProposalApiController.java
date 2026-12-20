package com.ses.controller.api;

import com.ses.dto.proposal.ProposalKanbanDto;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.service.CustomerService;
import com.ses.service.EngineerService;
import com.ses.service.MailService;
import com.ses.dto.mail.MailDispatchResult;
import com.ses.service.ProjectService;
import com.ses.service.ProposalService;
import com.ses.service.OpportunityService;
import com.ses.entity.Opportunity;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import com.ses.common.result.ApiResult;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Proposal;
import com.ses.dto.common.StatusChangeRequest;
import jakarta.validation.Valid;

/**
 * 提案APIコントローラー
 */
@RestController
@RequestMapping("/api/proposals")
@RequiredArgsConstructor
public class ProposalApiController {

    private final ProposalService proposalService;
    private final OpportunityService opportunityService;
    private final EngineerService engineerService;
    private final ProjectService projectService;
    private final CustomerService customerService;
    private final MailService mailService;
    private final com.ses.service.security.DataScopeService dataScopeService;
    private final com.ses.service.security.OrganizationScopeService organizationScopeService;
    private final com.ses.service.security.CrmScopeService crmScopeService;

    /** 主担当表示用（#210）。未配線の場合は旧列のまま使う。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.CustomerContactMapper customerContactMapper;

    @lombok.Data
    public static class SkillSheetExportRequest {
        private boolean anonymize;
        private String template;
        private String format; // "PDF" or "EXCEL"
        // 年齢・性別・最寄駅は出力時に選択された場合だけ出す（既定は出さない。#830）
        private boolean includeAge;
        private boolean includeGender;
        private boolean includeNearestStation;
    }

    /**
     * かんばんリスト取得
     *
     * @return 提案かんばんDTOリスト
     */
    @GetMapping("/{id}")
    public ApiResult<com.ses.dto.proposal.ProposalQuotationPresetDto> getPreset(@PathVariable Long id) {
        Proposal p = proposalService.getById(id);
        if (p == null) {
            throw BusinessException.of(404, "error.proposal.notFound");
        }
        if (dataScopeService.isScoped()) {
            java.util.Set<Long> allowed = dataScopeService.allowedProposalIds();
            if (!allowed.contains(p.getId())) {
                throw BusinessException.of(404, "error.scope.notFound");
            }
        }
        com.ses.dto.proposal.ProposalQuotationPresetDto dto = new com.ses.dto.proposal.ProposalQuotationPresetDto();
        dto.setId(p.getId());
        dto.setEngineerId(p.getEngineerId());
        dto.setProjectId(p.getProjectId());
        dto.setProposedUnitPrice(p.getProposedUnitPrice());
        Project proj = projectService.getById(p.getProjectId());
        if (proj != null) {
            dto.setCustomerId(proj.getCustomerId());
            dto.setProjectName(proj.getProjectName());
        }
        return ApiResult.success(dto);
    }

    @GetMapping("/kanban")
    public ApiResult<List<ProposalKanbanDto>> getKanbanList() {
        List<ProposalKanbanDto> list = proposalService.getKanbanList();
        // データスコープ: 営業ロール制限時は自分∪担当要員の提案のみ（カンバンは非ページングのためJava側で絞る）。
        if (dataScopeService.isScoped()) {
            java.util.Set<Long> allowed = dataScopeService.allowedProposalIds();
            list = list.stream().filter(p -> allowed.contains(p.getId())).collect(java.util.stream.Collectors.toList());
        }
        return ApiResult.success(list);
    }

    @GetMapping("/kanban/page")
    public ApiResult<com.baomidou.mybatisplus.extension.plugins.pagination.Page<ProposalKanbanDto>> getKanbanPage(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long current,
            @RequestParam(required = false) Long size,
            @RequestParam(required = false) String keyword) {
        return ApiResult.success(proposalService.getKanbanPage(status, current, size, keyword));
    }

    /**
     * ステータス変更
     *
     * @param id 提案ID
     * @param request body (ステータスを含む)
     * @return 結果
     */
    @PutMapping("/{id}/status")
    public ApiResult<Boolean> changeStatus(@PathVariable Long id, @Valid @RequestBody StatusChangeRequest request) {
        if (dataScopeService.isScoped() && !dataScopeService.allowedProposalIds().contains(id)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        proposalService.changeStatus(id, request.getStatus());
        return ApiResult.success(true);
    }

    /**
     * 新規提案
     */
    @PostMapping
    public ApiResult<Boolean> save(@Valid @RequestBody Proposal proposal) {
        com.ses.common.util.EntityProtectUtil.protectForCreate(proposal);
        // 参照する要員・案件が担当スコープ内であることを検証する（担当外ID参照の登録IDOR防止 / R3R-32）。
        if (dataScopeService.isScoped()) {
            if (proposal.getEngineerId() != null) dataScopeService.assertAllowedEngineer(proposal.getEngineerId());
            if (proposal.getProjectId() != null) dataScopeService.assertAllowedProject(proposal.getProjectId());
        }
        validateSourceOpportunity(proposal);
        return ApiResult.success(proposalService.save(proposal));
    }

    /**
     * 提案更新
     */
    @PutMapping("/{id}")
    public ApiResult<Boolean> update(@PathVariable Long id, @Valid @RequestBody Proposal proposal) {
        if (dataScopeService.isScoped() && !dataScopeService.allowedProposalIds().contains(id)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (dataScopeService.isScoped()) {
            if (proposal.getEngineerId() != null) dataScopeService.assertAllowedEngineer(proposal.getEngineerId());
            if (proposal.getProjectId() != null) dataScopeService.assertAllowedProject(proposal.getProjectId());
        }
        validateSourceOpportunity(proposal);
        com.ses.common.util.EntityProtectUtil.protectForUpdate(proposal);
        proposal.setId(id);
        return ApiResult.success(proposalService.updateById(proposal));
    }

    /**
     * 提案詳細取得
     */
    @GetMapping("/{id}/detail")
    public ApiResult<Proposal> getDetail(@PathVariable Long id) {
        if (dataScopeService.isScoped() && !dataScopeService.allowedProposalIds().contains(id)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        Proposal proposal = proposalService.getById(id);
        if (proposal == null) {
            throw BusinessException.of(404, "error.proposal.notFound");
        }
        return ApiResult.success(proposal);
    }

    /**
     * スキルシート出力・保存
     */
    @PostMapping("/{id}/skill-sheet/export")
    public ApiResult<String> exportSkillSheet(@PathVariable Long id, @RequestBody SkillSheetExportRequest req) {
        if (dataScopeService.isScoped() && !dataScopeService.allowedProposalIds().contains(id)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        Proposal proposal = proposalService.getById(id);
        if (proposal == null) {
            throw BusinessException.of(404, "error.proposal.notFound");
        }
        if (proposal.getEngineerId() == null) {
            throw BusinessException.of(400, "error.proposal.noEngineer");
        }
        assertEngineerVisible(proposal.getEngineerId());

        com.ses.dto.skillsheet.SkillSheetOptions options = new com.ses.dto.skillsheet.SkillSheetOptions();
        options.setAnonymize(req.isAnonymize());
        if (req.getTemplate() != null) {
            options.setTemplate(req.getTemplate());
        }
        options.setIncludeAge(req.isIncludeAge());
        options.setIncludeGender(req.isIncludeGender());
        options.setIncludeNearestStation(req.isIncludeNearestStation());
        String storedName = proposalService.exportAndSaveSkillSheet(id, options, req.getFormat());
        return ApiResult.success(storedName);
    }

    private void validateSourceOpportunity(Proposal proposal) {
        if (proposal.getSourceOpportunityId() == null) return;
        Opportunity opportunity = opportunityService.getById(proposal.getSourceOpportunityId());
        Project project = projectService.getById(proposal.getProjectId());
        if (opportunity == null || project == null
                || !java.util.Objects.equals(opportunity.getCustomerId(), project.getCustomerId())
                || !crmScopeService.isOpportunityVisible(opportunity.getCustomerId(), opportunity.getOwnerUserId(), java.time.LocalDate.now())) {
            throw BusinessException.of(404, "error.crm.opportunityNotFound");
        }
    }

    private void assertEngineerVisible(Long engineerId) {
        java.util.Set<Long> dataIds = dataScopeService.isScoped()
                ? dataScopeService.allowedEngineerIds() : null;
        java.util.Set<Long> allowed = organizationScopeService.hasFullAccess()
                ? (dataIds == null ? null : new java.util.HashSet<>(dataIds))
                : organizationScopeService.intersectWithDataScope(
                        organizationScopeService.allowedEngineerIds(java.time.LocalDate.now()), dataIds);
        if (allowed != null && !allowed.contains(engineerId)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
    }

    /**
     * 重複提案チェック
     */
    @GetMapping("/duplicate-check")
    public ApiResult<List<ProposalKanbanDto>> checkDuplicate(
            @RequestParam Long engineerId,
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long excludeId) {
        
        Long targetCustomerId = customerId;
        if (targetCustomerId == null && projectId != null) {
            Project project = projectService.getById(projectId);
            if (project != null) {
                targetCustomerId = project.getCustomerId();
            }
        }
        
        if (targetCustomerId == null) {
            return ApiResult.success(java.util.Collections.emptyList());
        }

        return ApiResult.success(proposalService.findActiveDuplicates(engineerId, targetCustomerId, excludeId));
    }

    /**
     * 提案メール送信。
     * テンプレートIDと宛先を受け取り、提案から変数（要員名・案件名・顧客名・提案単価）を
     * 解決してメールを送信する。宛先未指定時は顧客担当者メールを使う。
     *
     * @param id  提案ID
     * @param req body: { templateId, to(任意) }
     */
    @PostMapping("/{id}/send-mail")
    public ApiResult<MailDispatchResult> sendMail(@PathVariable Long id, @RequestBody Map<String, String> req) {
        if (dataScopeService.isScoped() && !dataScopeService.allowedProposalIds().contains(id)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        Proposal proposal = proposalService.getById(id);
        if (proposal == null) {
            throw BusinessException.of("error.proposal.notFound");
        }
        String templateIdStr = req.get("templateId");
        if (!StringUtils.hasText(templateIdStr)) {
            throw BusinessException.of("error.proposal.templateNotSelected");
        }
        Long templateId = Long.valueOf(templateIdStr);

        Engineer engineer = engineerService.getById(proposal.getEngineerId());
        Project project = projectService.getById(proposal.getProjectId());
        Customer customer = project != null ? customerService.getById(project.getCustomerId()) : null;
        fillPrimaryContact(customer);

        String to = req.get("to");
        if (!StringUtils.hasText(to)) {
            to = customer != null ? customer.getContactEmail() : null;
        }
        if (!StringUtils.hasText(to)) {
            throw BusinessException.of("error.proposal.emailNotSpecified");
        }

        if (templateId == -1L) {
            // AI提案文面を使用する
            if (!StringUtils.hasText(proposal.getProposalEmailText())) {
                throw BusinessException.of("error.proposal.noEmailText");
            }
            String subject = "【ご提案】" + (project != null ? project.getProjectName() : "案件") + "につきまして";
            String body = proposal.getProposalEmailText();
            return ApiResult.success(mailService.send(to, subject, body));
        }

        Map<String, String> params = new HashMap<>();
        params.put("engineerName", engineer != null ? engineer.getFullName() : "");
        params.put("projectName", project != null ? project.getProjectName() : "");
        params.put("customerName", customer != null ? customer.getCompanyName() : "");
        params.put("contactPerson", customer != null && customer.getContactPerson() != null ? customer.getContactPerson() : "");
        params.put("unitPrice", proposal.getProposedUnitPrice() != null ? proposal.getProposedUnitPrice().toPlainString() : "");

        return ApiResult.success(mailService.sendWithTemplate(templateId, params, to));
    }

    /**
     * 提案メールの宛先・差し込み担当者は旧列ではなく主担当を使う（#210）。旧列は互換fallback。
     * 主担当（primary_flag=1）がいない場合は先頭の担当者へ暗黙fallbackしない
     * （crm-contact-opportunity design §6.1。意図しない担当者へ社外メールが届くため）。
     * 上書きは値がある項目だけにし、主担当側のnullで旧列を消さない。
     */
    private void fillPrimaryContact(Customer customer) {
        if (customerContactMapper == null || customer == null || customer.getId() == null) return;
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.getTenantId();
        var primary = customerContactMapper.selectActiveForCustomersForTenant(
                        List.of(customer.getId()), tenantId, java.time.LocalDate.now()).stream()
                .filter(contact -> contact.getPrimaryFlag() != null && contact.getPrimaryFlag() == 1)
                .findFirst()
                .orElse(null);
        if (primary == null) return;
        if (primary.getName() != null) customer.setContactPerson(primary.getName());
        if (primary.getPhone() != null) customer.setContactPhone(primary.getPhone());
        if (primary.getEmail() != null) customer.setContactEmail(primary.getEmail());
    }
}
