package com.ses.service.portal.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.exception.BusinessException;
import com.ses.common.constant.StatusConstants;
import com.ses.common.util.PageUtils;
import com.ses.dto.portal.PortalAcceptanceDto;
import com.ses.dto.portal.PortalContractDto;
import com.ses.dto.portal.PortalInvoiceDto;
import com.ses.dto.portal.PortalInvoiceRegisterRequest;
import com.ses.dto.portal.PortalQuotationDto;
import com.ses.dto.portal.PortalSalesOrderDto;
import com.ses.entity.Acceptance;
import com.ses.entity.Contract;
import com.ses.entity.Invoice;
import com.ses.entity.Quotation;
import com.ses.entity.SalesOrder;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.QuotationMapper;
import com.ses.mapper.SalesOrderMapper;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import com.ses.service.AcceptanceService;
import com.ses.service.DocumentService;
import com.ses.service.InvoiceService;
import com.ses.service.InvoicePdfService;
import com.ses.service.QuotationPdfService;
import com.ses.service.portal.PortalCustomerService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.io.InputStream;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

/**
 * 顧客ポータルサービス実装。全クエリはcustomerId（portal org）をSQL境界に含める（design §6.2）。
 * 検収はAcceptanceService（order specの状態CAS）へ委譲し、portal側で独自状態機械を作らない（design §6.3）。
 */
@Service
@RequiredArgsConstructor
public class PortalCustomerServiceImpl implements PortalCustomerService {

    private static final List<String> VISIBLE_QUOTATION_STATUSES =
            List.of("提出済", "受注", "失注");
    private static final List<String> VISIBLE_INVOICE_STATUSES =
            List.of("送付済", "一部入金", "入金済", "一部返還");
    /** 注文請は「注文請提出」以降のみ公開（下書き・受領確認は社内検討中のため非公開） */
    private static final List<String> VISIBLE_SALES_ORDER_STATUSES =
            List.of("注文請提出", "契約化", "完了");

    private final QuotationMapper quotationMapper;
    private final SalesOrderMapper salesOrderMapper;
    private final ContractMapper contractMapper;
    private final InvoiceMapper invoiceMapper;
    private final DocumentLinkMapper documentLinkMapper;
    private final AcceptanceService acceptanceService;
    private final DocumentService documentService;
    private final QuotationPdfService quotationPdfService;
    private final InvoicePdfService invoicePdfService;
    private final InvoiceService invoiceService;
    private final com.ses.service.cloudsign.CloudSignStatusMapper cloudSignStatusMapper;
    private final Clock clock;
    private final org.springframework.beans.factory.ObjectProvider<NotificationService> notificationServiceProvider;
    private final SysUserMapper sysUserMapper;
    private final com.ses.service.MenuCacheService menuCacheService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<
            com.ses.service.impl.FormIssueHistoryService> formIssueHistoryProvider;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.common.util.PdfFontUtils pdfFontUtils;

    // ===== 見積 =====

    @Override
    public Page<PortalQuotationDto> quotations(long current, long size, Long customerId) {
        if (customerId == null) {
            Page<PortalQuotationDto> empty = PageUtils.safePage(current, size);
            return new Page<>(empty.getCurrent(), empty.getSize(), 0);
        }
        Page<Quotation> page = quotationMapper.selectPage(
                PageUtils.safePage(current, size),
                new LambdaQueryWrapper<Quotation>()
                        .eq(Quotation::getCustomerId, customerId)
                        .in(Quotation::getStatus, VISIBLE_QUOTATION_STATUSES)
                        .orderByDesc(Quotation::getId));
        Page<PortalQuotationDto> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(page.getRecords().stream().map(q -> PortalQuotationDto.builder()
                .id(q.getId())
                .quotationNo(q.getQuotationNo())
                .title(q.getTitle())
                .status(q.getStatus())
                .unitPrice(q.getUnitPrice())
                .settlementHoursMin(q.getSettlementHoursMin())
                .settlementHoursMax(q.getSettlementHoursMax())
                .validUntil(q.getValidUntil())
                .remarks(q.getRemarks())
                .createdAt(q.getCreatedAt())
                .build()).toList());
        return result;
    }

    @Override
    public byte[] quotationPdf(Long quotationId, Long customerId, Locale locale) {
        Quotation quotation = quotationMapper.selectOne(new LambdaQueryWrapper<Quotation>()
                .eq(Quotation::getId, quotationId)
                .eq(Quotation::getCustomerId, customerId));
        if (quotation == null || !VISIBLE_QUOTATION_STATUSES.contains(quotation.getStatus())) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return quotationPdfService.generate(quotation, locale);
    }

