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
    private final com.ses.service.security.ProjectAccessService projectAccessService;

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
        // 要員は担当スコープ内、案件は見てよい案件（社内で共有。#1505）であることを検証する（登録IDOR防止 / R3R-32）。
        if (dataScopeService.isScoped()) {
            if (proposal.getEngineerId() != null) dataScopeService.assertAllowedEngineer(proposal.getEngineerId());
            if (proposal.getProjectId() != null) projectAccessService.assertViewable(proposal.getProjectId());
        }
        validateSourceOpportunity(proposal);
        // 新規ではクライアント送信のversionを採番値として受け付けない（#1696。列の既定値0で始める）。
        proposal.setVersion(null);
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
            if (proposal.getProjectId() != null) projectAccessService.assertViewable(proposal.getProjectId());
        }
        validateSourceOpportunity(proposal);
        // #1696: 編集画面を開いた時の版が必須。未送信は400、古い版は409で先の人の変更を残す。
        if (proposal.getVersion() == null || proposal.getVersion() < 0) {
            throw BusinessException.of(400, "error.common.versionRequired");
        }
        Proposal current = proposalService.getById(id);
        if (current == null) {
            throw BusinessException.of(404, "error.proposal.notFound");
        }
        if (!proposal.getVersion().equals(current.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        com.ses.common.util.EntityProtectUtil.protectForUpdate(proposal);
        proposal.setId(id);
        // 読取後に並行更新が入れば@VersionのCASが0件になる。成功と偽らず409にする。
        if (!proposalService.updateById(proposal)) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        return ApiResult.success(true);
    }

    /** 見送りの提案を削除する（#1753）。契約・見積が参照しているものは理由を返して断る。 */
    @DeleteMapping("/{id}")
    public ApiResult<Boolean> delete(@PathVariable Long id) {
        if (dataScopeService.isScoped() && !dataScopeService.allowedProposalIds().contains(id)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        proposalService.deleteClosed(id);
        return ApiResult.success(true);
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
        
        if (customerId != null) {
            return ApiResult.success(proposalService.findActiveDuplicates(engineerId, customerId, excludeId));
        }
        if (projectId == null) {
            return ApiResult.success(java.util.Collections.emptyList());
        }
        return ApiResult.success(proposalService.findActiveDuplicatesForProject(engineerId, projectId, excludeId));
    }

    /** 提案メール変数の解決に使う任意依存（#1172）。未配線sliceでは該当変数が空になり、送信前に止まる。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.EmailTemplateService emailTemplateService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.SysUserMapper sysUserMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.SystemConfigService systemConfigService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.EngineerSkillMapper engineerSkillMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.SkillTagMapper skillTagMapper;

    /** 提案メールの解決済み文面（プレビュー・送信で共有）。 */
    private record ProposalMailDraft(String to, String subject, String body,
                                     java.util.List<String> missingVariables) {
    }

    /**
     * 提案メール送信。
     * テンプレートIDと宛先を受け取り、提案・要員・案件・顧客・送信者から変数を解決して送信する。
     * 自動で埋められない変数（面談候補日時など）は {@code variables} で受け取り、
     * それでも未解決が残れば送信せずに変数名を返す（#1172）。
     *
     * @param id  提案ID
     * @param req body: { templateId, to(任意), variables(任意) }
     */
    @PostMapping("/{id}/send-mail")
    public ApiResult<MailDispatchResult> sendMail(@PathVariable Long id, @RequestBody Map<String, Object> req) {
        ProposalMailDraft draft = buildProposalMail(id, req);
        if (!draft.missingVariables().isEmpty()) {
            throw BusinessException.of(400, "error.mail.unresolvedVariables",
                    String.join(", ", draft.missingVariables().stream().map(k -> "{" + k + "}").toList()));
        }
        return ApiResult.success(mailService.send(draft.to(), draft.subject(), draft.body()));
    }

    /**
     * 提案メールのプレビュー（#1172）。送信前に件名・本文と、自動で埋められなかった
     * 変数（画面で入力させる）を返す。送信はしない。
     */
    @PostMapping("/{id}/mail-preview")
    public ApiResult<Map<String, Object>> mailPreview(@PathVariable Long id, @RequestBody Map<String, Object> req) {
        ProposalMailDraft draft = buildProposalMail(id, req);
        Map<String, Object> result = new HashMap<>();
        result.put("to", draft.to());
        result.put("subject", draft.subject());
        result.put("body", draft.body());
        result.put("missingVariables", draft.missingVariables());
        return ApiResult.success(result);
    }

    private ProposalMailDraft buildProposalMail(Long id, Map<String, Object> req) {
        if (dataScopeService.isScoped() && !dataScopeService.allowedProposalIds().contains(id)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        Proposal proposal = proposalService.getById(id);
        if (proposal == null) {
            throw BusinessException.of("error.proposal.notFound");
        }
        String templateIdStr = req.get("templateId") != null ? String.valueOf(req.get("templateId")) : null;
        if (!StringUtils.hasText(templateIdStr)) {
            throw BusinessException.of("error.proposal.templateNotSelected");
        }
        Long templateId;
        try {
            templateId = Long.valueOf(templateIdStr.trim());
        } catch (NumberFormatException e) {
            throw BusinessException.of("error.proposal.templateNotSelected");
        }

        Engineer engineer = engineerService.getById(proposal.getEngineerId());
        Project project = projectService.getById(proposal.getProjectId());
        Customer customer = project != null ? customerService.getById(project.getCustomerId()) : null;
        fillPrimaryContact(customer);

        String to = req.get("to") != null ? String.valueOf(req.get("to")) : null;
        if (!StringUtils.hasText(to)) {
            to = customer != null ? customer.getContactEmail() : null;
        }
        if (!StringUtils.hasText(to)) {
            throw BusinessException.of("error.proposal.emailNotSpecified");
        }

        Map<String, String> params = proposalMailParams(proposal, engineer, project, customer);
        mergeUserVariables(params, req.get("variables"));
        if (!com.ses.service.security.EngineerPiiVisibility.canView()) {
            // 性別・年齢は管理者・HRだけ（#1119）。自動解決しないだけでなく、
            // 画面入力（variables）で補って送ることもさせない。テンプレートが
            // {gender}/{age} を使う場合は未解決としてプレビューに出し、送信を止める。
            params.put("gender", "");
            params.put("age", "");
        }

        if (templateId == -1L) {
            // AI提案文面を使用する。変数が残っていれば同じく止める（#1172）。
            if (!StringUtils.hasText(proposal.getProposalEmailText())) {
                throw BusinessException.of("error.proposal.noEmailText");
            }
            String subject = "【ご提案】" + (project != null ? project.getProjectName() : "案件") + "につきまして";
            String body = com.ses.common.util.TemplateRenderer.render(proposal.getProposalEmailText(), params);
            java.util.List<String> missing = com.ses.common.util.EmailTemplateVariables.unresolvedKeys(
                    subject, proposal.getProposalEmailText(), params);
            return new ProposalMailDraft(to, subject, body, missing);
        }

        if (emailTemplateService == null) {
            throw BusinessException.of(400, "error.proposal.templateNotSelected");
        }
        com.ses.entity.EmailTemplate template = emailTemplateService.getById(templateId);
        if (template == null) {
            throw BusinessException.of(400, "error.proposal.templateNotSelected");
        }
        String subject = com.ses.common.util.TemplateRenderer.render(template.getSubjectTemplate(), params);
        String body = com.ses.common.util.TemplateRenderer.render(template.getBodyTemplate(), params);
        java.util.List<String> missing = com.ses.common.util.EmailTemplateVariables.unresolvedKeys(
                template.getSubjectTemplate(), template.getBodyTemplate(), params);
        if (com.ses.common.util.TemplateRenderer.hasMalformedBraces(template.getSubjectTemplate())
                || com.ses.common.util.TemplateRenderer.hasMalformedBraces(template.getBodyTemplate())) {
            // 閉じていない波括弧は変数として入力させられないため、プレビューでも欠落として示し送信を止める。
            java.util.List<String> withMalformed = new java.util.ArrayList<>(missing);
            withMalformed.add("...");
            missing = withMalformed;
        }
        return new ProposalMailDraft(to, subject, body, missing);
    }

    /**
     * 画面で入力された変数を、自動解決できなかった分だけ補う。
     * 自動解決済みの値（要員名など）は上書きさせない（なりすまし・誤入力防止）。
     *
     * <p>自動解決値は camelCase（{@code senderName}）で入る一方、テンプレートと
     * 画面の正式な変数名は snake_case（{@code sender_name}）で、
     * {@code TemplateRenderer} は完全一致を相互変換より先に使う。そのため
     * 入力キーと既存キーの両方を正規化して同じ変数かどうかを判定しないと、
     * {@code sender_name} の入力が自動解決値を上書きしてしまう（PR #1110 review 中2）。
     * 補うときは snake_case と camelCase の両表記へ同じ値を入れる。片方だけだと、
     * 空値で入っている他方の表記が完全一致で先に引かれて入力値が使われないため。
     * 同じ変数の表記違いが複数送られた場合は先に補った値を優先し、後続では上書きしない。
     */
    private static void mergeUserVariables(Map<String, String> params, Object variables) {
        if (!(variables instanceof Map<?, ?> map)) {
            return;
        }
        map.forEach((key, value) -> {
            if (key == null || value == null) {
                return;
            }
            String name = String.valueOf(key).trim();
            String text = String.valueOf(value).trim();
            if (!name.matches("[A-Za-z][A-Za-z0-9_]*") || text.isEmpty()) {
                return;
            }
            String snake = normalizeVariableName(name);
            String equivalence = variableEquivalenceKey(snake);
            boolean alreadyResolved = params.entrySet().stream()
                    .anyMatch(entry -> equivalence.equals(variableEquivalenceKey(entry.getKey()))
                            && entry.getValue() != null && !entry.getValue().isBlank());
            if (alreadyResolved) {
                return;
            }
            params.put(snake, text);
            params.put(snakeToCamel(snake), text);
        });
    }

    /**
     * 変数名を snake_case へ正規化する（{@code senderName}・{@code SenderName}・
     * {@code SENDER_NAME}・{@code sender__name} はいずれも {@code sender_name}。
     * 末尾の数字は区切るため {@code interviewDate1} は {@code interview_date_1}）。
     */
    private static String normalizeVariableName(String name) {
        StringBuilder out = new StringBuilder(name.length() + 4);
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '_') {
                if (!out.isEmpty() && out.charAt(out.length() - 1) != '_') {
                    out.append('_');
                }
            } else if (Character.isDigit(c) && i > 0
                    && Character.isLetter(name.charAt(i - 1))
                    && out.charAt(out.length() - 1) != '_') {
                out.append('_').append(c);
            } else if (Character.isUpperCase(c)) {
                if (!out.isEmpty() && out.charAt(out.length() - 1) != '_'
                        && (Character.isLowerCase(name.charAt(i - 1))
                                || Character.isDigit(name.charAt(i - 1)))) {
                    out.append('_');
                }
                out.append(Character.toLowerCase(c));
            } else {
                out.append(Character.toLowerCase(c));
            }
        }
        while (!out.isEmpty() && out.charAt(out.length() - 1) == '_') {
            out.deleteCharAt(out.length() - 1);
        }
        return out.toString();
    }

    /** 表記違いを同一変数とみなすための比較キー（区切りと大文字小文字を落とす）。 */
    private static String variableEquivalenceKey(String name) {
        return name == null ? "" : name.replace("_", "").toLowerCase(java.util.Locale.ROOT);
    }

    private static String snakeToCamel(String snake) {
        StringBuilder out = new StringBuilder(snake.length());
        boolean upper = false;
        for (int i = 0; i < snake.length(); i++) {
            char c = snake.charAt(i);
            if (c == '_') {
                upper = true;
            } else if (upper) {
                out.append(Character.toUpperCase(c));
                upper = false;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /**
     * 初期テンプレートの全変数を提案・要員・案件・顧客・送信者・会社設定から解決する（#1172）。
     * データが無い変数は空のまま返し、プレビューで入力させる／送信を止める。
     * 面談候補日時・精算幅は提案に保持していないため、画面入力が前提。
     */
    private Map<String, String> proposalMailParams(Proposal proposal, Engineer engineer,
                                                   Project project, Customer customer) {
        Map<String, String> params = new HashMap<>();
        params.put("engineerName", engineer != null ? nullToEmpty(engineer.getFullName()) : "");
        params.put("engineerInitial", engineer != null
                ? nullToEmpty(com.ses.common.form.EngineerDisplayNames.of(
                        engineer.getInitialName(), engineer.getFullNameKana(), engineer.getFullName())) : "");
        params.put("projectName", project != null ? nullToEmpty(project.getProjectName()) : "");
        params.put("customerName", customer != null ? nullToEmpty(customer.getCompanyName()) : "");
        params.put("contactPerson", customer != null ? nullToEmpty(customer.getContactPerson()) : "");
        params.put("unitPrice", proposal.getProposedUnitPrice() != null
                ? proposal.getProposedUnitPrice().toPlainString() : "");

        java.math.BigDecimal price = proposal.getProposedUnitPrice() != null
                ? proposal.getProposedUnitPrice()
                : engineer != null ? engineer.getExpectedUnitPrice() : null;
        params.put("expectedPrice", price != null
                ? price.divide(java.math.BigDecimal.valueOf(10000)).stripTrailingZeros().toPlainString() : "");
        // 性別・年齢は管理者・HRだけ解決する（#1119。営業の提案業務には要らない）。
        boolean canViewPii = com.ses.service.security.EngineerPiiVisibility.canView();
        params.put("gender", canViewPii && engineer != null ? nullToEmpty(engineer.getGender()) : "");
        params.put("age", canViewPii && engineer != null && engineer.getBirthDate() != null
                ? String.valueOf(java.time.Period.between(engineer.getBirthDate(), java.time.LocalDate.now()).getYears()) : "");
        params.put("experienceYears", engineer != null && engineer.getExperienceYears() != null
                ? String.valueOf(engineer.getExperienceYears()) : "");
        params.put("japaneseLevel", engineer != null ? nullToEmpty(engineer.getJapaneseLevel()) : "");
        params.put("availableDate", engineer != null ? formatMailDate(engineer.getAvailableDate()) : "");
        params.put("resumeSummary", engineer != null
                ? nullToEmpty(StringUtils.hasText(engineer.getResumeSummary())
                        ? engineer.getResumeSummary() : engineer.getCareerSummary()) : "");
        java.util.List<String> skills = engineerSkillNames(engineer);
        params.put("mainSkill", skills.isEmpty() ? "" : skills.get(0));
        params.put("mainSkills", String.join("、", skills));
        params.put("proposalDate", proposal.getProposedAt() != null
                ? formatMailDate(proposal.getProposedAt().toLocalDate()) : "");

        com.ses.entity.SysUser sender = currentSender();
        params.put("senderName", sender != null && StringUtils.hasText(sender.getRealName())
                ? sender.getRealName()
                : nullToEmpty(com.ses.common.util.SecurityUtils.currentUsername()));
        params.put("senderEmail", sender != null && StringUtils.hasText(sender.getEmail())
                ? sender.getEmail() : configValue("company.email"));
        params.put("senderPhone", configValue("company.phone"));
        params.put("companyName", configValue("company.name"));
        return params;
    }

    private com.ses.entity.SysUser currentSender() {
        if (sysUserMapper == null) {
            return null;
        }
        Long userId = com.ses.common.util.SecurityUtils.currentUserId();
        return userId != null ? sysUserMapper.selectById(userId) : null;
    }

    private String configValue(String key) {
        if (systemConfigService == null) {
            return "";
        }
        String value = systemConfigService.getString(key, "");
        return value != null ? value.trim() : "";
    }

    /** 要員のスキル名を経験年数の長い順に返す（主スキル判定用）。 */
    private java.util.List<String> engineerSkillNames(Engineer engineer) {
        if (engineer == null || engineer.getId() == null
                || engineerSkillMapper == null || skillTagMapper == null) {
            return java.util.List.of();
        }
        java.util.List<com.ses.entity.EngineerSkill> engineerSkills = engineerSkillMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.ses.entity.EngineerSkill>()
                        .eq(com.ses.entity.EngineerSkill::getEngineerId, engineer.getId())
                        .orderByDesc(com.ses.entity.EngineerSkill::getExperienceYears));
        if (engineerSkills == null || engineerSkills.isEmpty()) {
            return java.util.List.of();
        }
        java.util.Map<Long, String> namesById = new HashMap<>();
        skillTagMapper.selectBatchIds(engineerSkills.stream()
                        .map(com.ses.entity.EngineerSkill::getSkillId)
                        .filter(java.util.Objects::nonNull).distinct().toList())
                .forEach(tag -> namesById.put(tag.getId(), tag.getSkillName()));
        return engineerSkills.stream()
                .map(skill -> namesById.get(skill.getSkillId()))
                .filter(StringUtils::hasText)
                .distinct()
                .limit(5)
                .toList();
    }

    private static String formatMailDate(java.time.LocalDate date) {
        return date != null
                ? date.format(java.time.format.DateTimeFormatter.ofPattern("yyyy年M月d日")) : "";
    }

    private static String nullToEmpty(String value) {
        return value != null ? value.trim() : "";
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
