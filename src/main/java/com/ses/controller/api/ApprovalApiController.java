package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.approval.ApprovalActionRequest;
import com.ses.dto.approval.ApprovalActionResult;
import com.ses.dto.approval.ApprovalRequestCreateRequest;
import com.ses.dto.approval.ApprovalRequestListResponse;
import com.ses.dto.approval.ApprovalRequestView;
import com.ses.dto.approval.ApprovalResubmitRequest;
import com.ses.entity.ApprovalRequest;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.approval.ApprovalRequestCommand;
import com.ses.service.approval.ApprovalTargetAdapter;
import com.ses.service.approval.ApprovalViewService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 承認engine core向けの汎用API（F1）。対象業務の申請は専用endpoint（見積送信ボタン等）が
 * 権限・組織scopeを検証し、adapterのsnapshot／業務検査を通して作成する。
 * 本controllerの作成入口はadapterを持たない汎用種別だけを受け付ける。
 */
@RestController
@RequestMapping("/api/approval/requests")
public class ApprovalApiController {

    private final ApprovalEngineService approvalEngineService;
    private final ApprovalViewService approvalViewService;
    private final List<ApprovalTargetAdapter> adapters;

    /** CSV見出し・値を表示言語で出す（#1009）。未配線sliceでは画面の日本語表示名。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;

    @Autowired
    public ApprovalApiController(ApprovalEngineService approvalEngineService,
                                 ApprovalViewService approvalViewService,
                                 List<ApprovalTargetAdapter> adapters) {
        this.approvalEngineService = approvalEngineService;
        this.approvalViewService = approvalViewService;
        this.adapters = adapters == null ? List.of() : adapters;
    }

    /** 既存の直接テストconstructorを維持する（adapter未配線slice）。 */
    public ApprovalApiController(ApprovalEngineService approvalEngineService,
                                 ApprovalViewService approvalViewService) {
        this(approvalEngineService, approvalViewService, List.of());
    }

    @PostMapping
    public ApiResult<ApprovalRequest> create(@Valid @RequestBody ApprovalRequestCreateRequest body) {
        // adapterを持つ業務種別をここで受けると、クライアント指定のpayload／diff／金額／
        // 対象version／組織をそのまま保存し、専用endpointの権限・組織scope（原価閲覧権限等）と
        // adapterのsnapshot再生成・業務検査（未来のBP支払日、無効な解約等）を迂回できる。
        // registryへ流しても専用endpoint側の権限・scope検査は再現できないため、業務種別は
        // 専用画面からの申請だけに限る。adapterの無い汎用種別は従来どおり受け付ける。
        String requestType = body.requestType() == null ? "" : body.requestType().trim();
        if (adapters.stream().anyMatch(a -> a.supportedRequestTypes().contains(requestType))) {
            throw BusinessException.of(403, "error.approval.dedicatedEndpointRequired");
        }
        ApprovalRequestCommand command = new ApprovalRequestCommand(
                body.requestType(), body.targetType(), body.targetId(), body.targetVersion(),
                SecurityUtils.currentUserId(), body.organizationId(), body.amountSnapshot(),
                body.payload(), body.diff(), body.idempotencyKey());
        return ApiResult.success(approvalEngineService.request(command));
    }

    @GetMapping
    public ApiResult<ApprovalRequestListResponse> list(
            @RequestParam(defaultValue = "inbox") String view,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long pageSize,
            Authentication authentication) {
        return ApiResult.success(approvalViewService.list(view, status, page, pageSize,
                SecurityUtils.currentUserId(), SecurityUtils.currentRole(), authentication));
    }

    @GetMapping("/{id}")
    public ApiResult<ApprovalRequestView> detail(@PathVariable Long id, Authentication authentication) {
        return ApiResult.success(approvalViewService.detail(id, SecurityUtils.currentUserId(),
                SecurityUtils.currentRole(), authentication));
    }

