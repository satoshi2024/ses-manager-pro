package com.ses.service.labor;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.constant.NotificationLinks;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.labor.LaborNoticeDto;
import com.ses.dto.labor.LaborNoticeGenerateRequest;
import com.ses.dto.mail.MailAttachment;
import com.ses.entity.Candidate;
import com.ses.entity.Document;
import com.ses.entity.DocumentDelivery;
import com.ses.entity.DocumentVersion;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerDispatchEmployment;
import com.ses.entity.LaborCondition;
import com.ses.entity.LaborConditionAllowance;
import com.ses.entity.LaborReminderLog;
import com.ses.entity.SysUser;
import com.ses.mapper.CandidateMapper;
import com.ses.mapper.DocumentDeliveryMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.mapper.EngineerDispatchEmploymentMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.LaborConditionAllowanceMapper;
import com.ses.mapper.LaborConditionMapper;
import com.ses.mapper.LaborReminderLogMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.SystemConfigMapper;
import com.ses.service.DocumentService;
import com.ses.service.IssuerProfileService;
import com.ses.service.MailService;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.compliance.ComplianceDocumentGenerator;
import com.ses.service.notification.NotificationMessageText;
import com.ses.service.security.DataScopeService;
import com.ses.service.storage.DocumentStorage;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * 労働条件通知書の生成・交付・受領（#1258 MR-05）。
 *
 * <p>値は確定した台帳の版だけから作る。移行の版からは作らず、必須項目が空なら
 * 足りない項目の一覧を出して止める。派遣の雇用条件と食い違う間も作れない。
 * 同じ版・同じ用紙・同じ様式の版・同じ見本状態は1つにし（版IDとhashを残す）。
 * 社労士の確認日を入れた後や様式の版を変えた後は、新しい通知書を作って渡す（#1436）。</p>
 *
 * <p>電子交付（メール・画面）は本人の希望を確認した日が必須
 * （{@code labor-notice.electronic.require-wish}、初期値true。決まりの見直しに備える）。
 * 社労士の確認日（{@code labor-notice.form.reviewed-date}）が無い間はPDFに「見本」と出す。</p>
 */
@Service
@RequiredArgsConstructor
public class LaborNoticeServiceImpl implements LaborNoticeService {

    public static final String TYPE = ComplianceDocumentGenerator.TYPE_LABOR_CONDITION_NOTICE;
    private static final Set<String> METHODS = Set.of("PAPER", "EMAIL", "PORTAL");