    // ===== 注文請 =====

    @Override
    public Page<PortalSalesOrderDto> salesOrders(long current, long size, Long customerId) {
        if (customerId == null) {
            Page<PortalSalesOrderDto> empty = PageUtils.safePage(current, size);
            return new Page<>(empty.getCurrent(), empty.getSize(), 0);
        }
        // field-inventory §3.1: 注文請は「注文請提出済み行」のみ公開（S13-R1-P2-03）
        Page<SalesOrder> page = salesOrderMapper.selectPage(
                PageUtils.safePage(current, size),
                new LambdaQueryWrapper<SalesOrder>()
                        .eq(SalesOrder::getCustomerId, customerId)
                        .in(SalesOrder::getStatus, VISIBLE_SALES_ORDER_STATUSES)
                        .orderByDesc(SalesOrder::getId));
        Page<PortalSalesOrderDto> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(page.getRecords().stream().map(o -> PortalSalesOrderDto.builder()
                .id(o.getId())
                .orderNo(o.getOrderNo())
                .customerPoNo(o.getCustomerPoNo())
                .orderDate(o.getOrderDate())
                .startDate(o.getStartDate())
                .endDate(o.getEndDate())
                .status(o.getStatus())
                .totalAmountSnapshot(o.getTotalAmountSnapshot())
                .paymentTermsSnapshot(o.getPaymentTermsSnapshot())
                .createdAt(o.getCreatedAt())
                .acknowledgementAvailable(o.getAcknowledgementDocumentId() != null)
                .build()).toList());
        return result;
    }

