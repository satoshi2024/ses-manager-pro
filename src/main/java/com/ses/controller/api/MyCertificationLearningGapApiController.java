package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.certification.EngineerCertificationViewDto;
import com.ses.dto.certificationlearninggap.CertificationEvidenceView;
import com.ses.dto.certificationlearninggap.CertificationSelfDashboard;
import com.ses.dto.certificationlearninggap.CertificationSelfView;
import com.ses.dto.certificationlearninggap.LearningPlanSelfView;
import com.ses.dto.certification.CertificationMasterView;
import com.ses.dto.certificationlearninggap.TrainingCourseCatalogView;

import com.ses.dto.certification.CertificationLifecycleActionView;
import com.ses.entity.LearningPlan;
import com.ses.service.certificationlearninggap.CertificationLearningGapSelfService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.core.io.InputStreamResource;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

/** 要員本人の資格申請・学習計画API。engineerIdはaccount linkから解決し、入力値を信用しない。 */
@RestController
@RequestMapping("/api/my/certification-learning-gap")
@RequiredArgsConstructor
public class MyCertificationLearningGapApiController {

    private final CertificationLearningGapSelfService selfService;
    private final com.ses.service.certificationlearninggap.CertificationEvidenceAccessService evidenceAccessService;

    /** CSV見出し・状態表示名を表示言語で出す（#1009）。未配線sliceでは画面の日本語表示名。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;

    @GetMapping
    public ApiResult<CertificationSelfDashboard> dashboard() {
        return ApiResult.success(selfService.dashboard(userId()));
    }

    @GetMapping("/certifications")
    public ApiResult<List<CertificationSelfView>> certifications() {
        return ApiResult.success(selfService.certifications(userId()));
    }

    @GetMapping("/catalog/certifications")
    public ApiResult<List<CertificationMasterView>> certificationCatalog() {
        return ApiResult.success(selfService.availableCertificationMasters());
    }

    @GetMapping("/catalog/courses")
    public ApiResult<List<TrainingCourseCatalogView>> courseCatalog() {
        return ApiResult.success(selfService.availableTrainingCourses());
    }

    @GetMapping("/certifications/{recordId}")
    public ApiResult<CertificationSelfView> certification(@PathVariable Long recordId) {
        return ApiResult.success(selfService.certification(userId(), recordId));
    }

    @GetMapping("/certifications/{recordId}/evidence/{documentId}/versions/{versionNo}/download")
    public ResponseEntity<InputStreamResource> downloadEvidence(@PathVariable Long recordId,
                                                                @PathVariable Long documentId,
                                                                @PathVariable Integer versionNo) {
        var evidence = evidenceAccessService.downloadForSelf(userId(), recordId, documentId, versionNo);
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + safeFileName(evidence.fileName()) + "\"")
                .contentType(StringUtils.hasText(evidence.contentType())
                        ? MediaType.parseMediaType(evidence.contentType()) : MediaType.APPLICATION_OCTET_STREAM)
                .body(new InputStreamResource(evidence.content()));
    }

    @PostMapping("/certifications")
    public ApiResult<EngineerCertificationViewDto> apply(@RequestBody CertificationApplyRequest request) {
        return ApiResult.success(selfService.applyCertification(userId(), request.engineerId(), request.certificationId(),
                request.acquiredOn(), request.expiresOn(), request.certificateNumber()));
    }

    @PostMapping(value = "/certifications/{recordId}/evidence", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResult<CertificationLearningGapSelfService.CertificationEvidenceUpload> uploadEvidence(
            @PathVariable Long recordId, @RequestParam("file") MultipartFile file) {
        return ApiResult.success(selfService.uploadEvidence(userId(), recordId, file));
    }

    @PostMapping("/certifications/{recordId}/withdraw")
    public ApiResult<CertificationLifecycleActionView> withdraw(@PathVariable Long recordId,
                                                                 @RequestBody(required = false) StateCommand command) {
        return ApiResult.success(selfService.withdrawCertification(userId(), recordId, version(command), reason(command)));
    }

    @PostMapping("/certifications/{recordId}/correct")
    public ApiResult<CertificationLifecycleActionView> correct(@PathVariable Long recordId,
                                                                @RequestBody CertificationCorrectionRequest request) {
        return ApiResult.success(selfService.correctCertification(userId(), recordId, request.expectedVersion(),
                request.acquiredOn(), request.expiresOn(), request.reason()));
    }

    @PostMapping("/certifications/{recordId}/resubmit")
    public ApiResult<EngineerCertificationViewDto> resubmit(@PathVariable Long recordId,
                                                            @RequestBody(required = false) ResubmitRequest request) {
        return ApiResult.success(selfService.resubmitCertification(userId(), recordId,
                request == null ? null : request.expectedVersion(),
                request == null ? null : request.certificateNumber()));
    }

    @GetMapping("/learning-plans")
    public ApiResult<List<LearningPlanSelfView>> learningPlans() {
        return ApiResult.success(selfService.learningPlans(userId()));
    }

    @GetMapping("/learning-plans/{planId}")
    public ApiResult<LearningPlanSelfView> learningPlan(@PathVariable Long planId) {
        return ApiResult.success(selfService.learningPlan(userId(), planId));
    }

    @PostMapping("/learning-plans")
    public ApiResult<LearningPlanSelfView> createPlan(@RequestBody LearningPlan draft) {
        return ApiResult.success(selfService.createPlanView(userId(), draft));
    }

    @PutMapping("/learning-plans/{planId}")
    public ApiResult<LearningPlanSelfView> updatePlan(@PathVariable Long planId, @RequestBody LearningPlan draft) {
        return ApiResult.success(selfService.updatePlanView(userId(), planId, draft.getVersion(), draft));
    }

    @PostMapping("/learning-plans/{planId}/submit")
    public ApiResult<LearningPlanSelfView> submitPlan(@PathVariable Long planId, @RequestBody(required = false) PlanCommand command) {
        return ApiResult.success(selfService.submitPlanView(userId(), planId, version(command),
                command == null ? null : command.zeroCostReason()));
    }

    @PostMapping("/learning-plans/{planId}/withdraw")
    public ApiResult<LearningPlanSelfView> withdrawPlan(@PathVariable Long planId, @RequestBody PlanCommand command) {
        return ApiResult.success(selfService.withdrawPlanView(userId(), planId, version(command), reason(command)));
    }

    @PostMapping("/learning-plans/{planId}/resubmit")
    public ApiResult<LearningPlanSelfView> resubmitPlan(@PathVariable Long planId, @RequestBody PlanCommand command) {
        return ApiResult.success(selfService.resubmitPlan(userId(), planId, version(command)));
    }

    @PostMapping("/learning-plans/{planId}/enrollments")
    public ApiResult<com.ses.dto.certificationlearninggap.TrainingEnrollmentSelfView> enroll(@PathVariable Long planId, @RequestBody EnrollmentRequest request) {
        return ApiResult.success(selfService.enrollView(userId(), planId, request.expectedVersion(), request.courseId()));
    }

    @PostMapping("/enrollments/{enrollmentId}/start")
    public ApiResult<com.ses.dto.certificationlearninggap.TrainingEnrollmentSelfView> startEnrollment(@PathVariable Long enrollmentId,
                                                         @RequestBody StateCommand command) {
        return ApiResult.success(selfService.startEnrollmentView(userId(), enrollmentId, version(command)));
    }

    @PostMapping("/enrollments/{enrollmentId}/complete")
    public ApiResult<com.ses.dto.certificationlearninggap.TrainingEnrollmentSelfView> completeEnrollment(@PathVariable Long enrollmentId,
                                                             @RequestBody EnrollmentCompletionRequest request) {
        return ApiResult.success(selfService.completeEnrollmentView(userId(), enrollmentId, request.expectedVersion(),
                request.completedOn(), request.score()));
    }

    @PostMapping("/enrollments/{enrollmentId}/cancel")
    public ApiResult<com.ses.dto.certificationlearninggap.TrainingEnrollmentSelfView> cancelEnrollment(@PathVariable Long enrollmentId,
                                                          @RequestBody StateCommand command) {
        return ApiResult.success(selfService.cancelEnrollmentView(userId(), enrollmentId, version(command), reason(command)));
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> export(HttpServletResponse response) {
        // 見出し・状態は本人画面と同じ表示名で出す（内部名・状態コードをそのまま出さない。#1009）。
        StringBuilder csv = new StringBuilder();
        com.ses.common.util.CsvUtils.appendLine(csv,
                message("common.id", "ID"), message("myCertGap.col.certification", "資格"),
                message("myCertGap.col.acquiredOn", "取得日"), message("myCertGap.col.expiresOn", "期限"),
                message("myCertGap.col.state", "状態"),
                message("myCertGap.csv.evidenceCount", "証憑数"));
        for (CertificationSelfView item : selfService.certifications(userId())) {
            EngineerCertificationViewDto record = item.record();
            com.ses.common.util.CsvUtils.appendLine(csv,
                    value(record.getId()), record.getCertificationDisplayName(),
                    value(record.getAcquiredOn()), value(record.getExpiresOn()),
                    stateLabel(record.getRecordState()), String.valueOf(item.evidences().size()));
        }
        byte[] body = ("\uFEFF" + csv).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''my-certification-learning-gap.csv")
                .body(body);
    }

    private Long userId() { return SecurityUtils.currentUserId(); }

    private Integer version(StateCommand command) { return command == null ? null : command.expectedVersion(); }
    private Integer version(PlanCommand command) { return command == null ? null : command.expectedVersion(); }
    private String reason(StateCommand command) { return command == null ? null : command.reason(); }
    private String reason(PlanCommand command) { return command == null ? null : command.reason(); }
    private String value(Object value) { return value == null ? "" : value.toString(); }

    private String message(String key, String japaneseDefault) {
        return messageSource == null ? japaneseDefault
                : messageSource.getMessage(key, null, japaneseDefault,
                        org.springframework.context.i18n.LocaleContextHolder.getLocale());
    }

    /** 本人画面（my-certification-learning-skill-gap.js）と同じ certState 表示名。未知は状態不明。 */
    private String stateLabel(String state) {
        if (!StringUtils.hasText(state)) return "";
        return switch (state) {
            case "DRAFT" -> message("certGap.certState.draft", "下書き");
            case "SUBMITTED" -> message("certGap.certState.submitted", "申請中");
            case "VERIFIED" -> message("certGap.certState.verified", "確認済");
            case "ACTIVE" -> message("certGap.certState.active", "有効");
            case "EXPIRED" -> message("certGap.certState.expired", "期限切れ");
            case "REJECTED" -> message("certGap.certState.rejected", "却下");
            case "CANCELLED" -> message("certGap.certState.cancelled", "取消済");
            case "SUPERSEDED" -> message("certGap.certState.superseded", "差し替え済");
            default -> message("certGap.state.unknown", "状態不明");
        };
    }
    private String safeFileName(String value) { return StringUtils.hasText(value) ? value.replaceAll("[\\\\\"\\r\\n]", "_") : "evidence.bin"; }

    public record CertificationApplyRequest(Long engineerId, Long certificationId, LocalDate acquiredOn,
                                            LocalDate expiresOn, String certificateNumber) { }
    public record CertificationCorrectionRequest(Integer expectedVersion, LocalDate acquiredOn, LocalDate expiresOn,
                                                String reason) { }
    public record ResubmitRequest(Integer expectedVersion, String certificateNumber) { }
    public record StateCommand(Integer expectedVersion, String reason) { }
    public record PlanCommand(Integer expectedVersion, String reason, String zeroCostReason) { }
    public record EnrollmentRequest(Integer expectedVersion, Long courseId) { }
    public record EnrollmentCompletionRequest(Integer expectedVersion, LocalDate completedOn,
                                             java.math.BigDecimal score) { }
}