    private final LaborConditionMapper conditionMapper;
    private final LaborConditionAllowanceMapper allowanceMapper;
    private final DocumentDeliveryMapper deliveryMapper;
    private final DocumentVersionMapper documentVersionMapper;
    private final EngineerMapper engineerMapper;
    private final CandidateMapper candidateMapper;
    private final EngineerDispatchEmploymentMapper dispatchEmploymentMapper;
    private final LaborReminderLogMapper reminderLogMapper;
    private final SysUserMapper sysUserMapper;
    private final DocumentService documentService;
    private final ComplianceDocumentGenerator generator;
    private final DataScopeService dataScopeService;
    private final DocumentStorage documentStorage;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private IssuerProfileService issuerProfileService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MailService mailService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationService notificationService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MessageSource messageSource;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SystemConfigMapper systemConfigMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.EngineerAccountLinkService engineerAccountLinkService;
    /** 文書linkの書込み窓口（文書行lock・epoch増分）。直接mapperへ書かない。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.document.DocumentLinkCommandService documentLinkCommandService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LaborNoticeDto generateAndDeliver(Long laborConditionId,
                                             LaborNoticeGenerateRequest request) {
        assertAdminOrHr();
        LaborCondition condition = requireCondition(laborConditionId);
        // 要員登録後に候補者側で作られた版（engineer_id 空の既存行を含む）は、
        // 交付の時点で要員へ結び付ける（#1706）。付けないと交付記録も
        // engineer_id 空になり、要員詳細・入社課題から見えない。
        linkConvertedEngineer(condition);
        if (!LaborCondition.STATUS_CONFIRMED.equals(condition.getStatus())) {
            throw BusinessException.of(400, "laborNotice.error.notConfirmed");
        }
        if (LaborCondition.REASON_MIGRATION.equals(condition.getRevisionReason())) {
            throw BusinessException.of(400, "laborNotice.error.migrationNotAllowed");
        }
        if (condition.getEngineerId() != null) {
            dataScopeService.assertAllowedEngineer(condition.getEngineerId());
            Engineer engineer = engineerMapper.selectById(condition.getEngineerId());
            if (engineer != null && "BP".equals(engineer.getEmploymentType())) {
                throw BusinessException.of(400, "laborCondition.error.bpNotAllowed");
            }
        }
        String method = request == null || request.getDeliveryMethod() == null
                ? "PAPER" : request.getDeliveryMethod();
        if (!METHODS.contains(method)) {
            throw BusinessException.of(400, "laborNotice.error.invalidMethod");
        }
        if (condition.getEngineerId() == null && "PORTAL".equals(method)) {
            // 候補者にはログインが無いため、書面かメールだけ。
            throw BusinessException.of(400, "laborNotice.error.candidatePortalNotAllowed");
        }
        if (request != null && request.getRecipientWishConfirmedDate() != null
                && request.getRecipientWishConfirmedDate().isAfter(LocalDate.now())) {
            throw BusinessException.of(400, "laborNotice.error.wishConfirmedDateFuture");
        }
        if ("PORTAL".equals(method) && condition.getEngineerId() != null
                && portalUserId(condition.getEngineerId()) == null) {
            // 本人が開けるアカウントが無い画面交付は、渡したことにならない（#1380）。
            throw BusinessException.of(400, "laborNotice.error.portalAccountRequired");
        }
        if ("EMAIL".equals(method)) {
            String email = resolveRecipientEmail(condition, request);
            if (email == null || email.isBlank()) {
                throw BusinessException.of(400, "laborNotice.error.recipientEmailRequired");
            }
            if (!isValidEmail(email.trim())) {
                throw BusinessException.of(400, "laborNotice.error.recipientEmailInvalid");
            }
        }
        boolean electronic = !"PAPER".equals(method);
        if (electronic && requireWish()
                && (!Boolean.TRUE.equals(request.getRecipientWishConfirmed())
                || request.getRecipientWishConfirmedDate() == null)) {
            throw BusinessException.of(400, "laborNotice.error.wishConfirmationRequired");
        }
        List<String> differences = dispatchDifferences(condition);
        if (!differences.isEmpty()) {
            throw BusinessException.of(400, "laborNotice.error.dispatchDifference",
                    String.join(", ", differences));
        }
        String formType = resolveFormType(condition, request);
        boolean explanationRequired = explanationRightRequired(condition, formType);
        List<String> missing = missingFields(condition, explanationRequired);
        if (!missing.isEmpty()) {
            throw BusinessException.of(400, "laborNotice.error.missingFields",
                    String.join(", ", missing));
        }

        String workerName = workerName(condition);
        String hash = conditionHash(condition);
        // 見本かどうか（社労士の確認日の有無）と様式の版も交付の鍵に入れる（#1436）。
        // 入れないと、確認日を入れた後に作り直しても前の「見本」入りのPDFが
        // そのまま渡され、様式の版を変えても前の様式のままになる。
        boolean sample = configValue("labor-notice.form.reviewed-date") == null;
        int templateVersion = templateVersion();
        String businessKey = deliveryBusinessKey(condition.getId(), formType, hash,
                templateVersion, sample);
        DocumentDelivery existing = deliveryMapper.selectOne(new LambdaQueryWrapper<DocumentDelivery>()
                .eq(DocumentDelivery::getTenantId, tenantId())
                .eq(DocumentDelivery::getDeliveryBusinessKey, businessKey)
                .last("LIMIT 1"));
        if (existing == null || !"READY".equals(existing.getGenerationState())) {
            // 指紋の計算方法が変わる前に作られた交付記録も、同じ版・同じ用紙・
            // 同じ様式の版・同じ見本状態なら同じ1件として扱う（#1342）。
            // 見本状態は記録に残らないため、保存された指紋から現在の見本状態の
            // 鍵を再計算して一致する行だけを再利用する。一致しない行（見本の
            // 状態が違う行、鍵に見本状態が入る前に作られた行）は再利用せず
            // 作り直す（前のPDFはそのまま残る）。
            DocumentDelivery legacy = deliveryMapper.selectList(
                            new LambdaQueryWrapper<DocumentDelivery>()
                                    .eq(DocumentDelivery::getTenantId, tenantId())
                                    .eq(DocumentDelivery::getLaborConditionId, condition.getId())
                                    .eq(DocumentDelivery::getDocumentType, TYPE)
                                    .eq(DocumentDelivery::getNoticeForm, formType)
                                    .eq(DocumentDelivery::getGenerationState, "READY")
                                    .orderByAsc(DocumentDelivery::getId))
                    .stream()
                    .filter(candidate -> String.valueOf(templateVersion)
                            .equals(candidate.getTemplateVersion()))
                    .filter(candidate -> candidate.getSnapshotHash() != null
                            && deliveryBusinessKey(condition.getId(), formType,
                                    candidate.getSnapshotHash(), templateVersion, sample)
                                    .equals(candidate.getDeliveryBusinessKey()))
                    .findFirst()
                    .orElse(null);
            if (legacy != null) {
                existing = legacy;
            }
        }
        if (existing != null && "READY".equals(existing.getGenerationState())) {
            // 同じ版・同じ用紙・同じ様式の版・同じ見本状態は1つ。
            // 再交付しても最初の交付日・方法は上書きしない。
            return deliver(existing, condition, method, request, workerName, null);
        }

        String employerName = null;
        String employerAddress = null;
        Long legalEntityId = condition.getLegalEntityId();
        if (legalEntityId == null && condition.getEngineerId() != null) {
            Engineer engineer = engineerMapper.selectById(condition.getEngineerId());
            legalEntityId = engineer == null ? null : engineer.getLegalEntityId();
        }
        if (issuerProfileService != null) {
            com.ses.dto.form.IssuerSnapshot issuer = issuerProfileService.resolve(legalEntityId, null);
            if (issuer != null) {
                employerName = issuer.legalName();
                employerAddress = joinNonBlank(issuer.postalCode(), issuer.addressLine1(),
                        issuer.addressLine2());
            }
        }
        List<LaborConditionAllowance> allowances = allowanceMapper.selectList(
                new LambdaQueryWrapper<LaborConditionAllowance>()
                        .eq(LaborConditionAllowance::getTenantId, tenantId())
                        .eq(LaborConditionAllowance::getLaborConditionId, condition.getId())
                        .orderByAsc(LaborConditionAllowance::getSortOrder));
        ComplianceDocumentGenerator.Content content = generator.buildLaborConditionNotice(
                condition, allowances, workerName, employerName, employerAddress,
                formType, explanationRequired, sample);
        // フォントに無い文字（𠮷・絵文字等）を黙って消さないよう、生成前に知らせて止める（#1499）。
        List<String> unsupported = generator.findUnsupportedCharacters(content, messageSource);
        if (!unsupported.isEmpty()) {
            throw BusinessException.of(400, "laborNotice.error.unsupportedCharacters",
                    String.join(" ", unsupported));
        }
        byte[] pdf = generator.toPdf(content, messageSource, sample ? "見本" : null);

        Document doc = documentService.registerGenerated(
                com.ses.dto.document.DocumentRegisterRequest.builder()
                        .documentType(TYPE)
                        .direction("OUTGOING")
                        .title("労働条件通知書")
                        .counterpartyType("INTERNAL")
                        .counterpartyNameSnapshot(workerName)
                        .transactionDate(LocalDate.now())
                        .sourceType("LABOR_CONDITION_NOTICE")
                        .businessKey("LABOR_NOTICE:" + condition.getId() + ":" + formType)
                        // 文書台帳の冪等鍵にも見本状態を入れる。入れないと交付の
                        // 記録は新しくなっても、台帳が前の「見本」入りの文書を
                        // 返し、ダウンロードされるPDFが前のままになる（#1436）。
                        .versionDiscriminator("v" + templateVersion + ":" + hash
                                + ":" + (sample ? "sample" : "reviewed"))
                        .originalName("labor-condition-notice-" + condition.getId() + ".pdf")
                        .contentType("application/pdf")
                        .legalEntityId(legalEntityId)
                        .targetType(condition.getEngineerId() != null ? "ENGINEER" : "CANDIDATE")
                        .targetId(condition.getEngineerId() != null
                                ? condition.getEngineerId() : condition.getCandidateId())
                        .build(),
                new ByteArrayInputStream(pdf));
        documentService.confirmIfDraft(doc.getId());
        DocumentVersion version = documentVersionMapper
                .findLatestByTenantAndDocumentIdForUpdate(tenantId(), doc.getId());
        if (version == null) {
            throw BusinessException.of(409, "laborNotice.error.versionConflict");
        }

        DocumentDelivery delivery = new DocumentDelivery();
        delivery.setTenantId(tenantId());
        delivery.setEngineerId(condition.getEngineerId());
        delivery.setCandidateId(condition.getCandidateId());
        delivery.setLaborConditionId(condition.getId());
        delivery.setNoticeForm(formType);
        delivery.setDocumentId(doc.getId());
        delivery.setDocumentType(TYPE);
        delivery.setTemplateVersion(String.valueOf(templateVersion));
        delivery.setSnapshotHash(hash);
        delivery.setRecipientNameSnapshot(workerName);
        delivery.setDeliveryMethod(method);
        delivery.setDeliveryStatus("PENDING");
        delivery.setIdempotencyKey(businessKey);
        delivery.setDeliveryBusinessKey(businessKey);
        delivery.setGenerationState("READY");
        delivery.setFullDocumentVersionId(version.getId());
        delivery.setFullDocumentSha256(version.getSha256());
        delivery.setRenderEngineVersion("1.0.0");
        delivery.setVersion(0);
        if (!"CLEAN".equals(version.getScanStatus())) {
            throw BusinessException.of(403, "error.file.scanNotReady");
        }
        try {
            deliveryMapper.insert(delivery);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 二重押し・並行交付（#1370）: 先に作られた同じ交付を current read で読み直し、
            // 500にせず同じ1件を返す。
            DocumentDelivery concurrent = deliveryMapper.selectByBusinessKeyForUpdate(
                    tenantId(), businessKey);
            if (concurrent == null) {
                throw e;
            }
            return deliver(concurrent, condition, method, request, workerName, pdf);
        }
        // 作ったばかりの版は外枠transactionのsnapshotから見えないことがあるため、
        // メール添付には生成したPDFそのものを使う（#1367）。
        return deliver(delivery, condition, method, request, workerName, pdf);
    }

    /** 交付の記録と実際の送付（メール添付・本人への通知）。 */
    private LaborNoticeDto deliver(DocumentDelivery delivery, LaborCondition condition, String method,
                                   LaborNoticeGenerateRequest request, String workerName,
                                   byte[] generatedPdf) {
        // engineer_id 空のまま作られた既存の交付記録も、再交付の時点で
        // 要員へ結び付ける（#1706）。
        if (delivery.getEngineerId() == null && condition.getEngineerId() != null) {
            delivery.setEngineerId(condition.getEngineerId());
        }
        // 再交付（メール・画面で渡し直す場合）でも、最初の交付日と方法を残す。
        // 送付そのものは下で行うが、記録は初回のままにする。
        if (delivery.getDeliveredAt() == null) {
            delivery.setDeliveryMethod(method);
            delivery.setDeliveredAt(LocalDateTime.now().withNano(0));
        }
        delivery.setDeliveryStatus("DELIVERED");
        // 電子交付の根拠（本人の希望の確認）は、書面での渡し直しで消さない（#1343）。
        // 確認済みを未確認へ戻す上書きはせず、確認日も新しい確認がある時だけ更新する。
        if (request != null && Boolean.TRUE.equals(request.getRecipientWishConfirmed())) {
            delivery.setRecipientWishConfirmedFlag(1);
            if (request.getRecipientWishConfirmedDate() != null) {
                delivery.setRecipientWishConfirmedDate(request.getRecipientWishConfirmedDate());
            }
        } else if (delivery.getRecipientWishConfirmedFlag() == null
                && request != null && request.getRecipientWishConfirmed() != null) {
            delivery.setRecipientWishConfirmedFlag(0);
        }
        String email = resolveRecipientEmail(condition, request);
        if (email != null && !email.isBlank()) {
            delivery.setRecipientEmailSnapshot(email.trim());
        }
        if (deliveryMapper.updateById(delivery) != 1) {
            // 版違いで0件（#1697）。交付の記録が保存されていないのにメール送付・
            // 本人通知だけが進まないよう、送付の前に409で止める。
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        // 候補者宛てに作られた文書は CANDIDATE リンクしか持たない。再交付で
        // engineer_id を入れたら文書へ ENGINEER リンクも足す（#1706。
        // CandidateServiceImpl の登録時結び付けと同じ形）。足さないと保存期限の
        // 算出・更新（ENGINEER リンクで探す）がこの文書を見つけられず、
        // 退職後も期限が空のままになる。冪等なため、既に要員宛ての文書や
        // 新規交付でもそのまま呼んでよい。
        if (documentLinkCommandService != null && delivery.getEngineerId() != null
                && delivery.getDocumentId() != null) {
            documentLinkCommandService.link(
                    delivery.getTenantId() != null ? delivery.getTenantId() : tenantId(),
                    delivery.getDocumentId(), "ENGINEER", delivery.getEngineerId());
        }

        if ("EMAIL".equals(method)) {
            if (email == null || email.isBlank()) {
                throw BusinessException.of(400, "laborNotice.error.recipientEmailRequired");
            }
            if (mailService == null) {
                throw BusinessException.of(500, "laborNotice.error.mailUnavailable");
            }
            byte[] pdf = generatedPdf != null ? generatedPdf : readPdf(delivery);
            mailService.sendWithAttachment(email, "労働条件通知書",
                    "労働条件通知書を添付します。印刷できる形でお渡ししますので、"
                            + "内容をご確認ください。",
                    null, new MailAttachment(
                            "labor-condition-notice-" + condition.getId() + ".pdf",
                            "application/pdf", pdf), "LABOR_CONDITION_NOTICE");
        }
        if ("PORTAL".equals(method) && notificationService != null
                && condition.getEngineerId() != null) {
            Long userId = portalUserId(condition.getEngineerId());
            if (userId != null) {
                // #1494: 題名・本文とも文言key形式で保存し、表示時に閲覧者の言語で解決する。
                notificationService.publishToUser(userId, "LABOR_CONDITION_NOTICE",
                        NotificationMessageText.keyForm("notification.title.LABOR_CONDITION_NOTICE"),
                        NotificationMessageText.keyForm("notification.msg.LABOR_CONDITION_NOTICE"),
                        NotificationLinks.MY_TREATMENT_STATEMENTS,
                        "LABOR_NOTICE:" + delivery.getId(), "myTreatmentStatements");
            }
        }
        DocumentDelivery fresh = deliveryMapper.selectById(delivery.getId());
        return toDto(fresh == null ? delivery : fresh);
    }

    @Override
    public List<LaborNoticeDto> listForCondition(Long laborConditionId) {
        assertAdminOrHr();
        requireCondition(laborConditionId);
        return deliveryMapper.selectList(new LambdaQueryWrapper<DocumentDelivery>()
                        .eq(DocumentDelivery::getTenantId, tenantId())
                        .eq(DocumentDelivery::getLaborConditionId, laborConditionId)
                        .eq(DocumentDelivery::getDocumentType, TYPE)
                        .orderByDesc(DocumentDelivery::getId))
                .stream().map(this::toDto).toList();
    }

    @Override
    public List<LaborNoticeDto> listForPerson(Long engineerId, Long candidateId) {
        assertAdminOrHr();
        LambdaQueryWrapper<DocumentDelivery> wrapper = new LambdaQueryWrapper<DocumentDelivery>()
                .eq(DocumentDelivery::getTenantId, tenantId())
                .eq(DocumentDelivery::getDocumentType, TYPE)
                .orderByDesc(DocumentDelivery::getId);
        if (engineerId != null) {
            wrapper.eq(DocumentDelivery::getEngineerId, engineerId);
        } else if (candidateId != null) {
            wrapper.eq(DocumentDelivery::getCandidateId, candidateId);
        } else {
            throw BusinessException.of(400, "laborCondition.error.targetRequired");
        }
        return deliveryMapper.selectList(wrapper).stream().map(this::toDto).toList();
    }

    @Override
    public byte[] download(Long deliveryId) {
        DocumentDelivery delivery = requireDelivery(deliveryId);
        assertCanView(delivery);
        return readPdf(delivery);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LaborNoticeDto recordReceipt(Long deliveryId, LocalDate receivedDate, String note) {
        assertAdminOrHr();
        DocumentDelivery delivery = requireDelivery(deliveryId);
        return confirmReceipt(delivery, receivedDate, note);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LaborNoticeDto confirmOwnReceipt(Long engineerId, Long deliveryId) {
        DocumentDelivery delivery = requireDelivery(deliveryId);
        if (engineerId == null || !engineerId.equals(delivery.getEngineerId())) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return confirmReceipt(delivery, null, null);
    }

    private LaborNoticeDto confirmReceipt(DocumentDelivery delivery, LocalDate receivedDate,
                                          String note) {
        if (delivery.getConfirmedAt() != null) {
            // もう一度押しても変わらない。
            return toDto(delivery);
        }
        LocalDate today = LocalDate.now();
        if (receivedDate != null && receivedDate.isAfter(today)) {
            throw BusinessException.of(400, "laborNotice.error.receivedDateFuture");
        }
        delivery.setConfirmedAt(receivedDate == null || receivedDate.equals(today)
                ? LocalDateTime.now().withNano(0) : receivedDate.atStartOfDay());
        if (note != null && !note.isBlank()) {
            delivery.setConfirmationNote(note.trim());
        }
        if (deliveryMapper.updateById(delivery) == 0) {
            throw BusinessException.of(409, "laborNotice.error.versionConflict");
        }
        return toDto(deliveryMapper.selectById(delivery.getId()));
    }

    // ===== 渡し漏れ通知 =====

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int runUndeliveredReminders(LocalDate today) {
        LocalDate date = today == null ? LocalDate.now() : today;
        List<LaborCondition> confirmed = conditionMapper.selectList(
                new LambdaQueryWrapper<LaborCondition>()
                        .eq(LaborCondition::getTenantId, tenantId())
                        .eq(LaborCondition::getStatus, LaborCondition.STATUS_CONFIRMED)
                        .ne(LaborCondition::getRevisionReason, LaborCondition.REASON_MIGRATION));
        int sent = 0;
        for (LaborCondition condition : confirmed) {
            if (isDelivered(condition.getId()) || isResigned(condition)) {
                continue;
            }
            // 当てはまる段階のうち、いちばん新しい1つだけを送る（#1459。
            // 過ぎた段階まで送ると、同じ版のお知らせが一度に最大3件届く）。
            String stage = null;
            if (condition.getContractConclusionDate() != null) {
                LocalDate conclusion = condition.getContractConclusionDate();
                if (!date.isBefore(conclusion.plusDays(1))) stage = "PLUS_1";
                else if (!date.isBefore(conclusion)) stage = "DAY_0";
                else if (!date.isBefore(conclusion.minusDays(7))) stage = "MINUS_7";
            } else if (condition.getContractStartDate() != null
                    && !condition.getContractStartDate().isAfter(date.plusDays(14))) {
                stage = "NO_CONCLUSION_APPROACHING";
            }
            if (stage != null && markReminder(condition.getId(), "NOTICE_UNDELIVERED", stage)) {
                // 宛先はtenant内のHRだけで、台帳で全員の氏名を見られる人なので氏名を入れる。
                // 賃金などの中身は入れない。
                notifyRole(StatusConstants.ROLE_HR, "LABOR_NOTICE_UNDELIVERED",
                        NotificationMessageText.keyForm("notification.title.LABOR_NOTICE_UNDELIVERED"),
                        NotificationMessageText.keyForm("notification.msg.LABOR_NOTICE_UNDELIVERED",
                                personName(condition), String.valueOf(condition.getEffectiveFrom())),
                        linkFor(condition),
                        "LABOR_NOTICE_UNDELIVERED:" + condition.getId() + ":" + stage);
                sent++;
            }
        }
        return sent;
    }

    boolean markReminder(Long conditionId, String kind, String stage) {
        Long existing = reminderLogMapper.selectCount(new LambdaQueryWrapper<LaborReminderLog>()
                .eq(LaborReminderLog::getTenantId, tenantId())
                .eq(LaborReminderLog::getReminderKind, kind)
                .eq(LaborReminderLog::getLaborConditionId, conditionId)
                .eq(LaborReminderLog::getStage, stage));
        if (existing != null && existing > 0) {
            return false;
        }
        LaborReminderLog log = new LaborReminderLog();
        log.setTenantId(tenantId());
        log.setReminderKind(kind);
        log.setLaborConditionId(conditionId);
        log.setStage(stage);
        log.setNotifiedAt(LocalDateTime.now().withNano(0));
        log.setVersion(0);
        try {
            reminderLogMapper.insert(log);
            return true;
        } catch (org.springframework.dao.DuplicateKeyException e) {
            return false;
        }
    }

    void notifyRole(String role, String type, String title, String message, String link,
                    String dedupeKey) {
        if (notificationService == null) {
            return;
        }
        for (SysUser user : sysUserMapper.selectActiveByRoleAndTenant(role, tenantId())) {
            notificationService.publishToUser(user.getId(), type, title, message, link,
                    dedupeKey, "labor-contract-deadlines");
        }
    }

    private String linkFor(LaborCondition condition) {
        if (condition.getEngineerId() != null) {
            return NotificationLinks.engineerDetail(condition.getEngineerId());
        }
        return NotificationLinks.candidateDetail(condition.getCandidateId());
    }

    private String personName(LaborCondition condition) {
        if (condition.getEngineerId() != null) {
            Engineer engineer = engineerMapper.selectById(condition.getEngineerId());
            return engineer == null || engineer.getFullName() == null ? "-" : engineer.getFullName();
        }
        Candidate candidate = candidateMapper.selectById(condition.getCandidateId());
        return candidate == null || candidate.getName() == null ? "-" : candidate.getName();
    }

    private boolean isDelivered(Long conditionId) {
        return deliveryMapper.selectCount(new LambdaQueryWrapper<DocumentDelivery>()
                .eq(DocumentDelivery::getTenantId, tenantId())
                .eq(DocumentDelivery::getLaborConditionId, conditionId)
                .eq(DocumentDelivery::getDocumentType, TYPE)) > 0;
    }

    private boolean isResigned(LaborCondition condition) {
        if (condition.getEngineerId() == null) {
            return false;
        }
        Engineer engineer = engineerMapper.selectById(condition.getEngineerId());
        return engineer != null && engineer.getResignedAt() != null;
    }

    // ===== 必須項目・用紙 =====

    static boolean explanationRightRequired(LaborCondition c, String formType) {
        if ("DISPATCH".equals(formType)) {
            return true;
        }
        return LaborCondition.TERM_FIXED.equals(c.getTermType())
                || Integer.valueOf(1).equals(c.getShortTimeFlag());
    }

    List<String> missingFields(LaborCondition c, boolean explanationRequired) {
        List<String> missing = new ArrayList<>();
        // 変更（自動作成の復帰版を含む）は新たな契約締結ではないため、
        // 確定時の必須判定（LaborConditionServiceImpl.validateForConfirm）と
        // 同じく労働契約を結ぶ日を必須にしない（#1323）。確定できた版の
        // 通知書が作れず直せもしない状態を防ぎ、既に確定済みの変更版も渡せる。
        if (c.getContractConclusionDate() == null
                && !LaborCondition.REASON_CHANGE.equals(c.getRevisionReason())) {
            missing.add("contractConclusionDate");
        }
        if (c.getTermType() == null) missing.add("termType");
        if (c.getContractStartDate() == null) missing.add("contractStartDate");
        if (LaborCondition.TERM_FIXED.equals(c.getTermType()) && c.getContractEndDate() == null) {
            missing.add("contractEndDate");
        }
        if (LaborCondition.TERM_FIXED.equals(c.getTermType())) {
            if (c.getRenewalType() == null) missing.add("renewalType");
            if (c.getRenewalCriteria() == null) missing.add("renewalCriteria");
            if (c.getRenewalLimitType() == null) missing.add("renewalLimitType");
            if (c.getRenewalLimitType() != null && !"NONE".equals(c.getRenewalLimitType())
                    && c.getRenewalLimitValue() == null) {
                missing.add("renewalLimitValue");
            }
            // 通算5年を超える契約では無期転換の欄が必須（#1259）。
            if (conversionApplicable(c)) {
                if (c.getConversionOpportunityDetail() == null) {
                    missing.add("conversionOpportunityDetail");
                }
                if (c.getConversionConditionChangeFlag() == null) {
                    missing.add("conversionConditionChangeFlag");
                }
            }
        }
        if (blank(c.getWorkplaceInitial())) missing.add("workplaceInitial");
        if (blank(c.getWorkplaceScope())) missing.add("workplaceScope");
        if (blank(c.getJobInitial())) missing.add("jobInitial");
        if (blank(c.getJobScope())) missing.add("jobScope");
        if (blank(c.getWorkStartTime())) missing.add("workStartTime");
        if (blank(c.getWorkEndTime())) missing.add("workEndTime");
        if (c.getBreakMinutes() == null && blank(c.getBreakDetail())) missing.add("breakMinutes");
        if (c.getWorkStyle() == null) missing.add("workStyle");
        if (c.getWeeklyScheduledHours() == null) missing.add("weeklyScheduledHours");
        if (c.getOvertimeFlag() == null) missing.add("overtimeFlag");
        if (blank(c.getHolidaysDetail())) missing.add("holidaysDetail");
        if (blank(c.getLeaveDetail())) missing.add("leaveDetail");
        if (c.getWageType() == null) missing.add("wageType");
        if (c.getWageAmount() == null) missing.add("wageAmount");
        if (c.getOvertimePremiumRate() == null) missing.add("overtimePremiumRate");
        if (blank(c.getWageClosingDay())) missing.add("wageClosingDay");
        if (blank(c.getWagePaymentDay())) missing.add("wagePaymentDay");
        if (blank(c.getWagePaymentMethod())) missing.add("wagePaymentMethod");
        if (c.getDeductionFlag() == null) missing.add("deductionFlag");
        if (c.getSalaryRaiseFlag() == null) missing.add("salaryRaiseFlag");
        if (c.getBonusFlag() == null) missing.add("bonusFlag");
        if (c.getRetirementAllowanceFlag() == null) missing.add("retirementAllowanceFlag");
        if (c.getRetirementAge() == null && blank(c.getRetirementDetail())) {
            missing.add("retirementDetail");
        }
        if (c.getResignationNoticeDays() == null) missing.add("resignationNoticeDays");
        if (blank(c.getDismissalGroundsDetail())) missing.add("dismissalGroundsDetail");
        if (blank(c.getSocialInsuranceDetail())) missing.add("socialInsuranceDetail");
        if (blank(c.getEmploymentInsuranceDetail())) missing.add("employmentInsuranceDetail");
        if (blank(c.getConsultationContactDetail())) missing.add("consultationContactDetail");
        if (explanationRequired && blank(c.getExplanationRequestContactDetail())) {
            missing.add("explanationRequestContactDetail");
        }
        if (blank(c.getWorkRulesLocation())) missing.add("workRulesLocation");
        return missing;
    }

    private boolean conversionApplicable(LaborCondition c) {
        List<LaborCondition> versions = conditionMapper.selectList(
                new LambdaQueryWrapper<LaborCondition>()
                        .eq(LaborCondition::getTenantId, tenantId())
                        .eq(LaborCondition::getStatus, LaborCondition.STATUS_CONFIRMED)
                        .and(w -> {
                            if (c.getEngineerId() != null) {
                                w.eq(LaborCondition::getEngineerId, c.getEngineerId());
                            } else {
                                w.eq(LaborCondition::getCandidateId, c.getCandidateId());
                            }
                        }));
        if (versions.stream().noneMatch(v -> v.getId().equals(c.getId()))) {
            versions = new ArrayList<>(versions);
            versions.add(c);
        }
        return LaborDeadlineCalculator.calculate(versions, null).conversionApplicable();
    }

    private String resolveFormType(LaborCondition condition, LaborNoticeGenerateRequest request) {
        if (request != null && request.getFormType() != null) {
            if (!Set.of("GENERAL", "DISPATCH").contains(request.getFormType())) {
                throw BusinessException.of(400, "laborNotice.error.invalidFormType");
            }
            return request.getFormType();
        }
        boolean dispatch = Integer.valueOf(1).equals(condition.getDispatchWorkerFlag())
                || (condition.getEngineerId() != null
                && dispatchEmploymentMapper.selectCount(
                        new LambdaQueryWrapper<EngineerDispatchEmployment>()
                                .eq(EngineerDispatchEmployment::getTenantId, tenantId())
                                .eq(EngineerDispatchEmployment::getEngineerId,
                                        condition.getEngineerId())) > 0);
        return dispatch ? "DISPATCH" : "GENERAL";
    }

    private List<String> dispatchDifferences(LaborCondition c) {
        if (c.getEngineerId() == null) {
            return List.of();
        }
        List<EngineerDispatchEmployment> rows = dispatchEmploymentMapper.selectList(
                new LambdaQueryWrapper<EngineerDispatchEmployment>()
                        .eq(EngineerDispatchEmployment::getTenantId, tenantId())
                        .eq(EngineerDispatchEmployment::getEngineerId, c.getEngineerId()));
        List<String> differences = new ArrayList<>();
        for (EngineerDispatchEmployment d : rows) {
            boolean overlaps = (d.getValidTo() == null || !c.getEffectiveFrom().isAfter(d.getValidTo()))
                    && (c.getEffectiveTo() == null || !c.getEffectiveTo().isBefore(d.getValidFrom()));
            if (!overlaps) {
                continue;
            }
            if (differ(c.getTermType(), d.getEmploymentTermType())) differences.add("termType");
            if (differ(c.getContractStartDate(), d.getEmploymentStartDate())) {
                differences.add("contractStartDate");
            }
            if (differ(c.getContractEndDate(), d.getEmploymentEndDate())) {
                differences.add("contractEndDate");
            }
            if (differ(c.getContinuousStartDate(), d.getContinuousEmploymentStartDate())) {
                differences.add("continuousStartDate");
            }
            if (differ(c.getSalaryRaiseFlag(), d.getSalaryRaiseFlag())) {
                differences.add("salaryRaiseFlag");
            }
            if (differ(c.getBonusFlag(), d.getBonusFlag())) differences.add("bonusFlag");
            if (differ(c.getRetirementAllowanceFlag(), d.getRetirementAllowanceFlag())) {
                differences.add("retirementAllowanceFlag");
            }
        }
        return differences.stream().distinct().toList();
    }

    private static boolean differ(Object a, Object b) {
        return a != null && b != null && !a.equals(b);
    }

    // ===== 補助 =====

    /** 本人が画面で受け取れる有効なアカウントのユーザーID。無ければnull（#1380）。 */
    private Long portalUserId(Long engineerId) {
        if (engineerAccountLinkService == null || engineerId == null) {
            return null;
        }
        com.ses.entity.EngineerAccountLink link =
                engineerAccountLinkService.findByEngineerId(engineerId);
        if (link == null || link.getSysUserId() == null) {
            return null;
        }
        SysUser user = sysUserMapper.selectByIdAndTenant(link.getSysUserId(), tenantId());
        return user != null && Integer.valueOf(1).equals(user.getStatus())
                ? user.getId() : null;
    }

    private String resolveRecipientEmail(LaborCondition condition,
                                         LaborNoticeGenerateRequest request) {
        String email = request == null ? null : request.getRecipientEmail();
        if ((email == null || email.isBlank()) && condition.getCandidateId() != null) {
            Candidate candidate = candidateMapper.selectByIdForTenant(
                    condition.getCandidateId(), tenantId());
            email = candidate == null ? null : candidate.getContactEmail();
        }
        return email == null ? null : email.trim();
    }

    /** アドレスの形の検査（#1368）。送信失敗を交付済みに見せないための入口の守り。 */
    static boolean isValidEmail(String email) {
        if (email == null || email.length() > 254) {
            return false;
        }
        try {
            jakarta.mail.internet.InternetAddress[] parsed =
                    jakarta.mail.internet.InternetAddress.parse(email, true);
            return parsed.length == 1 && email.equals(parsed[0].getAddress())
                    && email.contains("@")
                    && email.substring(email.indexOf('@') + 1).contains(".");
        } catch (jakarta.mail.internet.AddressException e) {
            return false;
        }
    }

    private byte[] readPdf(DocumentDelivery delivery) {
        DocumentVersion version = delivery.getFullDocumentVersionId() == null
                ? documentVersionMapper.findLatestByDocumentId(delivery.getDocumentId())
                : documentVersionMapper.selectById(delivery.getFullDocumentVersionId());
        if (version == null || !"CLEAN".equals(version.getScanStatus())) {
            throw BusinessException.of(403, "error.file.scanNotReady");
        }
        try {
            byte[] pdf = documentStorage.readAll(version.getStorageKey());
            if (pdf == null || pdf.length == 0) {
                throw BusinessException.of(404, "error.scope.notFound");
            }
            return pdf;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw BusinessException.of(500, "error.file.readFailed");
        }
    }

    private void assertCanView(DocumentDelivery delivery) {
        String role = SecurityUtils.currentRole();
        if (StatusConstants.ROLE_ADMIN.equals(role) || StatusConstants.ROLE_HR.equals(role)) {
            if (delivery.getEngineerId() != null) {
                dataScopeService.assertAllowedEngineer(delivery.getEngineerId());
            }
            return;
        }
        if ("要員".equals(role) && engineerAccountLinkService != null) {
            Long own = engineerAccountLinkService.findEngineerIdByUserId(SecurityUtils.currentUserId());
            if (own != null && own.equals(delivery.getEngineerId())) {
                return;
            }
        }
        throw BusinessException.of(403, "error.forbidden");
    }

    private String workerName(LaborCondition condition) {
        if (condition.getEngineerId() != null) {
            Engineer engineer = engineerMapper.selectById(condition.getEngineerId());
            return engineer == null ? null : engineer.getFullName();
        }
        Candidate candidate = candidateMapper.selectByIdForTenant(
                condition.getCandidateId(), tenantId());
        return candidate == null ? null : candidate.getName();
    }

    static String conditionHash(LaborCondition c) {
        // 版の中身の指紋。確定版は変わらないため、同じ版からは同じhashになる。
        StringBuilder sb = new StringBuilder();
        org.springframework.beans.BeanWrapperImpl wrapper =
                new org.springframework.beans.BeanWrapperImpl(c);
        for (java.beans.PropertyDescriptor pd : wrapper.getPropertyDescriptors()) {
            // 確定した後に変わる項目（次の版確定で入る適用終了日、候補者→要員の
            // 結び付けで入る要員ID）は指紋に入れない（#1342）。同じ版・同じ用紙が
            // 2件にならないための守りで、通知書に印字される中身は全て含む。
            if (Set.of("class", "createdAt", "updatedAt", "deletedFlag", "version",
                    "effectiveTo", "engineerId", "candidateId")
                    .contains(pd.getName())) {
                continue;
            }
            sb.append(pd.getName()).append('=')
                    .append(wrapper.getPropertyValue(pd.getName())).append(';');
        }
        return sha256(sb.toString());
    }

    /** 交付の鍵。版の中身・用紙・様式の版・見本状態が同じものだけを同じ1件にする。 */
    static String deliveryBusinessKey(Long conditionId, String formType, String hash,
                                      int templateVersion, boolean sample) {
        return sha256("LABOR_NOTICE:" + conditionId + ":" + formType + ":" + hash
                + ":v" + templateVersion + ":" + (sample ? "sample" : "reviewed"));
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private boolean requireWish() {
        String value = configValue("labor-notice.electronic.require-wish");
        return value == null || !"false".equalsIgnoreCase(value.trim());
    }

    private int templateVersion() {
        String value = configValue("compliance.template.LABOR_CONDITION_NOTICE.version");
        try {
            return value == null ? 1 : Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    private String configValue(String key) {
        if (systemConfigMapper == null) {
            return null;
        }
        com.ses.entity.SystemConfig config = systemConfigMapper.selectOne(
                new LambdaQueryWrapper<com.ses.entity.SystemConfig>()
                        .eq(com.ses.entity.SystemConfig::getConfigKey, key)
                        .last("LIMIT 1"));
        return config == null || config.getConfigValue() == null
                || config.getConfigValue().isBlank() ? null : config.getConfigValue();
    }

    /**
     * engineer_id が空の版に、候補者へ紐づく要員がいれば engineer_id を入れて
     * 保存する（#1706）。版の中身は変えず、未設定の行に限って1列だけ書く
     * （CandidateServiceImpl の登録時結び付けと同じ形）。
     */
    private void linkConvertedEngineer(LaborCondition condition) {
        if (condition.getEngineerId() != null || condition.getCandidateId() == null) {
            return;
        }
        // 候補者行を lock して登録処理と直列化する。lock しないと、結び付けの
        // 確認と交付記録の作成の間に登録が割り込み、交付記録だけ
        // engineer_id 空のまま残る。
        Candidate candidate = candidateMapper.selectByIdForUpdateForTenant(
                condition.getCandidateId(), tenantId());
        if (candidate == null || candidate.getConvertedEngineerId() == null) {
            return;
        }
        Long engineerId = candidate.getConvertedEngineerId();
        conditionMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<LaborCondition>()
                        .eq(LaborCondition::getId, condition.getId())
                        .eq(LaborCondition::getTenantId, tenantId())
                        .isNull(LaborCondition::getEngineerId)
                        .set(LaborCondition::getEngineerId, engineerId));
        condition.setEngineerId(engineerId);
    }

    private LaborCondition requireCondition(Long id) {
        LaborCondition condition = id == null ? null : conditionMapper.selectOne(
                new LambdaQueryWrapper<LaborCondition>()
                        .eq(LaborCondition::getTenantId, tenantId())
                        .eq(LaborCondition::getId, id));
        if (condition == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return condition;
    }

    private DocumentDelivery requireDelivery(Long id) {
        DocumentDelivery delivery = id == null ? null : deliveryMapper.selectOne(
                new LambdaQueryWrapper<DocumentDelivery>()
                        .eq(DocumentDelivery::getTenantId, tenantId())
                        .eq(DocumentDelivery::getId, id)
                        .eq(DocumentDelivery::getDocumentType, TYPE));
        if (delivery == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return delivery;
    }

    private LaborNoticeDto toDto(DocumentDelivery delivery) {
        LaborNoticeDto dto = new LaborNoticeDto();
        dto.setDeliveryId(delivery.getId());
        dto.setDocumentId(delivery.getDocumentId());
        dto.setLaborConditionId(delivery.getLaborConditionId());
        dto.setEngineerId(delivery.getEngineerId());
        dto.setCandidateId(delivery.getCandidateId());
        dto.setFormType(delivery.getNoticeForm());
        dto.setTemplateVersion(delivery.getTemplateVersion());
        dto.setSnapshotHash(delivery.getSnapshotHash());
        dto.setDeliveryMethod(delivery.getDeliveryMethod());
        dto.setDeliveryStatus(delivery.getDeliveryStatus());
        dto.setDeliveredAt(delivery.getDeliveredAt());
        dto.setConfirmedAt(delivery.getConfirmedAt());
        dto.setRecipientWishConfirmed(delivery.getRecipientWishConfirmedFlag() == null
                ? null : delivery.getRecipientWishConfirmedFlag() == 1);
        dto.setRecipientWishConfirmedDate(delivery.getRecipientWishConfirmedDate());
        dto.setRecipientNameSnapshot(delivery.getRecipientNameSnapshot());
        return dto;
    }

    private void assertAdminOrHr() {
        String role = SecurityUtils.currentRole();
        if (!StatusConstants.ROLE_ADMIN.equals(role) && !StatusConstants.ROLE_HR.equals(role)) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String joinNonBlank(String... parts) {
        List<String> present = new ArrayList<>();
        for (String part : parts) {
            if (part != null && !part.isBlank()) {
                present.add(part.trim());
            }
        }
        return present.isEmpty() ? null : String.join(" ", present);
    }

    private String tenantId() {
        return AccountingTenantContextHolder.requireTenantContext();
    }
}
