package com.ses.controller.api.portal;

import com.ses.common.result.ApiResult;
import com.ses.dto.portal.PortalBpAvailabilityDto;
import com.ses.dto.portal.PortalBpAvailabilityRequest;
import com.ses.dto.portal.PortalBpBankAccountRequest;
import com.ses.dto.portal.PortalBpPaymentDto;
import com.ses.dto.portal.PortalBpSubmissionDto;
import com.ses.portal.PortalLoginUser;
import com.ses.service.portal.PortalAuthorizationService;
import com.ses.service.portal.PortalBpService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * BPポータルAPI（/api/portal/bp/**。R3）。
 * 全endpointはPortalAuthorizationServiceが解決した自社bp_company_idをSQL境界に使い、
 * 他BPのID直接指定は404秘匿になる（R4.3・R5）。金額・支払状態の変更APIは存在させない（R3.3）。
 */
@RestController
@RequestMapping("/api/portal/bp")
@RequiredArgsConstructor
public class PortalBpApiController {

    private final PortalBpService bpService;
    private final PortalAuthorizationService authorizationService;
    private final com.ses.service.portal.PortalAuditService auditService;
    private final com.ses.service.BpOrderService bpOrderService;

    private void audit(String action, String targetType, Long targetId, jakarta.servlet.http.HttpServletRequest request) {
        try {
            auditService.record(authorizationService.requireUser(), action, targetType, targetId, request);
        } catch (RuntimeException ignored) {
            // 監査はbest-effort
        }
    }

    private PortalLoginUser bpUser() {
        PortalLoginUser user = authorizationService.requireUser();
        if (!authorizationService.isBpOrg(user)) {
            throw com.ses.common.exception.BusinessException.of(403, "error.forbidden");
        }
        return user;
    }

    private Long bpCompanyId() {
        return bpUser().getBpCompanyId();
    }

    // ===== 空き要員（R3.1） =====

