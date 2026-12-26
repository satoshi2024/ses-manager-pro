package com.ses.controller.api;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.dto.certificationlearninggap.CertificationLearningGapFilter;
import com.ses.dto.certificationlearninggap.CertificationLearningGapRow;
import com.ses.dto.certificationlearninggap.CertificationLearningGapAiView;
import com.ses.dto.certificationlearninggap.TrainingPlanManagementView;
import com.ses.dto.certification.CertificationLifecycleActionView;
import com.ses.dto.certification.CertificationMasterView;
import com.ses.dto.certificationlearninggap.TrainingCourseMasterView;
import com.ses.entity.Certification;
import com.ses.entity.EngineerCertification;
import com.ses.service.SkillGapService;
import com.ses.service.certification.CertificationMasterService;
import com.ses.service.certification.EngineerCertificationService;
import com.ses.service.training.TrainingCourseMasterService;
import com.ses.service.certificationlearninggap.CertificationLearningGapQueryService;
import com.ses.service.certificationlearninggap.CertificationLearningGapTrainingApprovalService;
import com.ses.service.certificationlearninggap.CertificationLearningGapAiService;
import com.ses.service.skillgap.AiLearningCandidateService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.core.io.InputStreamResource;
import org.springframework.security.core.Authentication;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

/** HR/manager/admin向け資格・学習・skill gap API。全読み取り操作は共通queryを通る。 */
@RestController
@RequestMapping("/api/certification-learning-gap")
@RequiredArgsConstructor
public class CertificationLearningGapApiController {

    private final CertificationLearningGapQueryService queryService;
    private final CertificationLearningGapTrainingApprovalService trainingApprovalService;
    private final com.ses.service.certificationlearninggap.CertificationEvidenceAccessService evidenceAccessService;
    private final CertificationLearningGapAiService aiService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AiLearningCandidateService aiLearningCandidateService;
    private final CertificationMasterService certificationMasterService;
    private final EngineerCertificationService engineerCertificationService;
    private final TrainingCourseMasterService trainingCourseMasterService;
    private final org.springframework.context.MessageSource messageSource;

    @GetMapping("/masters/certifications")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<List<CertificationMasterView>> certificationMasters(
            @RequestParam(defaultValue = "true") boolean includeInactive) {
        return ApiResult.success(certificationMasterService.listMasters(includeInactive).stream()
                .map(CertificationMasterView::from).toList());
    }

    @GetMapping("/masters/certifications/{id}")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<CertificationMasterView> certificationMaster(@PathVariable Long id) {
        return ApiResult.success(CertificationMasterView.from(certificationMasterService.getMaster(id)));
    }

    @PostMapping("/masters/certifications")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<CertificationMasterView> createCertificationMaster(@RequestBody CertificationMasterRequest request) {
        return ApiResult.success(CertificationMasterView.from(certificationMasterService.createMaster(
                toCertification(request), com.ses.common.util.SecurityUtils.currentUserId())));
    }

    @PutMapping("/masters/certifications/{id}")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<CertificationMasterView> updateCertificationMaster(@PathVariable Long id,
                                                                         @RequestBody CertificationMasterRequest request) {
        return ApiResult.success(CertificationMasterView.from(certificationMasterService.updateMaster(id,
                toCertification(request), com.ses.common.util.SecurityUtils.currentUserId(),
                request == null ? null : request.expectedVersion())));
    }

    @DeleteMapping("/masters/certifications/{id}")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<CertificationMasterView> deactivateCertificationMaster(
            @PathVariable Long id,
            @RequestParam(required = false) Integer expectedVersion,
            @RequestBody(required = false) CertificationMasterVersionRequest request) {
        Integer version = expectedVersion != null ? expectedVersion
                : request == null ? null : request.expectedVersion();
        return ApiResult.success(CertificationMasterView.from(certificationMasterService.deactivateMaster(id,
                com.ses.common.util.SecurityUtils.currentUserId(), version)));
    }

    @GetMapping("/masters/courses")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<List<TrainingCourseMasterView>> trainingCourses(
            @RequestParam(defaultValue = "true") boolean includeInactive) {
        return ApiResult.success(trainingCourseMasterService.list(includeInactive));
    }

    @GetMapping("/masters/courses/{id}")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<TrainingCourseMasterView> trainingCourse(@PathVariable Long id) {
        return ApiResult.success(trainingCourseMasterService.get(id));
    }