    /** 詳細画面と同じマスク済み差分だけをCSV化する。生のdiff_jsonは直接返さない。 */
    @GetMapping(value = "/{id}/export", produces = "text/csv;charset=UTF-8")
    public ResponseEntity<byte[]> export(@PathVariable Long id, Authentication authentication) {
        ApprovalRequestView view = approvalViewService.detail(id, SecurityUtils.currentUserId(),
                SecurityUtils.currentRole(), authentication);
        // 見出しは詳細画面と同じ表示名、変更有無・値非表示は true/false でなくはい/いいえで出す（#1009）。
        // 項目コード列は表示名（項目）と対で残す。変更前後の状態コードも画面と同じ表示名へ写す。
        StringBuilder csv = new StringBuilder();
        com.ses.common.util.CsvUtils.appendLine(csv,
                message("approval.csv.fieldCode", "項目コード"),
                message("approval.diff.field", "項目"),
                message("approval.diff.before", "変更前"),
                message("approval.diff.after", "変更後"),
                message("approval.csv.changed", "変更有無"),
                message("approval.csv.masked", "値非表示"));
        view.diff().forEach(d -> com.ses.common.util.CsvUtils.appendLine(csv,
                d.field(), d.label(), diffValueLabel(string(d.before())),
                diffValueLabel(string(d.after())), yesNo(d.changed()), yesNo(d.masked())));
        // UTF-8 BOM + RFC4180（真のCRLF）。Excelが1行に潰さない。
        byte[] bom = new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] csvBytes = csv.toString().getBytes(StandardCharsets.UTF_8);
        byte[] body = new byte[bom.length + csvBytes.length];
        System.arraycopy(bom, 0, body, 0, bom.length);
        System.arraycopy(csvBytes, 0, body, bom.length, csvBytes.length);
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=approval-" + id + "-diff.csv")
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8")).body(body);
    }

    private String message(String key, String japaneseDefault) {
        return messageSource == null ? japaneseDefault
                : messageSource.getMessage(key, null, japaneseDefault,
                        org.springframework.context.i18n.LocaleContextHolder.getLocale());
    }

    private String yesNo(boolean value) {
        return value ? message("common.yes", "はい") : message("common.no", "いいえ");
    }

    /** 詳細画面（approval.js APPROVAL_DIFF_VALUE_KEYS）と同じ状態コード表示名。 */
    private String diffValueLabel(String value) {
        if (value == null) return "";
        return switch (value) {
            case "OPEN" -> message("approval.diffValue.OPEN", "未締め");
            case "CLOSED" -> message("approval.diffValue.CLOSED", "締め済");
            case "DRAFT" -> message("approval.diffValue.DRAFT", "下書き");
            case "SUBMITTED" -> message("approval.diffValue.SUBMITTED", "提出済");
            case "APPROVED" -> message("approval.diffValue.APPROVED", "承認済");
            case "REJECTED" -> message("approval.diffValue.REJECTED", "差戻し");
            case "CANCELLED" -> message("approval.diffValue.CANCELLED", "取消");
            case "PENDING" -> message("approval.diffValue.PENDING", "承認待ち");
            case "WAIVED" -> message("approval.diffValue.WAIVED", "免除");
            // #1524/#1526: 契約状態の4値も詳細画面（approval.js）と契約管理画面の表示名へ揃える。
            case "準備中" -> message("contract.status.preparing", "準備中");
            case "稼動中" -> message("contract.status.active", "稼働中");
            case "終了" -> message("contract.status.ended", "終了");
            case "解約" -> message("contract.status.cancelled", "解約");
            default -> value;
        };
    }

    private String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    @PostMapping("/{id}/approve")
    public ApiResult<ApprovalActionResult> approve(@PathVariable Long id, @RequestBody(required = false) ApprovalActionRequest body) {
        // 競合で適用されなかった承認も処理自体は完了するが、成功と区別できるよう
        // 操作後の状態を返す（#628）。画面は conflict で未適用を明示する。
        return ApiResult.success(new ApprovalActionResult(
                approvalEngineService.approve(id, SecurityUtils.currentUserId(), comment(body))));
    }

    @PostMapping("/{id}/reject")
    public ApiResult<Void> reject(@PathVariable Long id, @RequestBody(required = false) ApprovalActionRequest body) {
        approvalEngineService.reject(id, SecurityUtils.currentUserId(), comment(body));
        return ApiResult.success(null);
    }

    @PostMapping("/{id}/return")
    public ApiResult<Void> returnForRevision(@PathVariable Long id,
                                              @RequestBody(required = false) ApprovalActionRequest body) {
        approvalEngineService.returnForRevision(id, SecurityUtils.currentUserId(), comment(body));
        return ApiResult.success(null);
    }

    @PostMapping("/{id}/resubmit")
    public ApiResult<ApprovalRequest> resubmit(@PathVariable Long id,
                                                @RequestBody(required = false) ApprovalResubmitRequest body) {
        ApprovalResubmitRequest req = body == null ? new ApprovalResubmitRequest(null, null, null, null) : body;
        return ApiResult.success(approvalEngineService.resubmit(id, SecurityUtils.currentUserId(),
                req.payload(), req.diff(), req.amountSnapshot(), req.comment()));
    }

    @PostMapping("/{id}/withdraw")
    public ApiResult<Void> withdraw(@PathVariable Long id,
                                    @RequestBody(required = false) ApprovalActionRequest body) {
        approvalEngineService.withdraw(id, SecurityUtils.currentUserId(), comment(body));
        return ApiResult.success(null);
    }

    private String comment(ApprovalActionRequest body) {
        return body == null ? null : body.comment();
    }
}
