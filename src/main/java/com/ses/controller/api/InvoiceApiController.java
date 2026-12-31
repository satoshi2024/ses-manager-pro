package com.ses.controller.api;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.common.util.PageUtils;
import com.ses.dto.InvoiceDetailDto;
import com.ses.dto.invoice.BpPaymentListDto;
import com.ses.dto.invoice.InvoiceGenerateRequest;
import com.ses.dto.invoice.InvoiceStatusUpdateRequest;
import com.ses.dto.invoice.AgingReportDto;
import com.ses.entity.Invoice;
import com.ses.dto.invoice.InvoicePaymentCreateRequest;
import jakarta.validation.Valid;
import com.ses.mapper.BpPaymentMapper;
import com.ses.service.InvoicePdfService;
import com.ses.service.InvoiceService;
import com.ses.service.EmailTemplateService;
import com.ses.service.CustomerContactService;
import com.ses.service.export.ExcelExportService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/invoices")
public class InvoiceApiController {

    @Autowired
    private InvoiceService invoiceService;

    @Autowired
    private InvoicePdfService invoicePdfService;

    @Autowired
    private EmailTemplateService emailTemplateService;

    @Autowired
    private BpPaymentMapper bpPaymentMapper;

    @Autowired
    private com.ses.service.approval.ApprovalTargetAdapterRegistry approvalTargetAdapterRegistry;

    @Autowired
    private ExcelExportService excelExportService;

    @Autowired
    private CustomerContactService customerContactService;

    @Autowired
    private com.ses.service.security.DataScopeService dataScopeService;

    @Autowired
    private com.ses.service.BpPaymentService bpPaymentService;

    @Autowired
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    // 仕訳リンクの有無判定（#1660）。会計スイッチOFF・未配線・法人範囲外では出さない。
    @Autowired(required = false)
    private com.ses.mapper.gl.GlEntryMapper glEntryMapper;

    @Autowired(required = false)
    private com.ses.service.gl.GlScopeService glScopeService;

    @Autowired(required = false)
    private com.ses.config.gl.GeneralLedgerProperties generalLedgerProperties;

    @GetMapping
    public ApiResult<?> list(@RequestParam(defaultValue = "1") long current,
                          @RequestParam(defaultValue = "10") long size,
                          @RequestParam(required = false) String month,
                          @RequestParam(required = false) Long customerId,
                          @RequestParam(required = false) String status,
                          @RequestParam(required = false) Boolean overdue) {
        // A7-11: PageUtils.safePage で size<=0 の全件取得と上限超過を防ぐ
        Page<Invoice> page = PageUtils.safePage(current, size);
        QueryWrapper<Invoice> query = new QueryWrapper<>();
        
        java.util.Set<Long> organizationInvoiceIds = effectiveInvoiceIds(month);
        if (organizationInvoiceIds != null) {
            if (organizationInvoiceIds.isEmpty()) return ApiResult.success(new Page<>());
            query.in("id", organizationInvoiceIds);
        }
        if (dataScopeService.isSalesDataScoped()) {
            java.util.Set<Long> allowedCustomers = dataScopeService.allowedCustomerIds();
            if (allowedCustomers.isEmpty()) return ApiResult.success(new Page<>());
            query.in("customer_id", allowedCustomers);
        }
        
        if (month != null && !month.isEmpty()) {
            query.eq("billing_month", month);
        }
        if (customerId != null) {
            query.eq("customer_id", customerId);
        }
        if (status != null && !status.isEmpty()) {
            query.eq("status", status);
        }
        // 支払期限超過(未入金かつ期限日 < 今日)のみに絞り込む
        if (Boolean.TRUE.equals(overdue)) {
            com.ses.service.InvoiceService.applyOverdueFilter(query);
        }
        query.orderByDesc("id");
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.invoice.InvoiceListDto> result =
                invoiceService.pageForList(page, query);
        markInvoiceGlEntryExists(result.getRecords());
        return ApiResult.success(result);
    }

    @PostMapping("/generate")
    public ApiResult<?> generate(@RequestBody InvoiceGenerateRequest request) {
        Invoice invoice = invoiceService.generate(request.getCustomerId(), request.getBillingMonth());
        return ApiResult.success(invoice);
    }

    @GetMapping("/{id}")
    public ApiResult<?> detail(@PathVariable Long id) {
        assertInvoiceVisible(id);
        return ApiResult.success(invoiceService.detail(id));
    }