    @PostMapping("/masters/courses")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<TrainingCourseMasterView> createTrainingCourse(
            @RequestBody TrainingCourseMasterRequest request) {
        return ApiResult.success(trainingCourseMasterService.create(toTrainingCourseCommand(request),
                com.ses.common.util.SecurityUtils.currentUserId()));
    }

    @PutMapping("/masters/courses/{id}")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<TrainingCourseMasterView> updateTrainingCourse(
            @PathVariable Long id, @RequestBody TrainingCourseMasterRequest request) {
        return ApiResult.success(trainingCourseMasterService.update(id, toTrainingCourseCommand(request),
                com.ses.common.util.SecurityUtils.currentUserId()));
    }

    @DeleteMapping("/masters/courses/{id}")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<TrainingCourseMasterView> deactivateTrainingCourse(
            @PathVariable Long id,
            @RequestParam(required = false) Integer expectedVersion,
            @RequestBody(required = false) TrainingCourseVersionRequest request) {
        Integer version = expectedVersion != null ? expectedVersion
                : request == null ? null : request.expectedVersion();
        return ApiResult.success(trainingCourseMasterService.deactivate(id, version,
                com.ses.common.util.SecurityUtils.currentUserId()));
    }

    @PostMapping("/certifications/{recordId}/verify")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<CertificationLifecycleActionView> verifyCertification(
            @PathVariable Long recordId, @RequestBody CertificationVerificationCommand command) {
        if (command == null) {
            throw com.ses.common.exception.BusinessException.of(400, "certification.record.expectedVersionRequired");
        }
        EngineerCertification record = engineerCertificationService.verify(recordId, command.expectedVersion(),
                com.ses.common.util.SecurityUtils.currentUserId(), command.evidenceDocumentId(),
                command.evidenceDocumentVersionId(), command.evidenceHash());
        return ApiResult.success(CertificationLifecycleActionView.from(record));
    }

    @PostMapping("/certifications/{recordId}/reject")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<CertificationLifecycleActionView> rejectCertification(
            @PathVariable Long recordId, @RequestBody CertificationStateCommand command) {
        if (command == null) {
            throw com.ses.common.exception.BusinessException.of(400, "certification.record.expectedVersionRequired");
        }
        EngineerCertification record = engineerCertificationService.reject(recordId, command.expectedVersion(),
                com.ses.common.util.SecurityUtils.currentUserId(), command.reason());
        return ApiResult.success(CertificationLifecycleActionView.from(record));
    }