    @GetMapping("/availabilities")
    public ApiResult<com.baomidou.mybatisplus.extension.plugins.pagination.Page<PortalBpAvailabilityDto>> availabilities(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "20") long size) {
        return ApiResult.success(bpService.availabilities(current, size, bpCompanyId()));
    }

    @PostMapping("/availabilities")
    public ApiResult<PortalBpAvailabilityDto> createAvailability(
            @Valid @RequestBody PortalBpAvailabilityRequest request) {
        return ApiResult.success(bpService.createAvailability(bpCompanyId(), request));
    }

    @PutMapping("/availabilities/{id}")
    public ApiResult<PortalBpAvailabilityDto> updateAvailability(
            @PathVariable Long id, @Valid @RequestBody PortalBpAvailabilityRequest request) {
        return ApiResult.success(bpService.updateAvailability(id, bpCompanyId(), request));
    }

    @PostMapping("/availabilities/{id}/stop")
    public ApiResult<Void> stopAvailability(@PathVariable Long id) {
        bpService.stopAvailability(id, bpCompanyId());
        return ApiResult.success(null);
    }

    // ===== 発注・作業実績（R3.2。受領確認のみ変更可） =====

    @GetMapping("/payments")
    public ApiResult<com.baomidou.mybatisplus.extension.plugins.pagination.Page<PortalBpPaymentDto>> payments(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "20") long size,
            @RequestParam(required = false) String status) {
        return ApiResult.success(bpService.payments(current, size, bpCompanyId(), status));
    }

    @GetMapping("/payments/{id}")
    public ApiResult<PortalBpPaymentDto> payment(@PathVariable Long id) {
        return ApiResult.success(bpService.payment(id, bpCompanyId()));
    }

    /** 受領確認の一回性CAS（R3.2）。 */
    @PostMapping("/payments/{id}/confirm-receipt")
    public ApiResult<Void> confirmReceipt(@PathVariable Long id, jakarta.servlet.http.HttpServletRequest request) {
        bpService.confirmReceipt(id, bpCompanyId());
        // 監査は業務処理の成功後にだけ書く（#849。400/409拒否分を実行済みのように残さない）
        audit("CONFIRM_RECEIPT", "BP_PAYMENT", id, request);
        return ApiResult.success(null);
    }

    // ===== 請求書/作業報告書の提出（R3.2。archive scan通過後のみ公開: R4.4） =====

    @PostMapping("/payments/{id}/submissions")
    public ApiResult<PortalBpSubmissionDto> submitDocument(@PathVariable Long id, jakarta.servlet.http.HttpServletRequest request,
                                                           @RequestParam("file") MultipartFile file) {
        if (file.isEmpty()) {
            throw com.ses.common.exception.BusinessException.of(400, "error.portal.bp.documentRequired");
        }
        try {
            PortalBpSubmissionDto submitted = bpService.submitDocument(id, bpCompanyId(),
                    file.getOriginalFilename(), file.getContentType(), file.getBytes());
            audit("SUBMIT", "BP_PAYMENT", id, request);
            return ApiResult.success(submitted);
        } catch (IOException e) {
            throw com.ses.common.exception.BusinessException.of(400, "error.portal.bp.documentReadFailed");
        }
    }

    @GetMapping("/payments/{id}/submissions")
    public ApiResult<List<PortalBpSubmissionDto>> submissions(@PathVariable Long id) {
        return ApiResult.success(bpService.submissions(id, bpCompanyId()));
    }

    @GetMapping("/payments/{paymentId}/submissions/{documentId}/download")
    public ResponseEntity<InputStreamResource> downloadSubmission(@PathVariable Long paymentId,
                                                                  @PathVariable Long documentId,
                                                                  jakarta.servlet.http.HttpServletRequest request) {
        // ファイル名を先に解決する。ストリームを開いた後に例外になると閉じられない。
        String fileName = bpService.downloadSubmissionFileName(documentId, paymentId, bpCompanyId());
        InputStream stream = bpService.downloadSubmission(documentId, paymentId, bpCompanyId());
        audit("DOWNLOAD_SUBMISSION", "BP_PAYMENT", paymentId, request);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename*=UTF-8''" + URLEncoder.encode(fileName,
                                StandardCharsets.UTF_8).replace("+", "%20"))
                .body(new InputStreamResource(stream));
    }

    // ===== BP注文書（#827。最新版のみ・自社宛てのみ、受領確認と注文請書upload可） =====

    @GetMapping("/orders")
    public ApiResult<List<com.ses.dto.bporder.BpOrderDto>> orders() {
        return ApiResult.success(bpOrderService.portalList(bpCompanyId()));
    }

    /** 注文書PDFのdownload。他BP宛てのID直接指定は404秘匿（service側境界）。 */
    @GetMapping("/orders/{id}/pdf")
    public org.springframework.http.ResponseEntity<byte[]> orderPdf(
            @PathVariable Long id, jakarta.servlet.http.HttpServletRequest request) {
        byte[] pdf = bpOrderService.portalDownloadPdf(id, bpCompanyId());
        // 監査は業務処理の成功後にだけ書く（#859。404拒否分を実行済みのように残さない）
        audit("DOWNLOAD_BP_ORDER", "BP_ORDER", id, request);
        return org.springframework.http.ResponseEntity.ok()
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"bp_order_" + id + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    /** 注文書の受領確認（最新版のみ。受領済みへの再確認は冪等）。 */
    @PostMapping("/orders/{id}/acknowledge")
    public ApiResult<com.ses.dto.bporder.BpOrderDto> acknowledgeOrder(
            @PathVariable Long id, jakarta.servlet.http.HttpServletRequest request) {
        PortalLoginUser user = bpUser();
        com.ses.dto.bporder.BpOrderDto acknowledged = bpOrderService.acknowledge(id, user.getBpCompanyId(),
                user.getPortalUserId());
        audit("ACKNOWLEDGE_BP_ORDER", "BP_ORDER", id, request);
        return ApiResult.success(acknowledged);
    }

    /** 注文請書PDFのuploadによる受領（台帳INCOMINGへ登録。受領済み版は409）。 */
    @PostMapping("/orders/{id}/acknowledge-upload")
    public ApiResult<com.ses.dto.bporder.BpOrderDto> uploadOrderAcknowledgement(
            @PathVariable Long id, jakarta.servlet.http.HttpServletRequest request,
            @RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw com.ses.common.exception.BusinessException.of(400, "error.portal.bp.documentRequired");
        }
        PortalLoginUser user = bpUser();
        com.ses.dto.bporder.BpOrderDto acknowledged = bpOrderService.uploadAcknowledgement(id, user.getBpCompanyId(),
                user.getPortalUserId(), file);
        audit("UPLOAD_BP_ORDER_ACK", "BP_ORDER", id, request);
        return ApiResult.success(acknowledged);
    }

    // ===== 支払状況（R3.3。参照のみ） =====

    // ===== 口座変更申請（R3.4） =====

    @GetMapping("/bank-accounts")
    public ApiResult<List<com.ses.dto.bpcompany.BpBankAccountDto>> bankAccounts() {
        return ApiResult.success(bpService.bankAccounts(bpCompanyId()));
    }

    @PostMapping("/bank-accounts")
    public ApiResult<Void> requestBankAccountChange(@Valid @RequestBody PortalBpBankAccountRequest request,
                                                     jakarta.servlet.http.HttpServletRequest httpRequest) {
        bpService.requestBankAccountChange(bpCompanyId(), request);
        audit("BANK_REQUEST", "BP_BANK_ACCOUNT", null, httpRequest);
        return ApiResult.success(null);
    }
}