    /** 請求書PDFダウンロード。 */
    @GetMapping("/{id}/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable Long id,
                                      @RequestParam(required = false) String lang,
                                      java.util.Locale locale) {
        assertInvoiceVisible(id);
        InvoiceDetailDto detail = invoiceService.detail(id);
        java.util.Locale target = com.ses.common.i18n.LocaleParam.parse(lang,
                locale != null ? locale : java.util.Locale.JAPANESE);
        byte[] bytes = invoicePdfService.generate(detail, target);
        String fileName = "請求書_" + detail.getInvoiceNo() + ".pdf";
        String encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename*=UTF-8''" + encoded)
                .body(bytes);
    }

    // ===== #824 手入力行・件名／備考・返還請求書 =====

    /** 手入力行（立替・調整）の追加。未送付・無入金のみ（service側で判定）。 */
    @PostMapping("/{id}/items")
    public ApiResult<?> addItem(@PathVariable Long id,
                                @RequestBody com.ses.dto.invoice.InvoiceItemCreateRequest request) {
        assertInvoiceVisible(id);
        return ApiResult.success(invoiceService.addManualItem(id, request));
    }

    @DeleteMapping("/{id}/items/{itemId}")
    public ApiResult<?> deleteItem(@PathVariable Long id, @PathVariable Long itemId) {
        assertInvoiceVisible(id);
        invoiceService.deleteManualItem(id, itemId);
        return ApiResult.success(null);
    }

    /** 件名・備考の更新。未送付・無入金のみ。 */
    @PutMapping("/{id}/subject")
    public ApiResult<?> updateSubject(@PathVariable Long id,
                                      @RequestBody com.ses.dto.invoice.InvoiceSubjectUpdateRequest request) {
        assertInvoiceVisible(id);
        return ApiResult.success(invoiceService.updateSubject(id, request));
    }

    /** 返還請求書の発行（送付済以降の原請求書に対して別番号で発行）。 */
    @PostMapping("/{id}/return")
    public ApiResult<?> createReturn(@PathVariable Long id,
                                     @RequestBody(required = false)
                                     com.ses.dto.invoice.InvoiceReturnRequest request) {
        assertInvoiceVisible(id);
        return ApiResult.success(invoiceService.createReturnInvoice(id, request));
    }

    @PutMapping("/{id}/status")
    public ApiResult<?> changeStatus(@PathVariable Long id, @RequestBody InvoiceStatusUpdateRequest request) {
        assertInvoiceVisible(id);
        String requestType = "送付済".equals(request.getStatus()) ? "invoice.send" : "invoice.status";
        java.util.Map<String, Object> command = new java.util.LinkedHashMap<>();
        command.put("operation", "send"); command.put("status", request.getStatus()); command.put("paidDate", request.getPaidDate());
        return ApiResult.success(approvalTargetAdapterRegistry.request(requestType, "INVOICE", id, command));
    }

    @PutMapping("/{id}/void")
    public ApiResult<?> voidInvoice(@PathVariable Long id) {
        assertInvoiceVisible(id);
        java.util.Map<String, Object> command = new java.util.LinkedHashMap<>(); command.put("operation", "void");
        return ApiResult.success(approvalTargetAdapterRegistry.request("invoice.void", "INVOICE", id, command));
    }

    // ===== 債権管理（ar-management / P2） =====

    @GetMapping("/{id}/payments")
    public ApiResult<?> listPayments(@PathVariable Long id,
                                     @RequestParam(defaultValue = "false") boolean includeCancelled) {
        assertInvoiceVisible(id);
        java.util.List<com.ses.dto.invoice.InvoicePaymentResponse> payments =
                invoiceService.listPayments(id, includeCancelled);
        markPaymentGlEntryExists(payments);
        return ApiResult.success(payments);
    }

    @PostMapping("/{id}/payments")
    public ApiResult<?> addPayment(@PathVariable Long id, @RequestBody @Valid InvoicePaymentCreateRequest request) {
        assertInvoiceVisible(id);
        return ApiResult.success(invoiceService.addPayment(id, request));
    }

    @DeleteMapping("/{id}/payments/{paymentId}")
    public ApiResult<?> deletePayment(@PathVariable Long id,
                                      @PathVariable Long paymentId,
                                      @RequestParam(required = false) String reason) {
        assertInvoiceVisible(id);
        // 削除は成功（#1570以降は非破壊取消）。freee側で手動の対応が要る場合は warnings（message key）を画面で警告する
        return ApiResult.success(invoiceService.deletePayment(id, paymentId, reason));
    }