    @Override
    public InputStream acknowledgementPdf(Long orderId, Long customerId) {
        SalesOrder order = salesOrderMapper.selectOne(new LambdaQueryWrapper<SalesOrder>()
                .eq(SalesOrder::getId, orderId)
                .eq(SalesOrder::getCustomerId, customerId));
        if (order == null || order.getAcknowledgementDocumentId() == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // 文書が本当にこの注文へリンクされているか（二重認可。R4.3）
        requireLink(order.getAcknowledgementDocumentId(), "SALES_ORDER", orderId);
        byte[] pdf;
        try (InputStream archived = documentService.download(order.getAcknowledgementDocumentId(), null)) {
            pdf = archived.readAllBytes();
        } catch (java.io.IOException e) {
            throw BusinessException.of(500, "error.order.acknowledgementArchiveFailed");
        }
        // 社内ダウンロードと同じく交付を数え、2回目以降は写しに再発行印を重ねる。
        // 生成では数えない（snapshot固定のみ）ため、ポータルの初回取得が
        // 1回目で印なしになる（PR #961 再review 中2）。
        // snapshotは生成で固定済みのため現在値は渡さない（旧請書で履歴が
        // 無い場合はこの出力が初回記録になる）。
        com.ses.service.impl.FormIssueHistoryService history = formIssueHistoryProvider == null
                ? null : formIssueHistoryProvider.getIfAvailable();
        if (history == null || pdfFontUtils == null) {
            return new java.io.ByteArrayInputStream(pdf);
        }
        com.ses.service.impl.FormIssueHistoryService.IssueState state = history.recordIssue(
                order.getTenantId(), com.ses.service.impl.FormIssueHistoryService.SALES_ORDER,
                orderId, null, null, null);
        if (!state.reissue()) {
            return new java.io.ByteArrayInputStream(pdf);
        }
        try {
            Locale locale = org.springframework.context.i18n.LocaleContextHolder.getLocale();
            Locale targetLocale = locale == null ? Locale.JAPANESE : locale;
            // 印文言の locale とフォントを揃える。zh/ko 文言を既定フォント
            // （ipaexg）で描くと「发」・ハングルが欠字になる（PR #961 再review 低1）。
            return new java.io.ByteArrayInputStream(com.ses.common.form.FormLayout.stampReissue(
                    pdf, state.reissueDate(), targetLocale,
                    pdfFontUtils.resolveCjkFont(targetLocale)));
        } catch (Exception e) {
            history.compensate(order.getTenantId(),
                    com.ses.service.impl.FormIssueHistoryService.SALES_ORDER, orderId);
            throw BusinessException.of(500, "error.order.acknowledgementArchiveFailed");
        }
    }

    // ===== 契約 =====

    @Override
    public Page<PortalContractDto> contracts(long current, long size, Long customerId, String status) {
        if (customerId == null) {
            Page<PortalContractDto> empty = PageUtils.safePage(current, size);
            return new Page<>(empty.getCurrent(), empty.getSize(), 0);
        }
        String tenantId = tenantId();
        Page<PortalContractDto> page = contractMapper.selectPortalPageDto(
                PageUtils.safePage(current, size), customerId, status, tenantId);
        // #1197: 一覧のesignStatusはCloudSignのprovider番号（1/2/3）のまま返っていた。
        // 詳細と同じく業務状態（先方確認中・締結済・取消・却下）へ変換する。
        // 電子署名の記録が無い契約はnullのままにし、画面の「未実施」表示を保つ。
        page.getRecords().forEach(dto -> dto.setEsignStatus(toBusinessEsignStatus(dto.getEsignStatus())));
        return page;
    }

    /** provider番号の文字列を業務状態へ変換する。記録が無ければnull（未実施）。 */
    private String toBusinessEsignStatus(String providerStatus) {
        if (providerStatus == null || providerStatus.isBlank()) {
            return null;
        }
        return cloudSignStatusMapper.businessStatus(parseProviderStatus(providerStatus));
    }

    @Override
    public PortalContractDto contract(Long contractId, Long customerId) {
        String tenantId = tenantId();
        PortalContractDto dto = contractMapper.selectPortalDetailDto(contractId, customerId, tenantId);
        if (dto == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        dto.setEsignStatus(toBusinessEsignStatus(dto.getEsignStatus()));
        return dto;
    }

    @Override
    public InputStream contractDocumentPdf(Long contractId, Long customerId) {
        String tenantId = tenantId();
        PortalContractDto dto = contractMapper.selectPortalDetailDto(contractId, customerId, tenantId);
        if (dto == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // #1207: 契約へリンクされた文書を種別を見ずに返すと、就業条件明示書・
        // 派遣元管理台帳・待遇情報の根拠資料など顧客へ渡してはいけない文書が渡る。
        // 渡してよい種別・状態・相手先だけに絞る専用クエリ（fail-closed）を使う。
        List<Long> documentIds = documentLinkMapper.findPortalCustomerContractDocumentIds(
                tenantId, contractId, customerId);
        if (documentIds.isEmpty()) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        for (Long documentId : documentIds) {
            try {
                return documentService.download(documentId, null);
            } catch (BusinessException e) {
                // scan未完了などで開けない文書は次を試す（最終的に404/403）
            }
        }
        throw BusinessException.of(404, "error.scope.notFound");
    }

    // ===== 作業報告・検収 =====

    @Override
    public Page<PortalAcceptanceDto> acceptances(long current, long size, Long customerId,
                                                 String workMonth, String status) {
        return acceptanceService.portalPage(current, size, customerId, workMonth, status);
    }

    @Override
    public PortalAcceptanceDto acceptance(Long acceptanceId, Long customerId) {
        Acceptance acceptance = acceptanceService.portalGet(acceptanceId, customerId);
        return toDto(acceptance);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Acceptance portalAccept(Long acceptanceId, Long customerContactId, Long customerId) {
        Acceptance acceptance = acceptanceService.portalAccept(acceptanceId, customerContactId, customerId);
        notifyInternalAcceptanceResult(acceptance, true);
        return acceptance;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Acceptance portalReject(Long acceptanceId, String comment, Long customerId) {
        Acceptance acceptance = acceptanceService.portalReject(acceptanceId, comment, customerId);
        notifyInternalAcceptanceResult(acceptance, false);
        return acceptance;
    }

    /**
     * 顧客ポータルでの検収・差戻しを社内へ知らせる（#1196）。
     * 宛先は契約の担当営業と検収を提出した人（提出者列が無い旧データは作成者）。
     * どちらも今は見られない（退職・無効化・別tenant・検収menuなし）場合は
     * 管理者・マネージャーへ倒し、誰にも届かない状態を作らない（#652と同じ考え方）。
     * 差戻し理由の本文は通知へ載せない（webhook等の外部配送へ顧客の文面を出さない。
     * 理由はリンク先の検収画面で見る）。
     * dedupeは検収のversion（差戻し・検収のたびに進む）で切り、再提出後の
     * 再差戻しでも新しい通知が出る。定期の差戻し通知（NotificationGenerateService）も
     * 同じdedupeを使うため二重にはならない。
     */
    private void notifyInternalAcceptanceResult(Acceptance acceptance, boolean accepted) {
        NotificationService notifications = notificationServiceProvider.getIfAvailable();
        if (notifications == null || acceptance == null) {
            return;
        }
        Contract contract = contractMapper.selectByIdForTenant(acceptance.getContractId(), tenantId());
        String contractNo = contract != null && StringUtils.hasText(contract.getContractNo())
                ? contract.getContractNo() : String.valueOf(acceptance.getContractId());
        String type = accepted ? "ACCEPTANCE_ACCEPTED" : "ACCEPTANCE_REJECTED";
        String title = accepted ? "検収完了" : "検収差戻し";
        String messageKey = accepted
                ? "notification.msg.ACCEPTANCE_PORTAL_ACCEPTED"
                : "notification.msg.ACCEPTANCE_PORTAL_REJECTED";
        String message = "[\"" + messageKey + "\", \"" + escapeJson(contractNo)
                + "\", \"" + escapeJson(acceptance.getWorkMonth()) + "\"]";
        String link = com.ses.common.constant.NotificationLinks.acceptance(
                acceptance.getWorkMonth(), acceptance.getId());
        String dedupeKey = type + ":" + acceptance.getId() + ":v" + acceptance.getVersion();

        java.util.LinkedHashSet<Long> recipients = new java.util.LinkedHashSet<>();
        if (contract != null && userCanSee(contract.getSalesUserId(), "acceptance")) {
            recipients.add(contract.getSalesUserId());
        }
        Long submitter = acceptance.getSubmittedBy() != null
                ? acceptance.getSubmittedBy() : acceptance.getCreatedBy();
        if (userCanSee(submitter, "acceptance")) {
            recipients.add(submitter);
        }
        if (recipients.isEmpty()) {
            for (SysUser user : sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                    .in(SysUser::getRole, StatusConstants.ROLE_ADMIN, StatusConstants.ROLE_MANAGER)
                    .eq(SysUser::getTenantId, tenantId())
                    .eq(SysUser::getStatus, 1))) {
                recipients.add(user.getId());
            }
        }
        for (Long userId : recipients) {
            notifications.publishToUser(userId, type, title, message, link, dedupeKey + "#u" + userId);
        }
    }

    /** 通知本文（JSON配列形式）へ埋める値の最小限のescape。 */
    private static String escapeJson(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    @Override
    public InputStream acceptanceDocumentPdf(Long acceptanceId, Long customerId) {
        Acceptance acceptance = acceptanceService.portalGet(acceptanceId, customerId);
        if (acceptance.getDocumentId() == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // 検収書は契約へリンク済み（registerReceived時のtargetType=CONTRACT）。二重認可（R4.3）
        requireLink(acceptance.getDocumentId(), "CONTRACT", acceptance.getContractId());
        return documentService.download(acceptance.getDocumentId(), null);
    }

    // ===== 請求 =====

    @Override
    public Page<PortalInvoiceDto> invoices(long current, long size, Long customerId) {
        if (customerId == null) {
            Page<PortalInvoiceDto> empty = PageUtils.safePage(current, size);
            return new Page<>(empty.getCurrent(), empty.getSize(), 0);
        }
        Page<Invoice> page = invoiceMapper.selectPage(
                PageUtils.safePage(current, size),
                new LambdaQueryWrapper<Invoice>()
                        .eq(Invoice::getCustomerId, customerId)
                        .in(Invoice::getStatus, VISIBLE_INVOICE_STATUSES)
                        .orderByDesc(Invoice::getId));
        Page<PortalInvoiceDto> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(page.getRecords().stream().map(this::toInvoiceDto).toList());
        return result;
    }

    @Override
    public PortalInvoiceDto invoice(Long invoiceId, Long customerId) {
        Invoice invoice = invoiceMapper.selectOne(new LambdaQueryWrapper<Invoice>()
                .eq(Invoice::getId, invoiceId)
                .eq(Invoice::getCustomerId, customerId)
                .in(Invoice::getStatus, VISIBLE_INVOICE_STATUSES));
        if (invoice == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return toInvoiceDto(invoice);
    }

    @Override
    public byte[] invoicePdf(Long invoiceId, Long customerId, Locale locale) {
        Invoice invoice = invoiceMapper.selectOne(new LambdaQueryWrapper<Invoice>()
                .eq(Invoice::getId, invoiceId)
                .eq(Invoice::getCustomerId, customerId)
                .in(Invoice::getStatus, VISIBLE_INVOICE_STATUSES));
        if (invoice == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // 見積と同じく locale を渡す（落とすと zh/ko でも日本語文言＋既定
        // フォントのままになり、locale フォント配線が効かない。低1の横断確認）。
        return invoicePdfService.generate(invoiceService.detail(invoiceId), locale);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PortalInvoiceDto registerInvoice(Long invoiceId, Long customerId, PortalInvoiceRegisterRequest request) {
        Invoice invoice = invoiceMapper.selectOne(new LambdaQueryWrapper<Invoice>()
                .eq(Invoice::getId, invoiceId)
                .eq(Invoice::getCustomerId, customerId)
                .in(Invoice::getStatus, VISIBLE_INVOICE_STATUSES));
        if (invoice == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // 入金済状態は変更できない（R2.3）。portalが変更できるのは登録3項目のみ。
        // 支払予定日に過去日を新規登録させない（#652補足）。保存済みの日付が過ぎた後に
        // 問い合わせだけを送り直す場合（画面が保存値を再送する）は弾かない。
        if (request.getPaymentExpectedDate() != null
                && !request.getPaymentExpectedDate().equals(invoice.getPaymentExpectedDate())
                && request.getPaymentExpectedDate().isBefore(LocalDate.now(clock))) {
            throw BusinessException.of(400, "error.portal.invoice.paymentExpectedDatePast");
        }
        com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Invoice> update =
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Invoice>()
                        .eq("id", invoiceId)
                        .eq("version", invoice.getVersion());
        int columns = 0;
        if (Boolean.TRUE.equals(request.getReceivedConfirmed()) && invoice.getReceivedConfirmedAt() == null) {
            update.set("received_confirmed_at", LocalDateTime.now(clock));
            columns++;
        }
        if (request.getPaymentExpectedDate() != null) {
            update.set("payment_expected_date", request.getPaymentExpectedDate());
            columns++;
        }
        String previousInquiry = invoice.getPortalInquiry();
        String newInquiry = request.getInquiry() == null ? null
                : (StringUtils.hasText(request.getInquiry()) ? request.getInquiry().trim() : null);
        if (request.getInquiry() != null) {
            update.set("portal_inquiry", newInquiry);
            columns++;
        }
        if (columns == 0) {
            // 更新列が無いまま update すると SET 句のない SQL で 500 になる（#656）。
            // 確認済みの請求書へ受領確認だけを再送した場合は現状を返し、何も入力が無ければ入力を求める。
            if (Boolean.TRUE.equals(request.getReceivedConfirmed()) && invoice.getReceivedConfirmedAt() != null) {
                return toInvoiceDto(invoice);
            }
            throw BusinessException.of(400, "error.portal.invoice.nothingToRegister");
        }
        int updated = invoiceMapper.update(null, update);
        if (updated == 0) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        // 問い合わせが新しく入った／変わったときは社内へ通知する（#652。本文は請求書一覧で見る）
        if (StringUtils.hasText(newInquiry) && !newInquiry.equals(previousInquiry)) {
            notifyPortalInquiry(invoice);
        }
        return toInvoiceDto(invoiceMapper.selectById(invoiceId));
    }

    /**
     * 顧客ポータルの問い合わせを社内へ知らせる（#652）。
     * 宛先は支払期限超過通知と同じ請求明細の組織、無ければ請求書の作成者、
     * それも無ければ管理者・マネージャー（誰にも届かない状態を作らない）。
     * 作成者は今も同じtenantの有効な利用者で、請求書画面を見られる場合だけ宛先にする
     * （退職・無効化・権限変更・別tenantの行へ送ると、誰も見ないまま通知済みになる）。
     * 問い合わせ本文は通知へ載せない（webhook等の外部配送へ顧客の文面を出さない）。
     */
    private void notifyPortalInquiry(Invoice invoice) {
        NotificationService notifications = notificationServiceProvider.getIfAvailable();
        if (notifications == null) {
            return;
        }
        String label = StringUtils.hasText(invoice.getInvoiceNo())
                ? invoice.getInvoiceNo() : String.valueOf(invoice.getId());
        // #1230: 題名・本文ともkey形式で保存する（問い合わせ本文自体は従来どおり載せない）。
        String message = com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.PORTAL_INVOICE_INQUIRY", label);
        String dedupeKey = "PORTAL_INVOICE_INQUIRY:" + invoice.getId() + ":" + clock.millis();
        String link = com.ses.common.constant.NotificationLinks.invoiceMonth(invoice.getBillingMonth());
        List<Long> organizationIds = invoiceMapper.selectOrganizationIdsByInvoiceId(
                invoice.getId(), LocalDate.now(clock));
        if (organizationIds != null && !organizationIds.isEmpty()) {
            for (Long organizationId : organizationIds) {
                notifications.publishToOrganization(organizationId, "PORTAL_INVOICE_INQUIRY",
                        com.ses.service.notification.NotificationMessageText.keyForm("notification.title.PORTAL_INVOICE_INQUIRY"), message,
                        link, dedupeKey + "#o" + organizationId);
            }
            return;
        }
        if (userCanSee(invoice.getCreatedBy(), "invoice")) {
            notifications.publishToUser(invoice.getCreatedBy(), "PORTAL_INVOICE_INQUIRY",
                    com.ses.service.notification.NotificationMessageText.keyForm("notification.title.PORTAL_INVOICE_INQUIRY"), message,
                    link, dedupeKey);
            return;
        }
        for (SysUser user : sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .in(SysUser::getRole, StatusConstants.ROLE_ADMIN, StatusConstants.ROLE_MANAGER)
                .eq(SysUser::getTenantId, tenantId())
                .eq(SysUser::getStatus, 1))) {
            notifications.publishToUser(user.getId(), "PORTAL_INVOICE_INQUIRY",
                    com.ses.service.notification.NotificationMessageText.keyForm("notification.title.PORTAL_INVOICE_INQUIRY"), message,
                    link, dedupeKey);
        }
    }

    /**
     * その利用者が今も対象画面を見られるか（#652・#1196）。同じtenant・有効（status=1）で、
     * 管理者（menu設定によらず遮断されない。MenuPermissionFilterと同じ）か、
     * 役割に対象menuがある場合だけtrue。行が無い・判定できない場合はfalseで、
     * 管理者・マネージャーへのfallbackに倒す。
     */
    private boolean userCanSee(Long userId, String menuKey) {
        if (userId == null) {
            return false;
        }
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null || !tenantId().equals(user.getTenantId())
                || !Integer.valueOf(1).equals(user.getStatus())) {
            return false;
        }
        if (StatusConstants.ROLE_ADMIN.equals(user.getRole())) {
            return true;
        }
        List<String> menus = menuCacheService == null ? null : menuCacheService.getMenuKeysByRole(user.getRole());
        return menus != null && menus.contains(menuKey);
    }

    // ===== ヘルパー =====

    private PortalAcceptanceDto toDto(Acceptance a) {
        return PortalAcceptanceDto.builder()
                .id(a.getId())
                .workMonth(a.getWorkMonth())
                .status(a.getStatus())
                .submittedAt(a.getSubmittedAt())
                .acceptedAt(a.getAcceptedAt())
                // 差戻し理由は差戻し状態でのみ表示する（#847。旧データの残留値も出さない）
                .rejectComment(StatusConstants.ACCEPTANCE_REJECTED.equals(a.getStatus())
                        ? a.getRejectComment() : null)
                .hoursSnapshot(a.getHoursSnapshot())
                .amountSnapshot(a.getAmountSnapshot())
                .customerContactNameSnapshot(a.getCustomerContactNameSnapshot())
                .documentAvailable(a.getDocumentId() != null)
                .build();
    }

    private PortalInvoiceDto toInvoiceDto(Invoice i) {
        return PortalInvoiceDto.builder()
                .id(i.getId())
                .invoiceNo(i.getInvoiceNo())
                .billingMonth(i.getBillingMonth())
                .subtotal(i.getSubtotal())
                .tax(i.getTax())
                .total(i.getTotal())
                .taxRate(i.getTaxRate())
                .status(i.getStatus())
                .issuedDate(i.getIssuedDate())
                .dueDate(i.getDueDate())
                .receivedConfirmedAt(i.getReceivedConfirmedAt())
                .paymentExpectedDate(i.getPaymentExpectedDate())
                .portalInquiry(i.getPortalInquiry())
                .build();
    }

    private void requireLink(Long documentId, String targetType, Long targetId) {
        boolean linked = documentLinkMapper.findDocumentIdsByTargetForTenant(
                tenantId(), targetType, targetId).contains(documentId);
        if (!linked) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
    }

    private String tenantId() {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.getExplicitTenantId();
        if (tenantId == null || tenantId.isBlank()) {
            throw BusinessException.of(403, "error.tenant.contextRequired");
        }
        return tenantId;
    }

    private Integer parseProviderStatus(String value) {
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