    @GetMapping
    public ApiResult<Page<CertificationLearningGapRow>> page(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "10") long size,
            @RequestParam(required = false) Long engineerId,
            @RequestParam(required = false) String engineerName,
            @RequestParam(required = false) String engineerStatus,
            @RequestParam(required = false) String lifecycleState,
            @RequestParam(required = false) String certificationState,
            @RequestParam(required = false) LocalDate asOf,
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) SkillGapService.DemandSource demandSource,
            Authentication authentication) {
        return ApiResult.success(queryService.page(filter(engineerId, engineerName, engineerStatus, lifecycleState,
                certificationState, asOf, projectId, demandSource), current, size, authentication));
    }

    @GetMapping("/count")
    public ApiResult<Long> count(@RequestParam(required = false) Long engineerId,
                                 @RequestParam(required = false) String engineerName,
                                 @RequestParam(required = false) String engineerStatus,
                                 @RequestParam(required = false) String lifecycleState,
                                 @RequestParam(required = false) String certificationState,
                                 @RequestParam(required = false) LocalDate asOf,
                                 @RequestParam(required = false) Long projectId,
                                 @RequestParam(required = false) SkillGapService.DemandSource demandSource,
                                 Authentication authentication) {
        return ApiResult.success(queryService.count(filter(engineerId, engineerName, engineerStatus, lifecycleState,
                certificationState, asOf, projectId, demandSource), authentication));
    }

    @GetMapping("/{engineerId}")
    public ApiResult<CertificationLearningGapRow> detail(@PathVariable Long engineerId,
                                                         @RequestParam(required = false) String engineerName,
                                                         @RequestParam(required = false) String engineerStatus,
                                                         @RequestParam(required = false) String lifecycleState,
                                                         @RequestParam(required = false) String certificationState,
                                                         @RequestParam(required = false) LocalDate asOf,
                                                         @RequestParam(required = false) Long projectId,
                                                         @RequestParam(required = false) SkillGapService.DemandSource demandSource,
                                                         Authentication authentication) {
        return ApiResult.success(queryService.detail(engineerId, filter(engineerId, engineerName, engineerStatus,
                lifecycleState, certificationState, asOf, projectId, demandSource), authentication));
    }

    /** 資格番号の全桁表示（#1150）。明示操作でのみ復号し、監査ログへ残す。 */
    @PostMapping("/{engineerId}/certifications/{recordId}/reveal-number")
    public ApiResult<java.util.Map<String, String>> revealCertificateNumber(
            @PathVariable Long engineerId, @PathVariable Long recordId,
            Authentication authentication) {
        return ApiResult.success(java.util.Map.of("certificateNumber",
                queryService.revealCertificateNumber(engineerId, recordId, authentication)));
    }

    @PostMapping("/training-plans/{planId}/approve")
    public ApiResult<TrainingPlanManagementView> approveTrainingPlan(@PathVariable Long planId,
                                                                     @RequestBody(required = false) ApprovalCommand command,
                                                                     Authentication authentication) {
        return ApiResult.success(TrainingPlanManagementView.from(trainingApprovalService.approve(planId,
                version(command), com.ses.common.util.SecurityUtils.currentUserId(), comment(command), authentication)));
    }

    @PostMapping("/training-plans/{planId}/reject")
    public ApiResult<TrainingPlanManagementView> rejectTrainingPlan(@PathVariable Long planId,
                                                                    @RequestBody ApprovalCommand command,
                                                                    Authentication authentication) {
        return ApiResult.success(TrainingPlanManagementView.from(trainingApprovalService.reject(planId,
                version(command), com.ses.common.util.SecurityUtils.currentUserId(), comment(command), authentication)));
    }

    @PostMapping("/training-plans/{planId}/amend-budget")
    public ApiResult<TrainingPlanManagementView> amendTrainingBudget(@PathVariable Long planId,
                                                                      @RequestBody BudgetAmendmentCommand command,
                                                                      Authentication authentication) {
        if (command == null) {
            throw com.ses.common.exception.BusinessException.of(400, "training.plan.expectedVersionRequired");
        }
        return ApiResult.success(TrainingPlanManagementView.from(trainingApprovalService.amendBudget(planId,
                command.expectedVersion(), command.amendedCostJpy(), command.approvalRequestId(),
                com.ses.common.util.SecurityUtils.currentUserId(), command.reason(), authentication)));
    }

    @GetMapping("/{engineerId}/certifications/{recordId}/evidence/{documentId}/versions/{versionNo}/download")
    public ResponseEntity<InputStreamResource> downloadEvidence(@PathVariable Long engineerId,
                                                                @PathVariable Long recordId,
                                                                @PathVariable Long documentId,
                                                                @PathVariable Integer versionNo,
                                                                Authentication authentication) {
        var evidence = evidenceAccessService.downloadForManagement(engineerId, recordId, documentId, versionNo,
                authentication);
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + safeFileName(evidence.fileName()) + "\"")
                .contentType(StringUtils.hasText(evidence.contentType())
                        ? MediaType.parseMediaType(evidence.contentType()) : MediaType.APPLICATION_OCTET_STREAM)
                .body(new InputStreamResource(evidence.content()));
    }

    @GetMapping("/{engineerId}/ai-candidates")
    @PreAuthorize("hasAnyRole('管理者','HR','マネージャー')")
    public ApiResult<CertificationLearningGapAiView> aiCandidates(@PathVariable Long engineerId,
                                                                  @RequestParam Long projectId,
                                                                  @RequestParam(required = false) LocalDate asOf,
                                                                  @RequestParam(required = false) LocalDate periodFrom,
                                                                  @RequestParam(required = false) LocalDate periodTo,
                                                                  @RequestParam(required = false) SkillGapService.DemandSource demandSource,
                                                                  Authentication authentication) {
        return ApiResult.success(aiService.suggest(engineerId, projectId, asOf, periodFrom, periodTo,
                demandSource, com.ses.common.util.SecurityUtils.currentUserId(), authentication));
    }

    @PostMapping("/{engineerId}/ai-candidates/{candidateId}/accept")
    @PreAuthorize("hasAnyRole('管理者','HR','マネージャー')")
    public ApiResult<Void> acceptAiCandidate(@PathVariable Long engineerId, @PathVariable Long candidateId,
                                             @RequestBody(required = false) AiDecisionRequest request) {
        if (aiLearningCandidateService == null) {
            throw com.ses.common.exception.BusinessException.of(503, "skill.ai.candidateUnavailable");
        }
        aiLearningCandidateService.acceptCandidate(candidateId, engineerId,
                com.ses.common.util.SecurityUtils.currentUserId(), request == null ? null : request.reason());
        return ApiResult.success(null);
    }

    @PostMapping("/{engineerId}/ai-candidates/{candidateId}/reject")
    @PreAuthorize("hasAnyRole('管理者','HR','マネージャー')")
    public ApiResult<Void> rejectAiCandidate(@PathVariable Long engineerId, @PathVariable Long candidateId,
                                             @RequestBody(required = false) AiDecisionRequest request) {
        if (aiLearningCandidateService == null) {
            throw com.ses.common.exception.BusinessException.of(503, "skill.ai.candidateUnavailable");
        }
        aiLearningCandidateService.rejectCandidate(candidateId, engineerId,
                com.ses.common.util.SecurityUtils.currentUserId(), request == null ? null : request.reason());
        return ApiResult.success(null);
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) Long engineerId,
                                         @RequestParam(required = false) String engineerName,
                                         @RequestParam(required = false) String engineerStatus,
                                         @RequestParam(required = false) String lifecycleState,
                                         @RequestParam(required = false) String certificationState,
                                         @RequestParam(required = false) LocalDate asOf,
                                         @RequestParam(required = false) Long projectId,
                                         @RequestParam(required = false) SkillGapService.DemandSource demandSource,
                                         Authentication authentication) {
        List<CertificationLearningGapRow> rows = queryService.export(filter(engineerId, engineerName, engineerStatus,
                lifecycleState, certificationState, asOf, projectId, demandSource), authentication);
        // 見出し・値は画面と同じ表示名で出す（内部コードや英語項目名をそのまま出さない）。
        StringBuilder csv = new StringBuilder(String.join(",",
                csv(message("certGap.csv.engineerId")), csv(message("certGap.filter.engineerName")),
                csv(message("certGap.filter.engineerStatus")), csv(message("certGap.filter.lifecycle")),
                csv(message("certGap.csv.certificationCount")), csv(message("certGap.csv.trainingCount")),
                csv(message("certGap.col.gap")), csv(message("certGap.csv.gapCount"))) + "\n");
        for (CertificationLearningGapRow row : rows) {
            csv.append(row.engineerId()).append(',')
                    .append(csv(row.engineerName())).append(',')
                    .append(csv(engineerStatusLabel(row.engineerStatus()))).append(',')
                    .append(csv(lifecycleLabel(row.lifecycleState()))).append(',')
                    .append(row.certifications().size()).append(',')
                    .append(row.trainings().size()).append(',')
                    .append(csv(gapLabel(row))).append(',')
                    .append(row.skillGaps().stream().filter(item -> item.gap()).count()).append('\n');
        }
        byte[] body = ("\uFEFF" + csv).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''certification-learning-gap.csv")
                .body(body);
    }

    private CertificationLearningGapFilter filter(Long engineerId, String engineerName, String engineerStatus,
                                                   String lifecycleState, String certificationState, LocalDate asOf,
                                                   Long projectId, SkillGapService.DemandSource demandSource) {
        return new CertificationLearningGapFilter(engineerId, engineerName, engineerStatus, lifecycleState,
                certificationState, asOf, projectId, demandSource);
    }

    private String message(String key, Object... args) {
        return messageSource.getMessage(key, args, key,
                org.springframework.context.i18n.LocaleContextHolder.getLocale());
    }

    private String engineerStatusLabel(String status) {
        if (!StringUtils.hasText(status)) return "";
        String suffix = switch (status) {
            case "稼動中" -> "active";
            case "Bench" -> "bench";
            case "提案中" -> "proposing";
            case "退場予定" -> "retiring";
            case "営業中" -> "sales";
            case "退職" -> "resigned";
            default -> null;
        };
        return suffix == null ? status : message("enum.engineerStatus." + suffix);
    }

    private String lifecycleLabel(String state) {
        if (!StringUtils.hasText(state)) return "";
        String suffix = switch (state) {
            case "ACTIVE" -> "active";
            case "ON_LEAVE" -> "onLeave";
            case "RESIGNED" -> "resigned";
            case "PENDING" -> "pending";
            default -> null;
        };
        return suffix == null ? message("certGap.state.unknown") : message("certGap.lifecycle." + suffix);
    }

    private String gapLabel(CertificationLearningGapRow row) {
        if (!StringUtils.hasText(row.gapStatus())) return "";
        if ("OK".equals(row.gapStatus())) return message("certGap.gap.confirmed");
        String reasonKey = switch (row.gapUnavailableReason() == null ? "" : row.gapUnavailableReason()) {
            case "supply_history_unavailable" -> "certGap.gap.reason.supply";
            case "demand_history_unavailable" -> "certGap.gap.reason.demand";
            case "as_of_before_feature_start" -> "certGap.gap.reason.beforeFeatureStart";
            default -> "certGap.gap.reason.unknown";
        };
        return message("certGap.gap.unavailableWithReason", message(reasonKey));
    }

    private String csv(String value) {
        if (!StringUtils.hasText(value)) return "";
        // #1440: 要員名などが = + - @ で始まるとExcelで数式として実行されるため、
        // 他のCSVと同じく共通の無害化（先頭に ' を前置）を通してから引用する。
        String safe = com.ses.common.util.CsvUtils.sanitizeForSpreadsheet(value);
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }

    private String safeFileName(String value) {
        return StringUtils.hasText(value) ? value.replaceAll("[\\\\\"\\r\\n]", "_") : "evidence.bin";
    }

    private Certification toCertification(CertificationMasterRequest request) {
        if (request == null) {
            return null;
        }
        Certification certification = new Certification();
        certification.setTenantId(request.tenantId());
        certification.setDisplayName(request.displayName());
        certification.setIssuerDisplay(request.issuerDisplay());
        certification.setExternalCode(request.externalCode());
        certification.setExpiryType(request.expiryType());
        certification.setExpiryMonths(request.expiryMonths());
        certification.setRuleVersion(request.ruleVersion());
        certification.setActiveFlag(request.activeFlag());
        return certification;
    }

    private TrainingCourseMasterService.TrainingCourseCommand toTrainingCourseCommand(
            TrainingCourseMasterRequest request) {
        if (request == null) {
            return null;
        }
        return new TrainingCourseMasterService.TrainingCourseCommand(request.tenantId(), request.provider(),
                request.name(), request.description(), request.costJpy(), request.periodDays(), request.capacity(),
                request.activeFlag(), request.expectedVersion(), request.requiredSkillIds());
    }

    private Integer version(ApprovalCommand command) { return command == null ? null : command.expectedVersion(); }
    private String comment(ApprovalCommand command) { return command == null ? null : command.comment(); }

    public record ApprovalCommand(Integer expectedVersion, String comment) { }

    public record BudgetAmendmentCommand(Integer expectedVersion, java.math.BigDecimal amendedCostJpy,
                                         Long approvalRequestId, String reason) { }

    public record AiDecisionRequest(String reason) { }

    public record CertificationMasterRequest(String tenantId, String displayName, String issuerDisplay,
                                             String externalCode, String expiryType, Integer expiryMonths,
                                             Integer ruleVersion, Integer activeFlag, Integer expectedVersion) {
        public CertificationMasterRequest(String tenantId, String displayName, String issuerDisplay,
                                          String externalCode, String expiryType, Integer expiryMonths,
                                          Integer ruleVersion, Integer activeFlag) {
            this(tenantId, displayName, issuerDisplay, externalCode, expiryType, expiryMonths,
                    ruleVersion, activeFlag, null);
        }
    }

    public record CertificationMasterVersionRequest(Integer expectedVersion) { }

    public record CertificationVerificationCommand(Integer expectedVersion, Long evidenceDocumentId,
                                                   Long evidenceDocumentVersionId, String evidenceHash) { }

    public record CertificationStateCommand(Integer expectedVersion, String reason) { }

    public record TrainingCourseMasterRequest(String tenantId, String provider, String name, String description,
                                              java.math.BigDecimal costJpy, Integer periodDays, Integer capacity,
                                              Integer activeFlag,
                                              @JsonAlias({"version", "expectedVersion"}) Integer expectedVersion,
                                              List<Long> requiredSkillIds) { }

    public record TrainingCourseVersionRequest(Integer expectedVersion) { }
}