    /** エイジング（債権年齢）レポート。asOf 省略時は今日基準。 */
    @GetMapping("/aging")
    public ApiResult<?> aging(@RequestParam(required = false)
                              @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return ApiResult.success(invoiceService.aging(asOf));
    }

    /** エイジング表のセル（顧客×区分×基準日）を構成する請求書明細（R3R-22）。 */
    @GetMapping("/aging/detail")
    public ApiResult<?> agingDetail(@RequestParam Long customerId,
                                    @RequestParam String bucket,
                                    @RequestParam(required = false)
                                    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        // 顧客スコープ検証（担当外顧客の明細を返さない）。
        if (dataScopeService.isSalesDataScoped()) {
            dataScopeService.assertAllowedCustomer(customerId);
        }
        return ApiResult.success(invoiceService.agingDetail(customerId, bucket, asOf));
    }

    /** エイジングレポートのExcel出力。 */
    @GetMapping("/aging-export")
    public ResponseEntity<byte[]> agingExport(@RequestParam(required = false)
                                              @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        AgingReportDto report = invoiceService.aging(asOf);
        byte[] bytes = excelExportService.exportAging(report);
        String fileName = "エイジングレポート_" + report.getAsOf() + ".xlsx";
        String encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .body(bytes);
    }

    /**
     * 督促画面で送る前に見る請求額・入金済み・残高（#1512）。
     * 範囲外の請求書は返さない（額も漏らさない）。
     */
    @GetMapping("/reminder-balances")
    public ApiResult<?> reminderBalances(@RequestParam List<Long> invoiceIds) {
        if (invoiceIds == null || invoiceIds.isEmpty() || invoiceIds.size() > 1000
                || invoiceIds.stream().allMatch(java.util.Objects::isNull)) {
            throw com.ses.common.exception.BusinessException.of(400, "error.common.invalidParameter");
        }
        return ApiResult.success(invoiceService.reminderBalances(invoiceIds));
    }

    /** 督促に使える雛形だけを返す（#1217。要員提案メール等を督促画面に並べない）。 */
    @GetMapping("/reminder-templates")
    public ApiResult<?> reminderTemplates() {
        return ApiResult.success(emailTemplateService.list().stream()
                .filter(com.ses.entity.EmailTemplate::hasInvoiceReminderType)
                .toList());
    }

    /** 請求書の顧客に対する、基準日時点で有効な督促宛先候補。 */
    @GetMapping("/{id}/recipient-candidates")
    public ApiResult<?> recipientCandidates(@PathVariable Long id) {
        assertInvoiceVisible(id);
        Invoice invoice = invoiceService.getById(id);
        return ApiResult.success(customerContactService.recipientCandidates(invoice.getCustomerId(), LocalDate.now()));
    }



    @PostMapping("/{id}/reminder")
    public ApiResult<?> sendReminder(@PathVariable Long id, @RequestBody ReminderRequest request) {
        assertInvoiceVisible(id);
        return ApiResult.success(invoiceService.sendReminder(id, request.getTemplateId(), request.getContactId(),
                Boolean.TRUE.equals(request.getUseLegacyRecipient())));
    }

    /** 請求書単位の督促履歴（宛先・件名・状態・日時・失敗理由）を返す（R3R-23）。 */
    @GetMapping("/{id}/reminders")
    public ApiResult<?> reminders(@PathVariable Long id) {
        assertInvoiceVisible(id);
        return ApiResult.success(invoiceService.listReminders(id));
    }

    /** 督促メール送信リクエスト。 */

    @PostMapping("/reminders")
    public ApiResult<?> sendRemindersBulk(@RequestBody BulkReminderRequest request) {
        if (request == null || request.getInvoiceIds() == null || request.getInvoiceIds().isEmpty()) {
            throw com.ses.common.exception.BusinessException.of(400, "error.invoice.reminderNoTarget");
        }
        if (request.getTemplateId() == null) {
            throw com.ses.common.exception.BusinessException.of(400, "error.proposal.templateNotSelected");
        }
        request.getInvoiceIds().forEach(this::assertInvoiceVisible);
        return ApiResult.success(invoiceService.sendReminders(request.getInvoiceIds(), request.getTemplateId(), request.getAsOf()));
    }

    public static class BulkReminderRequest {
        private List<Long> invoiceIds;
        private Long templateId;
        private LocalDate asOf;
        public List<Long> getInvoiceIds() { return invoiceIds; }
        public void setInvoiceIds(List<Long> invoiceIds) { this.invoiceIds = invoiceIds; }
        public Long getTemplateId() { return templateId; }
        public void setTemplateId(Long templateId) { this.templateId = templateId; }
        public LocalDate getAsOf() { return asOf; }
        public void setAsOf(LocalDate asOf) { this.asOf = asOf; }
    }

