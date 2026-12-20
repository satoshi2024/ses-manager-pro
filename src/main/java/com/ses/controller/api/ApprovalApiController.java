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
        StringBuilder csv = new StringBuilder("field,label,before,after,changed,masked\r\n");
        view.diff().forEach(d -> csv.append(csv(d.field())).append(',')
                .append(csv(d.label())).append(',').append(csv(string(d.before())))
                .append(',').append(csv(string(d.after()))).append(',')
                .append(d.changed()).append(',').append(d.masked()).append("\r\n"));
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

    private String csv(String value) {
        String safe = value == null ? "" : value.replace("\r", " ").replace("\n", " ");
        return "\"" + safe.replace("\"", "\"\"") + "\"";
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
