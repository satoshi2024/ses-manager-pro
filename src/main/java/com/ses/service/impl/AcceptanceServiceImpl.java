package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.dto.acceptance.AcceptanceGridDto;
import com.ses.entity.Acceptance;
import com.ses.entity.Contract;
import com.ses.entity.WorkRecord;
import com.ses.mapper.AcceptanceMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.AcceptanceService;
import com.ses.service.security.DataScopeService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 月次検収サービス実装（order-acceptance-workflow / B1）。
 * 状態機械はdesign §5.3: 未提出→提出済→検収済/差戻し、差戻し→再提出、検収済→取消（承認必須）。
 * 提出時点のwork record工数・金額・更新日時をsnapshotし、以後の工数変更で検収額を変えない。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AcceptanceServiceImpl extends ServiceImpl<AcceptanceMapper, Acceptance>
        implements AcceptanceService {

    private final ContractMapper contractMapper;
    private final WorkRecordMapper workRecordMapper;
    private final CustomerContactMapper customerContactMapper;
    private final DataScopeService dataScopeService;
    private final com.ses.service.DocumentService documentService;
    /** portal通知（R4.1）。portal未導入環境ではnull（Optional dependency） */
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.portal.PortalNotificationService>
            portalNotificationServiceProvider;

    /** 共通Clock Bean（Asia/Tokyo）。未来月判定用（#621）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private java.time.Clock clock;

    private void assertMonthNotFuture(String workMonth) {
        com.ses.common.util.DateUtils.assertMonthNotFuture(workMonth,
                com.ses.common.util.DateUtils.currentDate(clock), "error.acceptance.futureMonth");
    }

    /** 日次行の未来日判定用（#887）。未配線の単体テストでは判定を省く（本番では配線される）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.WorkRecordDailyMapper workRecordDailyMapper;

    /** 月次締めガード（#1144）。未配線の単体テストでは判定を省く（本番では配線される）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.MonthlyClosingService monthlyClosingService;

    /**
     * 確定済みでも今日より後の日の行を含む実績は検収へ進めない（#887）。
     * 入力・提出・確定のガード導入前に確定した既存データへの縦深防御（未来月の #621 と同じ考え方）。
     */
    private void assertNoFutureDaily(Long workRecordId) {
        if (workRecordDailyMapper == null || workRecordId == null) {
            return;
        }
        long futureCount = workRecordDailyMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<com.ses.entity.WorkRecordDaily>()
                        .eq("work_record_id", workRecordId)
                        .gt("work_date", com.ses.common.util.DateUtils.currentDate(clock)));
        if (futureCount > 0) {
            throw BusinessException.of(400, "error.acceptance.futureDate");
        }
    }

    @Override
    public Page<AcceptanceGridDto> pageGrid(long current, long size, String workMonth,
                                            String status, Long customerId, Long engineerId, Long acceptanceId) {
        if (workMonth == null || workMonth.isBlank()) {
            throw BusinessException.of(400, "error.acceptance.workMonthRequired");
        }
        // 検収一覧は対象月時点の契約母集団で評価する（異動前後の過去月でも集合を一致。R09-P1-04）
        List<Long> contractIds = scopedContractIds(monthEnd(workMonth));
        return baseMapper.selectGridPage(PageUtils.safePage(current, size),
                workMonth, status, customerId, engineerId, acceptanceId, contractIds);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Acceptance submit(Long contractId, String workMonth) {
        // 未来月の実績は検収へ進めない（確定側のガードをすり抜けた既存データへの縦深防御。#621）。
        assertMonthNotFuture(workMonth);
        // ロック順: Contract -> WorkRecord -> Acceptance （reopenMonthと完全同一順序でデッドロックとTOCTOUを防ぐ）
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Contract contract = contractId == null ? null : contractMapper.selectByIdForUpdateForTenant(contractId, tenantId);
        if (contract == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // 検収操作の母集団はlist/detail/countと同一の対象月(asOf)時点で評価する（R09-P1-04）。
        // 異動前後の過去月でも旧組織マネージャーは提出でき、新組織マネージャーは対象月に
        // 権限のないsubmitをAPIで実行できない。
        dataScopeService.assertAllowedContractAsOf(contractId, monthEnd(workMonth));
        if (Boolean.FALSE.equals(contract.getAcceptanceRequired())) {
            throw BusinessException.of(400, "error.acceptance.notRequired");
        }
        WorkRecord workRecord = workRecordMapper.selectByContractIdAndMonthForUpdateForTenant(
                contractId, workMonth, tenantId);
        if (workRecord == null || !StatusConstants.WORK_RECORD_CONFIRMED.equals(workRecord.getStatus())) {
            throw BusinessException.of(409, "error.acceptance.workRecordNotConfirmed");
        }
        // 今日より後の日の行を含む確定実績は検収へ提出できない（#887）。
        assertNoFutureDaily(workRecord.getId());

        // 契約×月はUNIQUEで1件。行ロック＋状態CASで二重提出を防ぐ。
        Acceptance acceptance = baseMapper.selectByContractAndMonthForUpdate(contractId, workMonth);
        if (acceptance == null) {
            acceptance = new Acceptance();
            acceptance.setContractId(contractId);
            acceptance.setWorkMonth(workMonth);
            acceptance.setStatus(StatusConstants.ACCEPTANCE_UNSUBMITTED);
            acceptance.setWorkRecordId(workRecord.getId());
            baseMapper.insert(acceptance);
        }
        if (!Set.of(StatusConstants.ACCEPTANCE_UNSUBMITTED, StatusConstants.ACCEPTANCE_REJECTED)
                .contains(acceptance.getStatus())) {
            throw BusinessException.of(409, "error.acceptance.statusTransitionInvalid",
                    acceptance.getStatus(), StatusConstants.ACCEPTANCE_SUBMITTED);
        }
        applySnapshot(acceptance, workRecord);
        acceptance.setStatus(StatusConstants.ACCEPTANCE_SUBMITTED);
        acceptance.setSubmittedAt(LocalDateTime.now());
        // #1196: 顧客ポータルで検収・差戻しされた時に提出者へ知らせるため記録する。
        acceptance.setSubmittedBy(com.ses.common.util.SecurityUtils.currentUserId());
        acceptance.setRejectComment(null);
        updateAcceptance(acceptance, true, false);
        notifyCustomerSubmitted(contract.getCustomerId(), workMonth);
        return acceptance;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Acceptance accept(Long acceptanceId, Long customerContactId) {
        Acceptance acceptance = requireForUpdate(acceptanceId);
        assertAllowedAcceptance(acceptanceId);
        assertMonthNotFuture(acceptance.getWorkMonth());
        // 今日より後の日の行を含む実績は検収できない（#887。ポータル検収も同じ）。
        assertNoFutureDaily(acceptance.getWorkRecordId());
        if (!StatusConstants.ACCEPTANCE_SUBMITTED.equals(acceptance.getStatus())) {
            throw BusinessException.of(409, "error.acceptance.statusTransitionInvalid",
                    acceptance.getStatus(), StatusConstants.ACCEPTANCE_ACCEPTED);
        }
        Contract contract = contractMapper.selectByIdForTenant(acceptance.getContractId(),
                AccountingTenantContextHolder.requireTenantContext());
        com.ses.entity.CustomerContact contact = null;
        if (customerContactId != null) {
            contact = resolveEffectiveContact(customerContactId, contract == null ? null : contract.getCustomerId());
        }
        acceptance.setStatus(StatusConstants.ACCEPTANCE_ACCEPTED);
        acceptance.setCustomerContactId(customerContactId);
        // 顧客確認者名を検収実行時点でsnapshot（改名後も過去の検収証跡は不変。R09-P1-04）
        acceptance.setCustomerContactNameSnapshot(contact == null ? null : contact.getName());
        acceptance.setAcceptedAt(LocalDateTime.now());
        acceptance.setRejectComment(null);
        updateAcceptance(acceptance, true, false);
        return acceptance;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Acceptance reject(Long acceptanceId, String comment) {
        Acceptance acceptance = requireForUpdate(acceptanceId);
        assertAllowedAcceptance(acceptanceId);
        if (!StatusConstants.ACCEPTANCE_SUBMITTED.equals(acceptance.getStatus())) {
            throw BusinessException.of(409, "error.acceptance.statusTransitionInvalid",
                    acceptance.getStatus(), StatusConstants.ACCEPTANCE_REJECTED);
        }
        acceptance.setStatus(StatusConstants.ACCEPTANCE_REJECTED);
        acceptance.setRejectComment(validateRejectComment(comment));
        acceptance.setAcceptedAt(null);
        updateAcceptance(acceptance, false, true);
        notifyCustomerRejected(acceptance.getContractId(), workMonth(acceptance));
        return acceptance;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Acceptance resubmit(Long acceptanceId) {
        Acceptance acceptance = requireForUpdate(acceptanceId);
        assertAllowedAcceptance(acceptanceId);
        assertMonthNotFuture(acceptance.getWorkMonth());
        if (!StatusConstants.ACCEPTANCE_REJECTED.equals(acceptance.getStatus())) {
            throw BusinessException.of(409, "error.acceptance.statusTransitionInvalid",
                    acceptance.getStatus(), StatusConstants.ACCEPTANCE_SUBMITTED);
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        WorkRecord workRecord = workRecordMapper.selectByIdForTenant(acceptance.getWorkRecordId(), tenantId);
        if (workRecord == null || !StatusConstants.WORK_RECORD_CONFIRMED.equals(workRecord.getStatus())) {
            throw BusinessException.of(409, "error.acceptance.workRecordNotConfirmed");
        }
        // 今日より後の日の行を含む実績は検収へ再提出できない（#887）。
        assertNoFutureDaily(workRecord.getId());
        // 再提出時点のsnapshotを取り直す（差戻し→再提出で最新値を反映）
        applySnapshot(acceptance, workRecord);
        acceptance.setStatus(StatusConstants.ACCEPTANCE_SUBMITTED);
        acceptance.setSubmittedAt(LocalDateTime.now());
        // #1196: 顧客ポータルで検収・差戻しされた時に提出者へ知らせるため記録する。
        acceptance.setSubmittedBy(com.ses.common.util.SecurityUtils.currentUserId());
        acceptance.setRejectComment(null);
        updateAcceptance(acceptance, true, false);
        Contract contract = contractMapper.selectByIdForTenant(acceptance.getContractId(),
                AccountingTenantContextHolder.requireTenantContext());
        notifyCustomerSubmitted(contract == null ? null : contract.getCustomerId(), acceptance.getWorkMonth());
        return acceptance;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void applyCancellation(Long acceptanceId) {
        // 検収取消の承認適用（R3.4）。検収済→差戻しで再提出可能にする。
        Acceptance acceptance = requireForUpdate(acceptanceId);
        if (!StatusConstants.ACCEPTANCE_ACCEPTED.equals(acceptance.getStatus())) {
            throw BusinessException.of(409, "error.acceptance.statusTransitionInvalid",
                    acceptance.getStatus(), StatusConstants.ACCEPTANCE_REJECTED);
        }
        // 有効な請求書の根拠となっている検収は取消不可（R09-P1-03）。請求生成側のロックに加えて
        // 取消側でもinvoice使用済みを拒否し、「有効請求×取消済検収」の併存を防ぐ。
        if (acceptance.getWorkRecordId() != null
                && baseMapper.countActiveInvoiceItemsByWorkRecordId(acceptance.getWorkRecordId()) > 0) {
            throw BusinessException.of(409, "error.acceptance.cancelBlockedByInvoice");
        }
        // 締め済み月の検収取消は承認適用でも止める（申請時点の事前検査と同理由 #1144）。
        if (monthlyClosingService != null && acceptance.getWorkMonth() != null) {
            monthlyClosingService.assertOpenForUpdate(acceptance.getWorkMonth());
        }
        acceptance.setStatus(StatusConstants.ACCEPTANCE_REJECTED);
        acceptance.setRejectComment("検収取消（承認適用）");
        acceptance.setAcceptedAt(null);
        updateAcceptance(acceptance, false, true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.ses.entity.Acceptance uploadDocument(Long acceptanceId, org.springframework.web.multipart.MultipartFile file) {
        // 行ロック + document_id IS NULL の条件更新で二重アップロードを防ぐ（S09-P2-01）。
        Acceptance acceptance = requireForUpdate(acceptanceId);
        assertAllowedAcceptance(acceptanceId);
        // 検収書原本は検収済レコードに対してのみ登録可能（R09 NOTE対応。UIは検収済行のみにボタン表示）
        if (!StatusConstants.ACCEPTANCE_ACCEPTED.equals(acceptance.getStatus())) {
            throw BusinessException.of(409, "error.acceptance.statusTransitionInvalid",
                    acceptance.getStatus(), StatusConstants.ACCEPTANCE_ACCEPTED);
        }
        if (acceptance.getDocumentId() != null) {
            throw BusinessException.of(409, "error.acceptance.documentAlreadyRegistered");
        }
        if (file == null || file.isEmpty()) {
            throw BusinessException.of(400, "error.acceptance.documentRequired");
        }
        if (file.getSize() > 10L * 1024 * 1024) {
            throw BusinessException.of(400, "error.acceptance.documentTooLarge");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (java.io.IOException e) {
            throw BusinessException.of(400, "error.acceptance.documentReadFailed");
        }
        validateDocumentFileType(file.getOriginalFilename(), file.getContentType(), bytes);
        Contract contract = contractMapper.selectByIdForTenant(acceptance.getContractId(),
                AccountingTenantContextHolder.requireTenantContext());
        com.ses.dto.document.DocumentRegisterRequest req =
                com.ses.dto.document.DocumentRegisterRequest.builder()
                        .documentType("ACCEPTANCE")
                        .title("検収書: " + (contract == null ? "" : contract.getContractNo())
                                + " / " + acceptance.getWorkMonth())
                        .documentNo(contract == null ? null : contract.getContractNo())
                        .counterpartyType("CUSTOMER")
                        .counterpartyId(contract == null ? null : contract.getCustomerId())
                        .counterpartyNameSnapshot(null)
                        .transactionDate(acceptance.getAcceptedAt() == null ? java.time.LocalDate.now()
                                : acceptance.getAcceptedAt().toLocalDate())
                        .amount(acceptance.getAmountSnapshot())
                        .direction("OUTGOING")
                        .originalName(file.getOriginalFilename())
                        .contentType(file.getContentType())
                        .sourceType("RECEIVED")
                        .businessKey("ACCEPTANCE:" + acceptance.getId())
                        // 内容hashを識別子に含める: 失敗した前回ファイルの孤児文書が
                        // 別ファイルの再送で誤って紐付くのを防ぎ、同一ファイル再送は冪等に収束する（#411）
                        .versionDiscriminator("1:" + com.ses.service.impl.DocumentServiceImpl.computeSha256(bytes))
                        // 検収書は契約のscope（DataScope）で見せるためCONTRACTへリンクする
                        .targetType("CONTRACT")
                        .targetId(acceptance.getContractId())
                        .build();
        com.ses.entity.Document doc;
        try (java.io.InputStream is = new java.io.ByteArrayInputStream(bytes)) {
            doc = documentService.registerReceived(req, is);
        } catch (java.io.IOException e) {
            throw BusinessException.of(500, "error.acceptance.documentSaveFailed");
        }
        if ("DRAFT".equals(doc.getStatus())) {
            documentService.confirm(doc.getId());
        }
        int updated = this.baseMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Acceptance>()
                        .eq("id", acceptanceId)
                        .isNull("document_id")
                        .set("document_id", doc.getId()));
        if (updated != 1) {
            throw BusinessException.of(409, "error.acceptance.documentAlreadyRegistered");
        }
        return require(acceptanceId);
    }

    /**
     * 検収書の形式をサーバ側で検証する（#595）。画面のacceptだけに頼らず、
     * 拡張子・Content-Type・実体の組が pdf/png/jpg/jpeg のいずれかと一致するものだけを通す。
     * 一度登録すると差し替えできないため、非対応形式を登録確定させないことが重要である。
     * 実体は領収書（#474）・資格証憑（#586）と同じ証憑専用の {@code FileKind.isEvidenceContentAllowed}
     * （先頭シグネチャ＋PDFの%%EOF有無＋画像headerの寸法）で見る。PHOTO等の完全デコード＋末尾一致は、
     * 末尾に付加データを持つスマホ撮影や末尾に余分なバイトがあるPDFまで拒否するため借りない。
     */
    private void validateDocumentFileType(String originalName, String contentType, byte[] bytes) {
        String name = originalName == null ? "" : originalName.trim();
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
        if (!java.util.Set.of("pdf", "png", "jpg", "jpeg").contains(extension)) {
            throw BusinessException.of(400, "error.file.extensionInvalid",
                    com.ses.common.exception.SafeErrorPolicy.RECEIPT_EXTENSIONS_LABEL);
        }
        // Content-Typeの組はFileKindの拡張子ごとの規則で見る（pdfはCONTRACT_PDF、画像はPHOTO。
        // 汎用upload経路を広げないため新しいFileKindは増やさない）。実体だけ証憑専用の検証を使う。
        com.ses.common.enums.FileKind kind = "pdf".equals(extension)
                ? com.ses.common.enums.FileKind.CONTRACT_PDF
                : com.ses.common.enums.FileKind.PHOTO;
        if (!kind.isContentTypeAllowed(extension, contentType)
                || !com.ses.common.enums.FileKind.isEvidenceContentAllowed(extension, bytes)) {
            throw BusinessException.of(400, "error.file.extensionInvalid",
                    com.ses.common.exception.SafeErrorPolicy.RECEIPT_EXTENSIONS_LABEL);
        }
    }

    @Override
    public java.io.InputStream downloadDocument(Long acceptanceId) {
        Acceptance acceptance = require(acceptanceId);
        assertAllowedAcceptance(acceptanceId);
        if (acceptance.getDocumentId() == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return documentService.download(acceptance.getDocumentId(), null);
    }

    @Override
    public String downloadDocumentFileName(Long acceptanceId) {
        Acceptance acceptance = require(acceptanceId);
        assertAllowedAcceptance(acceptanceId);
        String base = "acceptance_" + acceptanceId;
        if (acceptance.getDocumentId() == null) {
            return base;
        }
        String original = documentService.getLatestOriginalName(acceptance.getDocumentId());
        if (original != null) {
            int dot = original.lastIndexOf('.');
            if (dot >= 0 && dot < original.length() - 1) {
                String ext = original.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
                if (ext.matches("[a-z0-9]{1,10}")) {
                    return base + "." + ext;
                }
            }
        }
        return base;
    }

    @Override
    public void assertAllowedAcceptance(Long acceptanceId) {
        if (com.ses.common.util.SecurityUtils.isHrRole()) {
            throw BusinessException.of(403, "error.forbidden");
        }
        Acceptance acceptance = require(acceptanceId);
        if (dataScopeService.isScoped()
                && !dataScopeService.allowedContractIdsAsOf(monthEnd(acceptance.getWorkMonth()))
                        .contains(acceptance.getContractId())) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
    }

    @Override
    public Page<com.ses.dto.portal.PortalAcceptanceDto> portalPage(long current, long size, Long customerId,
                                                                   String workMonth, String status) {
        if (customerId == null) {
            Page<com.ses.dto.portal.PortalAcceptanceDto> empty = PageUtils.safePage(current, size);
            return new Page<>(empty.getCurrent(), empty.getSize(), 0);
        }
        return baseMapper.selectPortalPageDto(PageUtils.safePage(current, size),
                customerId, workMonth, status);
    }

    @Override
    public Acceptance portalGet(Long acceptanceId, Long expectedCustomerId) {
        Acceptance acceptance = baseMapper.selectPortalByIdForUpdate(acceptanceId, expectedCustomerId);
        if (acceptance == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return acceptance;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Acceptance portalAccept(Long acceptanceId, Long customerContactId, Long expectedCustomerId) {
        // SQL境界（t_acceptance × t_contract.customer_id）でロック取得。不一致は0件→404秘匿（R4.3）
        Acceptance acceptance = baseMapper.selectPortalByIdForUpdate(acceptanceId, expectedCustomerId);
        if (acceptance == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        assertMonthNotFuture(acceptance.getWorkMonth());
        // 今日より後の日の行を含む実績は検収できない（#887。ポータル検収も同じ）。
        assertNoFutureDaily(acceptance.getWorkRecordId());
        if (!StatusConstants.ACCEPTANCE_SUBMITTED.equals(acceptance.getStatus())) {
            throw BusinessException.of(409, "error.acceptance.statusTransitionInvalid",
                    acceptance.getStatus(), StatusConstants.ACCEPTANCE_ACCEPTED);
        }
        Contract contract = contractMapper.selectByIdForTenant(acceptance.getContractId(),
                AccountingTenantContextHolder.requireTenantContext());
        com.ses.entity.CustomerContact contact = null;
        if (customerContactId != null) {
            contact = resolveEffectiveContact(customerContactId, contract == null ? null : contract.getCustomerId());
        }
        acceptance.setStatus(StatusConstants.ACCEPTANCE_ACCEPTED);
        acceptance.setCustomerContactId(customerContactId);
        acceptance.setCustomerContactNameSnapshot(contact == null ? null : contact.getName());
        acceptance.setAcceptedAt(LocalDateTime.now());
        acceptance.setRejectComment(null);
        updateAcceptance(acceptance, true, false);
        return acceptance;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Acceptance portalReject(Long acceptanceId, String comment, Long expectedCustomerId) {
        Acceptance acceptance = baseMapper.selectPortalByIdForUpdate(acceptanceId, expectedCustomerId);
        if (acceptance == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (!StatusConstants.ACCEPTANCE_SUBMITTED.equals(acceptance.getStatus())) {
            throw BusinessException.of(409, "error.acceptance.statusTransitionInvalid",
                    acceptance.getStatus(), StatusConstants.ACCEPTANCE_REJECTED);
        }
        acceptance.setStatus(StatusConstants.ACCEPTANCE_REJECTED);
        acceptance.setRejectComment(validateRejectComment(comment));
        acceptance.setAcceptedAt(null);
        updateAcceptance(acceptance, false, true);
        return acceptance;
    }

    // ===== 内部ヘルパー =====

    /**
     * 状態遷移の永続化（#847）。MyBatis-Plus の updateById は null フィールドを更新しないため、
     * setRejectComment(null) / setAcceptedAt(null) だけでは DB の旧値が残る。
     * クリア対象列は UpdateWrapper で明示的に NULL へ更新する（行ロック取得済み・同一トランザクション内）。
     */
    private void updateAcceptance(Acceptance acceptance, boolean clearRejectComment, boolean clearAcceptedAt) {
        // @Version の CAS が0件なら同時更新で負けている。戻り値を見ずに
        // id だけの条件で列クリアまで進むと、他者の更新を上書きし得る（#847）。
        // 新規insert直後は entity の version が null（DB既定0）のため正規化する。
        int preVersion = acceptance.getVersion() == null ? 0 : acceptance.getVersion();
        acceptance.setVersion(preVersion);
        if (baseMapper.updateById(acceptance) == 0) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        acceptance.setVersion(preVersion + 1);
        if (!clearRejectComment && !clearAcceptedAt) {
            return;
        }
        // クリアも更新後の version を条件にし、間に他更新が入れば409で止める。
        com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Acceptance> wrapper =
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Acceptance>()
                        .eq("id", acceptance.getId())
                        .eq("version", preVersion + 1);
        if (clearRejectComment) {
            wrapper.set("reject_comment", null);
        }
        if (clearAcceptedAt) {
            wrapper.set("accepted_at", null);
        }
        if (baseMapper.update(null, wrapper) == 0) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }


    /** R4.1: 検収提出を顧客portal組織へ通知（送信失敗は業務を妨げない）。 */
    private void notifyCustomerSubmitted(Long customerId, String workMonth) {
        com.ses.service.portal.PortalNotificationService notification =
                portalNotificationServiceProvider != null ? portalNotificationServiceProvider.getIfAvailable() : null;
        if (notification == null || customerId == null) {
            return;
        }
        try {
            notification.notifyCustomerOrganization(customerId, "ACCEPTANCE_SUBMITTED",
                    "portal.notification.acceptanceSubmitted.subject",
                    "portal.notification.acceptanceSubmitted.body",
                    new Object[]{workMonth}, "/portal/customer");
        } catch (RuntimeException e) {
            log.warn("portal通知失敗: type=ACCEPTANCE_SUBMITTED customerId={} error={}", customerId, e.getMessage());
        }
    }

    /** R4.1: 差戻しを顧客portal組織へ通知。 */
    private void notifyCustomerRejected(Long contractId, String workMonth) {
        com.ses.service.portal.PortalNotificationService notification =
                portalNotificationServiceProvider != null ? portalNotificationServiceProvider.getIfAvailable() : null;
        if (notification == null || contractId == null) {
            return;
        }
        try {
            Contract contract = contractMapper.selectByIdForTenant(contractId,
                    AccountingTenantContextHolder.requireTenantContext());
            if (contract == null || contract.getCustomerId() == null) {
                return;
            }
            notification.notifyCustomerOrganization(contract.getCustomerId(), "ACCEPTANCE_REJECTED",
                    "portal.notification.acceptanceRejected.subject",
                    "portal.notification.acceptanceRejected.body",
                    new Object[]{workMonth}, "/portal/customer");
        } catch (RuntimeException e) {
            log.warn("portal通知失敗: type=ACCEPTANCE_REJECTED contractId={} error={}", contractId, e.getMessage());
        }
    }

    private static String workMonth(Acceptance acceptance) {
        return acceptance == null ? null : acceptance.getWorkMonth();
    }

    /** 差戻し理由は t_acceptance.reject_comment VARCHAR(500) に合わせ、超過は500でなく400（#413）。 */
    private static String validateRejectComment(String comment) {
        if (!StringUtils.hasText(comment)) {
            throw BusinessException.of(400, "error.acceptance.rejectCommentRequired");
        }
        String trimmed = comment.trim();
        if (trimmed.length() > 500) {
            throw BusinessException.of(400, "error.acceptance.rejectCommentTooLong");
        }
        return trimmed;
    }

    private void applySnapshot(Acceptance acceptance, WorkRecord workRecord) {
        acceptance.setWorkRecordId(workRecord.getId());
        acceptance.setHoursSnapshot(workRecord.getActualHours());
        acceptance.setAmountSnapshot(workRecord.getBillingAmount());
        acceptance.setWorkRecordUpdatedAt(workRecord.getUpdatedAt());
    }

    /**
     * 顧客確認者を検証して返す（R09-P1-04）。
     * - 同じ顧客に属すること
     * - 検収実行時点で有効期間（valid_from/to）内であること
     */
    private com.ses.entity.CustomerContact resolveEffectiveContact(Long contactId, Long customerId) {
        com.ses.entity.CustomerContact contact = contactId == null ? null : customerContactMapper.selectById(contactId);
        if (contact == null || !Objects.equals(contact.getCustomerId(), customerId)) {
            throw BusinessException.of(400, "error.acceptance.contactInvalid");
        }
        java.time.LocalDate today = java.time.LocalDate.now();
        if ((contact.getValidFrom() != null && today.isBefore(contact.getValidFrom()))
                || (contact.getValidTo() != null && today.isAfter(contact.getValidTo()))) {
            throw BusinessException.of(400, "error.acceptance.contactNotEffective");
        }
        return contact;
    }

    /** 対象月(asOf)時点の許可契約ID集合。 */
    private List<Long> scopedContractIds(java.time.LocalDate asOf) {
        if (com.ses.common.util.SecurityUtils.isHrRole()) {
            return List.of();
        }
        if (!dataScopeService.isScoped()) {
            return null; // 全件
        }
        Set<Long> ids = dataScopeService.allowedContractIdsAsOf(asOf);
        return ids == null ? List.of() : new ArrayList<>(ids);
    }

    private static java.time.LocalDate monthEnd(String workMonth) {
        if (workMonth == null || workMonth.isBlank()) {
            return java.time.LocalDate.now();
        }
        try {
            return java.time.YearMonth.parse(workMonth).atEndOfMonth();
        } catch (java.time.format.DateTimeParseException e) {
            throw BusinessException.of(400, "error.acceptance.invalidWorkMonth");
        }
    }

    private Acceptance require(Long id) {
        Acceptance acceptance = id == null ? null : baseMapper.selectById(id);
        if (acceptance == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return acceptance;
    }

    private Acceptance requireForUpdate(Long id) {
            Acceptance acceptance = id == null ? null : baseMapper.selectByIdForUpdate(id);
        if (acceptance == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return acceptance;
    }
}