    public static class ReminderRequest {
        private Long templateId;
        private Long contactId;
        /** 顧客の旧連絡先へ送る明示指定（#1217。未指定は主担当→旧連絡先）。 */
        private Boolean useLegacyRecipient;
        public Long getTemplateId() { return templateId; }
        public void setTemplateId(Long templateId) { this.templateId = templateId; }
        public Long getContactId() { return contactId; }
        public void setContactId(Long contactId) { this.contactId = contactId; }
        public Boolean getUseLegacyRecipient() { return useLegacyRecipient; }
        public void setUseLegacyRecipient(Boolean useLegacyRecipient) { this.useLegacyRecipient = useLegacyRecipient; }
    }


    /**
     * 仕訳リンクを出してよい行だけに印を付ける（#1660）。
     * 会計スイッチOFF・仕訳が無い・閲覧可能な法人の外にある場合は印を付けない
     * （存在自体も漏らさない）。判定に失敗しても一覧自体は止めない。
     */
    private java.util.List<Long> glLinkAllowedEntityIds() {
        if (generalLedgerProperties == null || !generalLedgerProperties.isEnabled()
                || glEntryMapper == null || glScopeService == null) {
            return null;
        }
        try {
            java.util.List<Long> ids = glScopeService.allowedLegalEntityIds();
            return ids == null || ids.isEmpty() ? null : ids;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void markInvoiceGlEntryExists(java.util.List<com.ses.dto.invoice.InvoiceListDto> rows) {
        if (rows == null || rows.isEmpty()) return;
        rows.forEach(r -> r.setGlEntryExists(Boolean.FALSE));
        java.util.List<Long> entityIds = glLinkAllowedEntityIds();
        if (entityIds == null) return;
        try {
            java.util.List<Long> invoiceIds = rows.stream().map(com.ses.dto.invoice.InvoiceListDto::getId)
                    .filter(java.util.Objects::nonNull).toList();
            if (invoiceIds.isEmpty()) return;
            // by-invoice の逆引きと同じ範囲で有無を判定する（返還は RETURN:{元請求書ID}、
            // 入金振替は XFER:{入金ID}:{旧請求書ID} で元請求書を指すため source_id だけでは足りない）。
            java.util.List<String> returnEvents = invoiceIds.stream()
                    .map(id -> "RETURN:" + id).toList();
            var wrapper = new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.ses.entity.gl.GlEntry>()
                    .select(com.ses.entity.gl.GlEntry::getSourceType,
                            com.ses.entity.gl.GlEntry::getSourceId,
                            com.ses.entity.gl.GlEntry::getSourceEvent)
                    .eq(com.ses.entity.gl.GlEntry::getTenantId, glScopeService.requireTenantId())
                    .in(com.ses.entity.gl.GlEntry::getLegalEntityId, entityIds)
                    .and(w -> {
                        w.and(a -> a.in(com.ses.entity.gl.GlEntry::getSourceType,
                                        "INVOICE", "INVOICE_PAYMENT", "INVOICE_RETURN", "INVOICE_PAYMENT_TRANSFER")
                                .in(com.ses.entity.gl.GlEntry::getSourceId, invoiceIds));
                        w.or(b -> b.eq(com.ses.entity.gl.GlEntry::getSourceType, "INVOICE_RETURN")
                                .in(com.ses.entity.gl.GlEntry::getSourceEvent, returnEvents));
                        for (Long invoiceId : invoiceIds) {
                            w.or(c -> c.eq(com.ses.entity.gl.GlEntry::getSourceType,
                                            "INVOICE_PAYMENT_TRANSFER")
                                    .like(com.ses.entity.gl.GlEntry::getSourceEvent, "%:" + invoiceId));
                        }
                    });
            java.util.Set<Long> invoiceIdSet = new java.util.HashSet<>(invoiceIds);
            java.util.Set<Long> found = new java.util.HashSet<>();
            for (com.ses.entity.gl.GlEntry entry : glEntryMapper.selectList(wrapper)) {
                if (invoiceIdSet.contains(entry.getSourceId())) {
                    found.add(entry.getSourceId());
                }
                String event = entry.getSourceEvent();
                if (event != null && event.startsWith("RETURN:")) {
                    parseIdSuffix(event, "RETURN:").ifPresent(found::add);
                } else if (event != null && event.startsWith("XFER:")) {
                    String[] parts = event.split(":");
                    if (parts.length >= 3) parseId(parts[2]).ifPresent(found::add);
                }
            }
            found.retainAll(invoiceIdSet);
            rows.forEach(r -> r.setGlEntryExists(found.contains(r.getId())));
        } catch (RuntimeException e) {
            rows.forEach(r -> r.setGlEntryExists(Boolean.FALSE));
        }
    }

    private void markBpPaymentGlEntryExists(java.util.List<BpPaymentListDto> rows) {
        if (rows == null || rows.isEmpty()) return;
        rows.forEach(r -> r.setGlEntryExists(Boolean.FALSE));
        java.util.List<Long> entityIds = glLinkAllowedEntityIds();
        if (entityIds == null) return;
        try {
            java.util.List<Long> bpIds = rows.stream().map(BpPaymentListDto::getId)
                    .filter(java.util.Objects::nonNull).toList();
            if (bpIds.isEmpty()) return;
            java.util.Set<Long> found = glEntryMapper.selectList(
                            new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.ses.entity.gl.GlEntry>()
                                    .select(com.ses.entity.gl.GlEntry::getSourceId)
                                    .eq(com.ses.entity.gl.GlEntry::getTenantId, glScopeService.requireTenantId())
                                    .in(com.ses.entity.gl.GlEntry::getLegalEntityId, entityIds)
                                    .eq(com.ses.entity.gl.GlEntry::getSourceType,
                                            com.ses.service.gl.GlAutoPostingService.SRC_BP_PAYMENT)
                                    .in(com.ses.entity.gl.GlEntry::getSourceId, bpIds))
                    .stream().map(com.ses.entity.gl.GlEntry::getSourceId)
                    .collect(java.util.stream.Collectors.toSet());
            rows.forEach(r -> r.setGlEntryExists(found.contains(r.getId())));
        } catch (RuntimeException e) {
            rows.forEach(r -> r.setGlEntryExists(Boolean.FALSE));
        }
    }

    private void markPaymentGlEntryExists(java.util.List<com.ses.dto.invoice.InvoicePaymentResponse> rows) {
        if (rows == null || rows.isEmpty()) return;
        rows.forEach(r -> r.setGlEntryExists(Boolean.FALSE));
        java.util.List<Long> entityIds = glLinkAllowedEntityIds();
        if (entityIds == null) return;
        try {
            java.util.List<Long> paymentIds = rows.stream()
                    .map(com.ses.dto.invoice.InvoicePaymentResponse::getId)
                    .filter(java.util.Objects::nonNull).toList();
            if (paymentIds.isEmpty()) return;
            java.util.List<String> paymentEvents = paymentIds.stream()
                    .map(id -> "PAYMENT:" + id).toList();
            var wrapper = new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.ses.entity.gl.GlEntry>()
                    .select(com.ses.entity.gl.GlEntry::getSourceType, com.ses.entity.gl.GlEntry::getSourceEvent)
                    .eq(com.ses.entity.gl.GlEntry::getTenantId, glScopeService.requireTenantId())
                    .in(com.ses.entity.gl.GlEntry::getLegalEntityId, entityIds)
                    .and(w -> {
                        w.and(a -> a.eq(com.ses.entity.gl.GlEntry::getSourceType,
                                        com.ses.service.gl.GlAutoPostingService.SRC_INVOICE_PAYMENT)
                                .in(com.ses.entity.gl.GlEntry::getSourceEvent, paymentEvents));
                        for (Long paymentId : paymentIds) {
                            w.or(b -> b.eq(com.ses.entity.gl.GlEntry::getSourceType,
                                            com.ses.service.gl.GlAutoPostingService.SRC_INVOICE_PAYMENT_TRANSFER)
                                    .likeRight(com.ses.entity.gl.GlEntry::getSourceEvent,
                                            "XFER:" + paymentId + ":"));
                        }
                    });
            java.util.Set<Long> found = new java.util.HashSet<>();
            for (com.ses.entity.gl.GlEntry entry : glEntryMapper.selectList(wrapper)) {
                String event = entry.getSourceEvent();
                if (event == null) continue;
                if (event.startsWith("PAYMENT:")) {
                    parseIdSuffix(event, "PAYMENT:").ifPresent(found::add);
                } else if (event.startsWith("XFER:")) {
                    String[] parts = event.split(":");
                    if (parts.length >= 3) parseId(parts[1]).ifPresent(found::add);
                }
            }
            found.retainAll(new java.util.HashSet<>(paymentIds));
            rows.forEach(r -> r.setGlEntryExists(found.contains(r.getId())));
        } catch (RuntimeException e) {
            rows.forEach(r -> r.setGlEntryExists(Boolean.FALSE));
        }
    }

    /** source_event の末尾IDを安全に読む（壊れた値で一覧全体のリンクを落とさない）。 */
    private static java.util.Optional<Long> parseIdSuffix(String event, String prefix) {
        return parseId(event.substring(prefix.length()));
    }

    private static java.util.Optional<Long> parseId(String value) {
        try {
            return java.util.Optional.of(Long.valueOf(value));
        } catch (NumberFormatException e) {
            return java.util.Optional.empty();
        }
    }

    @GetMapping("/bp-payments")
    public ApiResult<?> bpPaymentsList(@RequestParam(required = false) String month,
                                    @RequestParam(required = false) String status) {
        List<BpPaymentListDto> list;
        boolean organizationScoped = !organizationScopeService.hasFullAccess();
        boolean dataScoped = dataScopeService.isSalesDataScoped();
        LocalDate asOf = asOfForMonth(month);
        if (!organizationScoped && !dataScoped) {
            list = bpPaymentMapper.selectListWithDetails(month, status);
        } else {
            java.util.List<Long> organizationIds = organizationScoped ? new java.util.ArrayList<>(
                    organizationScopeService.allowedOrganizationIds(asOf)) : null;
            java.util.List<Long> directUserIds = organizationScoped ? new java.util.ArrayList<>(
                    organizationScopeService.allowedDirectUserIds(asOf)) : null;
            java.util.List<Long> contractIds = dataScoped
                    ? new java.util.ArrayList<>(dataScopeService.allowedContractIds()) : null;
            if (contractIds != null && contractIds.isEmpty()) {
                return ApiResult.success(List.of());
            }
            if (organizationScoped && organizationIds.isEmpty() && directUserIds.isEmpty()) {
                return ApiResult.success(List.of());
            }
            list = bpPaymentMapper.selectListWithDetailsScoped(month, status, contractIds, organizationIds,
                    directUserIds, asOf);
        }
        markBpPaymentGlEntryExists(list);
        return ApiResult.success(list);
    }

    /**
     * 請求一覧画面からのBP支払ステータス更新。
     * 階層データ自体の編集は BpPaymentApiController の
     * /api/invoices/bp-payments/{id}/layer が担当する。
     */
    @PutMapping("/bp-payments/{id}")
    public ApiResult<?> updateBpPaymentStatus(@PathVariable Long id, @RequestBody InvoiceStatusUpdateRequest request) {
        // BP支払は請求書に紐づかない原価側データのため、請求書スコープ検証(assertInvoiceVisible)は
        // 誤り（BP支払IDを請求書IDとして扱ってしまう）。BP支払はメニュー権限で保護される管理業務であり、
        // データスコープ対象外のため請求書可視性検証は行わない（R3R-35）。
        bpPaymentService.assertAllowed(id);
        java.util.Map<String, Object> command = new java.util.LinkedHashMap<>();
        command.put("status", request.getStatus());
        command.put("paidDate", request.getPaidDate());
        if (request.getBankAccountId() != null) {
            command.put("bankAccountId", request.getBankAccountId());
        }
        if (request.getBankTransferFee() != null) {
            command.put("bankTransferFee", request.getBankTransferFee());
        }
        return ApiResult.success(approvalTargetAdapterRegistry.request("bp_payment.confirm", "BP_PAYMENT", id, command));
    }

    private java.util.Set<Long> effectiveInvoiceIds(String month) {
        return organizationScopeService.hasFullAccess()
                ? null : organizationScopeService.allowedInvoiceIds(asOfForMonth(month));
    }

    private void assertInvoiceVisible(Long id) {
        Invoice invoice = invoiceService.getById(id);
        if (invoice == null) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
        organizationScopeService.assertInvoiceInOrganizationScope(id, invoice.getBillingMonth());
        if (dataScopeService.isSalesDataScoped()) {
            dataScopeService.assertAllowedCustomer(invoice.getCustomerId());
        }
        invoiceService.assertAccessibleLegalEntity(id);
    }

    private LocalDate asOfForMonth(String month) {
        return month == null || month.isBlank()
                ? LocalDate.now()
                : com.ses.common.util.DateUtils.parseYearMonth(month).atDay(1);
    }
}
