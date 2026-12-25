package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.health.HealthDtos;
import com.ses.entity.DoctorInterview;
import com.ses.entity.HealthCheckup;
import com.ses.entity.HealthCheckupItemResult;
import com.ses.entity.HealthPolicy;
import com.ses.entity.HealthRetentionSetting;
import com.ses.entity.HealthWorker;
import com.ses.entity.LaborWorkplace;
import com.ses.entity.StressCheckGroupAnalysis;
import com.ses.entity.StressCheckRound;
import com.ses.service.health.HealthServiceImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

/**
 * 健康管理のAPI（#1260〜#1263）。rootごとにresourceを分け、指名者だけが到達できる。
 * 管理者・HRも割当てが無ければ403（AuthorizationServiceImpl と service の両方で確かめる）。
 */
public final class HealthApiControllers {

    private HealthApiControllers() {
    }

    /** CSVはUTF-8だけ。Shift_JISを文字化けのまま保存しない（#1375）。 */
    static String decodeCsv(MultipartFile file) throws Exception {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(file.getBytes())).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            throw com.ses.common.exception.BusinessException.of(400, "error.health.csvEncoding");
        }
    }

    static ResponseEntity<InputStreamResource> pdf(InputStream in, String name) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(new InputStreamResource(in));
    }

    /** 事業場・対象者・規程・保存期間・廃棄（health-worker）。 */
    @RestController
    @RequestMapping("/api/health-workers")
    @RequiredArgsConstructor
    public static class WorkerController {
        private final HealthServiceImpl health;

        @GetMapping("/foundation")
        public ApiResult<HealthDtos.FoundationView> foundation() {
            return ApiResult.success(health.foundation());
        }

        @PostMapping("/workplaces")
        public ApiResult<LaborWorkplace> saveWorkplace(@RequestBody LaborWorkplace input) {
            return ApiResult.success(health.saveWorkplace(input));
        }

        @PutMapping("/workplaces/{id}")
        public ApiResult<LaborWorkplace> updateWorkplace(@PathVariable Long id,
                                                         @RequestBody LaborWorkplace input) {
            input.setId(id);
            return ApiResult.success(health.saveWorkplace(input));
        }

        @PostMapping(value = "/policies", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
        public ApiResult<HealthPolicy> savePolicy(
                @RequestParam String versionLabel,
                @RequestParam String decidedOn,
                @RequestParam(required = false) String notifiedOn,
                @RequestParam(required = false) String effectiveFrom,
                @RequestParam(required = false) String effectiveTo,
                @RequestParam(required = false) MultipartFile file) {
            HealthPolicy policy = new HealthPolicy();
            policy.setVersionLabel(versionLabel);
            policy.setDecidedOn(LocalDate.parse(decidedOn));
            policy.setNotifiedOn(notifiedOn == null || notifiedOn.isBlank() ? null : LocalDate.parse(notifiedOn));
            policy.setEffectiveFrom(effectiveFrom == null || effectiveFrom.isBlank() ? null : LocalDate.parse(effectiveFrom));
            policy.setEffectiveTo(effectiveTo == null || effectiveTo.isBlank() ? null : LocalDate.parse(effectiveTo));
            return ApiResult.success(health.savePolicy(policy, file));
        }

        @GetMapping("/policies/{id}/download")
        public ResponseEntity<InputStreamResource> downloadPolicy(@PathVariable Long id) {
            return pdf(health.openPolicyDocument(id), "health-policy.pdf");
        }

        @PutMapping("/retention")
        public ApiResult<HealthRetentionSetting> saveRetention(@RequestBody HealthRetentionSetting input) {
            return ApiResult.success(health.saveRetention(input));
        }

        @GetMapping
        public ApiResult<List<HealthDtos.WorkerView>> workers(
                @RequestParam(required = false) Long workplaceId) {
            return ApiResult.success(health.workers(workplaceId));
        }

        @GetMapping("/{id}")
        public ApiResult<HealthDtos.WorkerView> worker(@PathVariable Long id) {
            return ApiResult.success(health.workerDetail(id));
        }

        @PostMapping
        public ApiResult<HealthWorker> saveWorker(@RequestBody HealthWorker input) {
            return ApiResult.success(health.saveWorker(input));
        }

        @PutMapping("/{id}")
        public ApiResult<HealthWorker> updateWorker(@PathVariable Long id, @RequestBody HealthWorker input) {
            input.setId(id);
            return ApiResult.success(health.saveWorker(input));
        }

        @GetMapping("/disposal-candidates")
        public ApiResult<List<HealthDtos.DisposalCandidate>> disposalCandidates() {
            return ApiResult.success(health.disposalCandidates());
        }

        @DeleteMapping("/disposal/{kind}/{id}")
        public ApiResult<Boolean> dispose(@PathVariable String kind, @PathVariable Long id) {
            health.dispose(kind, id);
            return ApiResult.success(true);
        }
    }

    /** 健康診断（health-check）。 */
    @RestController
    @RequestMapping("/api/health-checks")
    @RequiredArgsConstructor
    public static class CheckupController {
        private final HealthServiceImpl health;

        @GetMapping
        public ApiResult<HealthDtos.CheckupListView> list(
                @RequestParam(required = false) Long workplaceId,
                @RequestParam(required = false) Integer fiscalYear,
                @RequestParam(required = false) String status,
                @RequestParam(required = false) String checkupType) {
            return ApiResult.success(health.checkups(workplaceId, fiscalYear, status, checkupType));
        }

        @GetMapping("/{id}")
        public ApiResult<HealthDtos.CheckupView> detail(@PathVariable Long id) {
            return ApiResult.success(health.checkupDetail(id));
        }

        @GetMapping("/plan-preview")
        public ApiResult<HealthDtos.PlanPreview> planPreview(
                @RequestParam(required = false) Long workplaceId,
                @RequestParam(required = false) String checkupType,
                @RequestParam(required = false) Integer fiscalYear) {
            return ApiResult.success(health.checkupPlanPreview(workplaceId, checkupType, fiscalYear));
        }

        /** 受診日で切り替わる項目定義（#1357）。 */
        @GetMapping("/item-defs")
        public ApiResult<List<com.ses.entity.HealthCheckupItemDef>> itemDefs(
                @RequestParam(required = false) LocalDate date) {
            return ApiResult.success(health.itemDefsForDate(date));
        }

        @PostMapping("/plan")
        public ApiResult<Map<String, Integer>> createPlan(@RequestBody Map<String, Object> body) {
            Long workplaceId = body.get("workplaceId") == null ? null
                    : Long.valueOf(String.valueOf(body.get("workplaceId")));
            Integer fiscalYear = body.get("fiscalYear") == null ? null
                    : Integer.valueOf(String.valueOf(body.get("fiscalYear")));
            String type = body.get("checkupType") == null ? null : String.valueOf(body.get("checkupType"));
            return ApiResult.success(Map.of("created", health.createCheckupPlan(workplaceId, fiscalYear, type)));
        }

        @GetMapping("/specific-candidates")
        public ApiResult<List<HealthDtos.WorkerView>> specificCandidates() {
            return ApiResult.success(health.specificWorkCandidates());
        }

        public record SaveRequest(HealthCheckup checkup, List<HealthCheckupItemResult> items) {
        }

        @PostMapping
        public ApiResult<HealthCheckup> save(@RequestBody SaveRequest request) {
            return ApiResult.success(health.saveCheckup(request.checkup(), request.items(), null));
        }

        @PutMapping("/{id}")
        public ApiResult<HealthCheckup> update(@PathVariable Long id, @RequestBody SaveRequest request) {
            request.checkup().setId(id);
            return ApiResult.success(health.saveCheckup(request.checkup(), request.items(), null));
        }

        @PostMapping(value = "/{id}/document", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
        public ApiResult<HealthCheckup> uploadDocument(@PathVariable Long id,
                                                       @RequestParam MultipartFile file) {
            health.require(HealthServiceImpl.CHECKUP_EDIT);
            HealthCheckup checkup = health.requireCheckup(id);
            return ApiResult.success(health.saveCheckup(checkup, null, file));
        }

        @GetMapping("/{id}/document/download")
        public ResponseEntity<InputStreamResource> download(@PathVariable Long id) {
            health.require(HealthServiceImpl.CHECKUP_VIEW);
            HealthCheckup checkup = health.requireCheckup(id);
            if (checkup.getDocumentId() == null) {
                throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
            }
            return pdf(health.openHealthDocument(checkup.getDocumentId(), checkup.getWorkerId(), "CHECKUP"),
                    "health-checkup.pdf");
        }

        @GetMapping("/{id}/submitted-document/download")
        public ResponseEntity<InputStreamResource> downloadSubmitted(@PathVariable Long id) {
            return pdf(health.openSubmittedCheckupDocument(id), "health-checkup-submitted.pdf");
        }

        @GetMapping("/managers")
        public ApiResult<List<HealthDtos.Option>> managers() {
            return ApiResult.success(health.restrictionManagers());
        }

        @PostMapping("/{id}/confirm-submission")
        public ApiResult<HealthCheckup> confirmSubmission(@PathVariable Long id,
                                                          @RequestBody Map<String, Object> body) {
            boolean confirm = Boolean.TRUE.equals(body.get("confirm"));
            return ApiResult.success(health.confirmSubmittedDocument(id, confirm));
        }

        /** 取込み前の確認（#1374）。検証だけ行い、1件も入れない。 */
        @PostMapping(value = "/import-csv/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
        public ApiResult<HealthDtos.CsvPreview> previewCsv(
                @RequestParam MultipartFile file,
                @RequestParam(required = false) Integer fiscalYear) throws Exception {
            return ApiResult.success(health.previewCheckupCsv(decodeCsv(file), fiscalYear));
        }

        @PostMapping(value = "/import-csv", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
        public ApiResult<HealthDtos.CsvImportResult> importCsv(
                @RequestParam MultipartFile file,
                @RequestParam(required = false) Integer fiscalYear) throws Exception {
            return ApiResult.success(health.importCheckupCsv(decodeCsv(file), fiscalYear));
        }

        @GetMapping("/report")
        public ApiResult<HealthDtos.CheckupReportView> report(
                @RequestParam Long workplaceId,
                @RequestParam(required = false) Integer fiscalYear) {
            return ApiResult.success(health.checkupReport(workplaceId, fiscalYear));
        }

        @PostMapping("/report-submitted")
        public ApiResult<Boolean> reportSubmitted(@RequestBody Map<String, Object> body) {
            health.recordCheckupReportSubmitted(
                    Long.valueOf(String.valueOf(body.get("workplaceId"))),
                    body.get("fiscalYear") == null ? null : Integer.valueOf(String.valueOf(body.get("fiscalYear"))),
                    LocalDate.parse(String.valueOf(body.get("submittedDate"))));
            return ApiResult.success(true);
        }

        @PostMapping("/{id}/share-restriction")
        public ApiResult<Boolean> shareRestriction(@PathVariable Long id,
                                                   @RequestBody Map<String, Object> body) {
            health.shareRestriction(id, Long.valueOf(String.valueOf(body.get("managerUserId"))),
                    String.valueOf(body.get("restrictionNote")));
            return ApiResult.success(true);
        }
    }

    /** 面接指導（doctor-interview）。 */
    @RestController
    @RequestMapping("/api/doctor-interviews")
    @RequiredArgsConstructor
    public static class InterviewController {
        private final HealthServiceImpl health;

        @GetMapping("/candidates")
        public ApiResult<List<HealthDtos.InterviewCandidate>> candidates(
                @RequestParam(required = false) String month) {
            return ApiResult.success(health.interviewCandidates(
                    month == null || month.isBlank() ? null : YearMonth.parse(month)));
        }

        @GetMapping
        public ApiResult<List<HealthDtos.InterviewView>> list(
                @RequestParam(required = false) String status) {
            return ApiResult.success(health.interviews(status));
        }

        @GetMapping("/{id}")
        public ApiResult<HealthDtos.InterviewView> detail(@PathVariable Long id) {
            return ApiResult.success(health.interviewDetail(id));
        }

        @PostMapping("/create")
        public ApiResult<DoctorInterview> create(@RequestBody Map<String, Object> body) {
            Long workerId = Long.valueOf(String.valueOf(body.get("workerId")));
            YearMonth month = body.get("month") == null ? null : YearMonth.parse(String.valueOf(body.get("month")));
            boolean notify = Boolean.TRUE.equals(body.get("notifyWorker"));
            return ApiResult.success(health.createInterview(workerId, month, notify));
        }

        @PostMapping("/{id}/notify")
        public ApiResult<DoctorInterview> notifyWorker(@PathVariable Long id) {
            return ApiResult.success(health.notifyInterview(id));
        }

        @PostMapping
        public ApiResult<DoctorInterview> save(@RequestBody DoctorInterview input) {
            return ApiResult.success(health.saveInterview(input, null));
        }

        @PutMapping("/{id}")
        public ApiResult<DoctorInterview> update(@PathVariable Long id, @RequestBody DoctorInterview input) {
            input.setId(id);
            return ApiResult.success(health.saveInterview(input, null));
        }

        @PostMapping(value = "/{id}/document", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
        public ApiResult<DoctorInterview> uploadDocument(@PathVariable Long id,
                                                         @RequestParam MultipartFile file) {
            return ApiResult.success(health.saveInterview(health.requireInterview(id), file));
        }

        @GetMapping("/{id}/document/download")
        public ResponseEntity<InputStreamResource> download(@PathVariable Long id) {
            health.require(HealthServiceImpl.INTERVIEW_VIEW);
            DoctorInterview interview = health.requireInterview(id);
            if (interview.getDocumentId() == null) {
                throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
            }
            return pdf(health.openHealthDocument(interview.getDocumentId(), interview.getWorkerId(),
                    "DOCTOR_INTERVIEW"), "doctor-interview.pdf");
        }
    }

    /** ストレスチェック（stress-check）。 */
    @RestController
    @RequestMapping("/api/stress-checks")
    @RequiredArgsConstructor
    public static class StressController {
        private final HealthServiceImpl health;

        @GetMapping
        public ApiResult<List<HealthDtos.StressRoundView>> list() {
            return ApiResult.success(health.stressRounds());
        }

        @GetMapping("/workplaces")
        public ApiResult<List<HealthDtos.Option>> workplaces() {
            return ApiResult.success(health.stressWorkplaces());
        }

        @GetMapping("/operators")
        public ApiResult<List<HealthDtos.Option>> operators() {
            return ApiResult.success(health.stressOperators());
        }

        @GetMapping("/{id}/rule-document/download")
        public ResponseEntity<InputStreamResource> downloadRule(@PathVariable Long id) {
            return pdf(health.openStressRuleDocument(id), "stress-check-rule.pdf");
        }

        @GetMapping("/{id}")
        public ApiResult<HealthDtos.StressRoundView> detail(@PathVariable Long id) {
            return ApiResult.success(health.stressRoundDetail(id));
        }

        @PostMapping
        public ApiResult<StressCheckRound> save(@RequestBody StressCheckRound input) {
            return ApiResult.success(health.saveStressRound(input, null));
        }

        @PutMapping("/{id}")
        public ApiResult<StressCheckRound> update(@PathVariable Long id, @RequestBody StressCheckRound input) {
            input.setId(id);
            return ApiResult.success(health.saveStressRound(input, null));
        }

        @PostMapping(value = "/{id}/rule-document", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
        public ApiResult<StressCheckRound> uploadRule(@PathVariable Long id,
                                                      @RequestParam MultipartFile file) {
            return ApiResult.success(health.saveStressRound(health.requireRound(id), file));
        }

        @PostMapping("/{id}/confirm-targets")
        public ApiResult<Map<String, Integer>> confirmTargets(@PathVariable Long id) {
            return ApiResult.success(Map.of("created", health.confirmStressTargets(id)));
        }

        @PostMapping("/{id}/invite")
        public ApiResult<Map<String, Integer>> invite(@PathVariable Long id,
                                                      @RequestBody(required = false) Map<String, Object> body) {
            boolean reminderOnly = body != null && Boolean.TRUE.equals(body.get("reminderOnly"));
            return ApiResult.success(Map.of("sent", health.inviteStressTargets(id, reminderOnly)));
        }

        @PostMapping(value = "/{id}/import-csv", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
        public ApiResult<HealthDtos.CsvImportResult> importCsv(@PathVariable Long id,
                                                               @RequestParam MultipartFile file) throws Exception {
            return ApiResult.success(health.importStressCsv(id, decodeCsv(file)));
        }

        @PostMapping("/{id}/group-analyses")
        public ApiResult<StressCheckGroupAnalysis> saveGroupAnalysis(
                @PathVariable Long id, @RequestBody StressCheckGroupAnalysis input) {
            input.setRoundId(id);
            return ApiResult.success(health.saveGroupAnalysis(input, null));
        }

        @PostMapping(value = "/group-analyses/{analysisId}/document",
                consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
        public ApiResult<Boolean> uploadGroupDocument(@PathVariable Long analysisId,
                                                      @RequestParam MultipartFile file) {
            // 集団分析の登録は saveGroupAnalysis 経由（人数の確認を含む）。ここでは文書だけ差し替える。
            health.require(HealthServiceImpl.STRESS_EDIT);
            StressCheckGroupAnalysis analysis = new StressCheckGroupAnalysis();
            analysis.setId(analysisId);
            // 既存行の値は service が引き継ぐため、ここでは最小限だけ渡す。
            health.attachGroupAnalysisDocument(analysisId, file);
            return ApiResult.success(true);
        }

        @GetMapping("/group-analyses/{analysisId}/document/download")
        public ResponseEntity<InputStreamResource> downloadGroup(@PathVariable Long analysisId) {
            return pdf(health.openGroupAnalysisDocument(analysisId), "stress-group-analysis.pdf");
        }

        @PostMapping("/group-analyses/{analysisId}/viewers")
        public ApiResult<Boolean> grantViewer(@PathVariable Long analysisId,
                                              @RequestBody Map<String, Object> body) {
            health.grantGroupViewer(analysisId, Long.valueOf(String.valueOf(body.get("userId"))),
                    LocalDate.parse(String.valueOf(body.get("expiresOn"))));
            return ApiResult.success(true);
        }

        @GetMapping("/{id}/report")
        public ApiResult<HealthDtos.StressReportView> report(@PathVariable Long id) {
            return ApiResult.success(health.stressReport(id));
        }

        @PostMapping("/{id}/report-submitted")
        public ApiResult<Boolean> reportSubmitted(@PathVariable Long id,
                                                  @RequestBody Map<String, Object> body) {
            health.recordStressReportSubmitted(id, LocalDate.parse(String.valueOf(body.get("submittedDate"))));
            return ApiResult.success(true);
        }
    }

    /** 本人の健康（全ロール共通。自分の分だけ）。 */
    @RestController
    @RequestMapping("/api/profile/health")
    @RequiredArgsConstructor
    public static class ProfileController {
        private final HealthServiceImpl health;

        @GetMapping
        public ApiResult<HealthDtos.ProfileHealthView> profile() {
            return ApiResult.success(health.profileHealth());
        }

        @GetMapping("/checkups/{id}/document/download")
        public ResponseEntity<InputStreamResource> downloadOwn(@PathVariable Long id) {
            return pdf(health.openOwnCheckupDocument(id), "health-checkup.pdf");
        }

        @PostMapping(value = "/checkups/{id}/submit-document",
                consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
        public ApiResult<HealthCheckup> submitDocument(@PathVariable Long id,
                                                       @RequestParam MultipartFile file) {
            return ApiResult.success(health.submitOwnCheckupDocument(id, file));
        }

        @PostMapping("/interviews/request")
        public ApiResult<DoctorInterview> requestInterview(
                @RequestBody(required = false) Map<String, Object> body) {
            Long interviewId = body == null || body.get("interviewId") == null ? null
                    : Long.valueOf(String.valueOf(body.get("interviewId")));
            String trigger = body == null || body.get("triggerType") == null ? null
                    : String.valueOf(body.get("triggerType"));
            Long roundId = body == null || body.get("stressRoundId") == null ? null
                    : Long.valueOf(String.valueOf(body.get("stressRoundId")));
            return ApiResult.success(health.requestOwnInterview(interviewId, trigger, roundId));
        }
    }
}
