package com.ses.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.notification.NotificationDto;
import com.ses.entity.Notification;
import com.ses.entity.NotificationRead;
import com.ses.mapper.NotificationMapper;
import com.ses.mapper.NotificationReadMapper;
import com.ses.service.NotificationService;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.notification.WebhookNotifier;
import com.ses.service.notification.NotificationOutboxService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.LocalDate;
import java.util.List;

import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;

@lombok.extern.slf4j.Slf4j
@Service
@RequiredArgsConstructor
public class NotificationServiceImpl implements NotificationService {

    private final NotificationMapper notificationMapper;
    private final NotificationReadMapper notificationReadMapper;
    private final WebhookNotifier webhookNotifier;
    private final MessageSource messageSource;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private OrganizationScopeService organizationScopeService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationOutboxService notificationOutboxService;
    /** 「自分の安全の設定」を開けるかの規則（#1006）。スライスでは無いため任意依存にし、無い時は開けない扱いにする。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.SecondFactorAccess secondFactorAccess;
    /** 閲覧者が開けない画面へのURLを返さないための判定（#1508）。未配線のsliceでは従来どおり返す。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.MenuAccessService menuAccessService;
    /** 文書詳細リンクの閲覧可否判定（#1517 / #1525 review 低1）。循環回避・slice互換のため遅延・任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService> documentServiceProvider;

    private static final java.util.regex.Pattern DOCUMENT_DETAIL_LINK =
            java.util.regex.Pattern.compile("^/document/detail/(\\d+)(?:[?#].*)?$");

    private final UserOrganizationMapper userOrganizationMapper;
    private final SysUserMapper sysUserMapper;
    private final java.time.Clock clock;

    @Override
    public List<NotificationDto> getRecentNotifications(Long userId) {
        String tenantId = explicitTenantId();
        List<Long> organizations = scopedIds();
        List<NotificationDto> list = organizations == null
                ? notificationMapper.selectPageForUserByTenant(tenantId, userId, null, null, 10, 0)
                : notificationMapper.selectPageForUserScopedByTenant(tenantId, userId, null, null, 10, 0,
                organizationScopeService.hasFullAccess(), organizations);
        java.util.Set<Long> accessibleDocumentIds = findAccessibleDocumentIds(list);
        list.forEach(dto -> translateDto(dto, accessibleDocumentIds));
        hideUnreachableSecuritySettings(list);
        return list;
    }

    @Override
    public Page<NotificationDto> pageForUser(Long userId, long current, long size, String type, Boolean unreadOnly) {
        // LIMIT/OFFSET を自前で組み立てるため PaginationInnerInterceptor の maxLimit が効かない。
        // 正規化しないと ?size=999999999 で通知テーブル全件をメモリに載せられてしまう
        // （/api/notifications は要員を含む全ロールが到達できる）。int キャストの桁溢れも防ぐ。
        Page<NotificationDto> safe = com.ses.common.util.PageUtils.safePage(current, size);
        current = safe.getCurrent();
        size = safe.getSize();
        Page<NotificationDto> page = new Page<>(current, size);
        int offset = (int) ((current - 1) * size);
        List<Long> ids = scopedIds();
        String tenantId = explicitTenantId();
        List<NotificationDto> records = ids == null
                ? notificationMapper.selectPageForUserByTenant(tenantId, userId, type, unreadOnly, (int) size, offset)
                : notificationMapper.selectPageForUserScopedByTenant(tenantId, userId, type, unreadOnly, (int) size, offset,
                organizationScopeService.hasFullAccess(), ids);
        java.util.Set<Long> accessibleDocumentIds = findAccessibleDocumentIds(records);
        records.forEach(dto -> translateDto(dto, accessibleDocumentIds));
        hideUnreachableSecuritySettings(records);
        long total = ids == null
                ? notificationMapper.countPageForUserByTenant(tenantId, userId, type, unreadOnly)
                : notificationMapper.countPageForUserScopedByTenant(tenantId, userId, type, unreadOnly,
                organizationScopeService.hasFullAccess(), ids);
        page.setRecords(records);
        page.setTotal(total);
        return page;
    }

    /** 通知日時の表示形式。created_atはAsia/TokyoのClockで書かれる現地時刻のため、そのまま整形する。 */
    private static final java.time.format.DateTimeFormatter NOTIFICATION_DATE_FORMAT =
            java.time.format.DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm");

    private void translateDto(NotificationDto dto, java.util.Set<Long> accessibleDocumentIds) {
        // #318: dateはどの経路でも埋められておらず常にnullだった。created_atから表示文字列を作る。
        if (dto.getDate() == null && dto.getCreatedAt() != null) {
            dto.setDate(dto.getCreatedAt().format(NOTIFICATION_DATE_FORMAT));
        }
        // key形式・旧文言の解決はWebhookと共通（NotificationMessageText）。画面は閲覧者の言語で、
        // 文言が無い保存値は従来どおりそのまま出す。
        // link_url が無い旧 ACCOUNT_SECURITY 通知（#1006）は、管理者なら利用者管理で確かめられる。
        if ((dto.getLinkUrl() == null || dto.getLinkUrl().isBlank())
                && "ACCOUNT_SECURITY".equals(dto.getType())
                && com.ses.common.constant.StatusConstants.ROLE_ADMIN
                        .equals(com.ses.common.util.SecurityUtils.currentRole())) {
            dto.setLinkUrl(com.ses.common.constant.NotificationLinks.USER_LIST);
        }
        rewriteLinkForRecipient(dto);
        dropLinkRecipientCannotOpen(dto, accessibleDocumentIds);
        dto.setMessage(com.ses.service.notification.NotificationMessageText.resolve(
                dto.getMessage(), messageSource, LocaleContextHolder.getLocale(), dto.getMessage()));
        // 題名も本文と同じく表示時に訳す（#1215。key形式の題名・旧い派遣お知らせの英語題名）。
        dto.setTitle(com.ses.service.notification.NotificationMessageText.resolveTitle(
                dto.getType(), dto.getTitle(), messageSource,
                LocaleContextHolder.getLocale(), dto.getTitle()));
    }

    /**
     * 保存済み通知のリンクを、閲覧者本人が開ける画面へ読み替える（#1220 / #1225）。
     *
     * <p>発行側は宛先 role に合わせて本人画面のリンクで作るよう直したが、既存行には
     * download API 直リンク（再認証の窓が無く403のJSONだけが出る）や、要員が開けない
     * 管理画面リンク（承認・雇用勤怠・資格管理・ライフサイクル詳細・要員一覧等）が残る。
     * 本人宛として一覧に出す以上、押して開ける先へ寄せる。認可は緩めない:
     * 読み替え先はいずれも本人の画面で、他人のデータは出ない。</p>
     */
    private void rewriteLinkForRecipient(NotificationDto dto) {
        String link = dto.getLinkUrl();
        if (link == null || link.isBlank()) {
            return;
        }
        // #1220: 旧・月次管理レポート通知（download API直リンク）→ 受取画面（再認証の窓）。
        java.util.regex.Matcher delivery = java.util.regex.Pattern
                .compile("^/api/management-reports/deliveries/(\\d+)/download(?:\\?.*)?$").matcher(link);
        if (delivery.matches()) {
            dto.setLinkUrl(com.ses.common.constant.NotificationLinks
                    .managementReport(Long.valueOf(delivery.group(1))));
            return;
        }
        if (!"要員".equals(com.ses.common.util.SecurityUtils.currentRole())) {
            return;
        }
        String type = dto.getType() == null ? "" : dto.getType();
        switch (type) {
            case "APPROVAL_APPROVED", "APPROVAL_STEP_APPROVED", "APPROVAL_CONFLICT" -> {
                if (link.startsWith("/approval/")) {
                    dto.setLinkUrl(selfServiceLinkForApproval(dto.getMessage()));
                }
            }
            case "OVERTIME_COMPLIANCE" -> {
                if (link.startsWith("/work-record")) {
                    java.util.regex.Matcher month = java.util.regex.Pattern
                            .compile("[?&]month=(\\d{4}-\\d{2})").matcher(link);
                    dto.setLinkUrl(month.find()
                            ? com.ses.common.constant.NotificationLinks.myTimesheet(month.group(1))
                            : com.ses.common.constant.NotificationLinks.MY_TIMESHEET);
                }
            }
            case "CERTIFICATION_EXPIRY", "CERTIFICATION_REINSTATEMENT" -> {
                if (link.startsWith("/certification-learning-skill-gap")) {
                    dto.setLinkUrl(com.ses.common.constant.NotificationLinks.MY_CERTIFICATION);
                }
            }
            case "TASK_DUE_SOON", "TASK_OVERDUE", "CASE_BLOCKED", "CASE_COMPLETED",
                    "DUAL_CONFIRMATION_PENDING", "DUAL_CONFIRMATION_CONFIRMED",
                    "DUAL_CONFIRMATION_REJECTED" -> {
                if (link.startsWith("/lifecycle/")) {
                    dto.setLinkUrl(com.ses.common.constant.NotificationLinks.MY_LIFECYCLE);
                }
            }
            case "FILE_RESCAN" -> {
                if (!link.startsWith("/my/")) {
                    dto.setLinkUrl(com.ses.common.constant.NotificationLinks.MY_PROFILE);
                }
            }
            // 健康・面談・1on1の既存行（#1283 review 中1）: 要員が開けない管理画面リンクを本人画面へ。
            // 新規発行分は発行側で受信者ごとに寄せ済みで、本人画面リンクはそのまま通る。
            case "HEALTH_NOTICE" -> {
                if (link.equals(com.ses.common.constant.NotificationLinks.HEALTH)
                        || link.startsWith(com.ses.common.constant.NotificationLinks.HEALTH + "/")
                        || link.startsWith(com.ses.common.constant.NotificationLinks.HEALTH + "?")) {
                    dto.setLinkUrl(com.ses.common.constant.NotificationLinks.PROFILE_HEALTH);
                }
            }
            case "INTERVIEW_CONFIRMED", "INTERVIEW_CHANGED", "INTERVIEW_CANCELLED",
                    "INTERVIEW_REMINDER" -> {
                if (link.startsWith("/interview")) {
                    dto.setLinkUrl(com.ses.common.constant.NotificationLinks.MY_INTERVIEWS);
                }
            }
            case "ONE_ON_ONE_REQUESTED", "ONE_ON_ONE_SCHEDULED", "ONE_ON_ONE_CANCELLED" -> {
                if (link.startsWith(com.ses.common.constant.NotificationLinks.ONE_ON_ONES)) {
                    dto.setLinkUrl(com.ses.common.constant.NotificationLinks.MY_ONE_ON_ONES);
                }
            }
            default -> {
                // その他は発行側のリンクをそのまま使う。
            }
        }
    }

    /**
     * 発行後にメニューを外された等で、閲覧者がもう開けない画面へのリンクは出さない（#1508）。通知自体は残す。
     * {@code /}・{@code /my/**}・{@code /profile/**} など、メニューの無い共通の画面はそのまま通る。
     * 文書詳細リンク（{@code /document/detail/{id}}）は、閲覧者がその文書を開けるかもまとめて確かめる（#1517 / #1525 review 低1）。
     */
    private void dropLinkRecipientCannotOpen(NotificationDto dto,
                                             java.util.Set<Long> accessibleDocumentIds) {
        String link = dto.getLinkUrl();
        if (link == null || !link.startsWith("/")) {
            return;
        }
        if (menuAccessService != null && !menuAccessService.canCurrentUserOpenPath(link)) {
            dto.setLinkUrl(null);
            return;
        }
        if (accessibleDocumentIds != null) {
            Long documentId = extractDocumentDetailId(link);
            if (documentId != null && !accessibleDocumentIds.contains(documentId)) {
                dto.setLinkUrl(null);
            }
        }
    }

    /** ページ内の文書詳細リンクIDをまとめて1回で判定する。DocumentService 未配線時は null（制限なし）。 */
    private java.util.Set<Long> findAccessibleDocumentIds(List<NotificationDto> notifications) {
        com.ses.service.DocumentService documentService =
                documentServiceProvider == null ? null : documentServiceProvider.getIfAvailable();
        if (documentService == null) {
            return null;
        }
        java.util.Set<Long> requested = new java.util.HashSet<>();
        for (NotificationDto dto : notifications) {
            Long documentId = extractDocumentDetailId(dto.getLinkUrl());
            if (documentId != null) {
                requested.add(documentId);
            }
        }
        if (requested.isEmpty()) {
            return java.util.Set.of();
        }
        try {
            java.util.Set<Long> allowed = documentService.findAccessibleDocumentIds(requested);
            return allowed == null ? java.util.Set.of() : allowed;
        } catch (com.ses.common.exception.BusinessException e) {
            return java.util.Set.of();
        }
    }

    private static Long extractDocumentDetailId(String link) {
        if (link == null) {
            return null;
        }
        java.util.regex.Matcher matcher = DOCUMENT_DETAIL_LINK.matcher(link);
        return matcher.matches() ? Long.valueOf(matcher.group(1)) : null;
    }

    /** 承認結果通知の本文（key形式JSONの4要素目=申請種別）から本人の画面を決める。 */
    private String selfServiceLinkForApproval(String message) {
        String requestType = "";
        if (message != null && message.startsWith("[")) {
            try {
                java.util.List<String> parts = new com.fasterxml.jackson.databind.ObjectMapper()
                        .readValue(message, new com.fasterxml.jackson.core.type.TypeReference<>() {
                        });
                if (parts.size() > 3 && parts.get(3) != null) {
                    requestType = parts.get(3);
                }
            } catch (Exception ignored) {
                // 読めない本文は本人のダッシュボードへ寄せる（開けない承認画面へは送らない）。
            }
        }
        return switch (requestType) {
            case "leave.request", "leave.cancel" -> com.ses.common.constant.NotificationLinks.MY_LEAVE;
            case "expense.request" -> com.ses.common.constant.NotificationLinks.MY_EXPENSES;
            case "profile.change", "skill.change", "career.change" ->
                    com.ses.common.constant.NotificationLinks.MY_PROFILE;
            default -> com.ses.common.constant.NotificationLinks.MY_DASHBOARD;
        };
    }

    /**
     * 閲覧者が「自分の安全の設定」（/security/settings）を開けない時は、その遷移先を外す（#1006）。
     *
     * <p>この画面は認証アプリを使える主体だけに開き、ほかの人には404を返す。開けるかは今の session とログイン方式で決まり、
     * 通知を書く時（宛先は別の人で、設定も後で変わり得る）には決められないため、画面と同じ規則で読む時に判定する。
     * 保存済みの通知にも同じく効く。{@link #translateDto} の補完（管理者は利用者管理）の後に外し、補完させない。</p>
     */
    private void hideUnreachableSecuritySettings(List<NotificationDto> notifications) {
        List<NotificationDto> targets = notifications.stream()
                .filter(dto -> com.ses.common.constant.NotificationLinks.SECURITY_SETTINGS.equals(dto.getLinkUrl()))
                .toList();
        if (!targets.isEmpty() && !canOpenSecuritySettings()) {
            targets.forEach(dto -> dto.setLinkUrl(null));
        }
    }

    /** {@code SecuritySettingsPageController} と同じ判定。確かめられない時は開けない扱いにする。 */
    private boolean canOpenSecuritySettings() {
        if (secondFactorAccess == null
                || !(org.springframework.web.context.request.RequestContextHolder.getRequestAttributes()
                instanceof org.springframework.web.context.request.ServletRequestAttributes attributes)) {
            return false;
        }
        return secondFactorAccess.mayUseTotp(
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication(),
                attributes.getRequest());
    }

    @Override
    public long unreadCount(Long userId) {
        List<Long> ids = scopedIds();
        String tenantId = explicitTenantId();
        return ids == null
                ? notificationMapper.countUnreadByTenant(tenantId, userId)
                : notificationMapper.countUnreadScopedByTenant(tenantId, userId,
                organizationScopeService.hasFullAccess(), ids);
    }

    @Override
    public Notification findVisible(Long notificationId, Long userId) {
        List<Long> ids = scopedIds();
        // 組織スコープが未配線の時は、一覧と同じく組織の条件を付けない。
        boolean fullAccess = ids == null || organizationScopeService.hasFullAccess();
        return notificationMapper.selectVisibleScopedByTenant(
                explicitTenantId(), notificationId, userId, fullAccess, ids);
    }

    @Override
    public void markRead(Long notificationId, Long userId) {
        List<Long> ids = scopedIds();
        String tenantId = explicitTenantId();
        long visible = ids == null
                ? notificationMapper.countVisibleByTenant(tenantId, notificationId, userId)
                : notificationMapper.countVisibleScopedByTenant(tenantId, notificationId, userId,
                organizationScopeService.hasFullAccess(), ids);
        if (visible == 0) return;
        try {
            NotificationRead read = new NotificationRead();
            read.setNotificationId(notificationId);
            read.setUserId(userId);
            read.setReadAt(LocalDateTime.now(clock));
            notificationReadMapper.insert(read);
        } catch (DuplicateKeyException e) {
            // insert ignore equivalent
        }
    }

    @Override
    public void markAllRead(Long userId) {
        List<Long> ids = scopedIds();
        String tenantId = explicitTenantId();
        if (ids == null) {
            notificationMapper.markAllReadForUserByTenant(tenantId, userId);
        } else {
            notificationMapper.markAllReadForUserScopedByTenant(tenantId, userId,
                    organizationScopeService.hasFullAccess(), ids);
        }
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void publish(String type, String title, String message, String linkUrl, String dedupeKey) {
        publishInternal(null, type, title, message, linkUrl, dedupeKey, menuKeyForType(type));
    }

    private String menuKeyForType(String type) {
        if (type == null) return null;
        return switch (type) {
            case "TIMESHEET_SUBMITTED", "ATTENDANCE_WITHDRAWN" -> "work-record";
            case "TIMESHEET_REJECTED" -> "my-timesheet";
            case "INVOICE_OVERDUE", "BP_AMOUNT_MISMATCH", "PORTAL_INVOICE_INQUIRY" -> "invoice";
            case "CONTRACT_END", "CONTRACT_DRAFT", "CONTRACT_RENEWAL_DRAFT", "CONTRACT_RENEWAL_DRAFT_ERROR",
                    "RENEWAL_ESCALATION" -> "contract";
            case "BENCH_LONG", "FOLLOWUP_OVERDUE" -> "engineer";
            case "PROJECT_URGENT" -> "project";
            case "PROPOSAL_STALE" -> "proposal";
            case "FOLLOW_UP" -> "customer";
            case "MAIL_FAILED" -> "user";
            // 労働条件通知書のメール交付失敗（#1368 / PR #1424 review 中2）。HR宛の専用種別で、
            // HR が持つ雇用契約の期限メニューに結び付ける（user メニューだと HR の一覧に出ない）。
            case "LABOR_CONDITION_MAIL_FAILED" -> "labor-contract-deadlines";
            case "CASHFLOW_ALERT" -> "dashboard";
            case "APPROVAL_REQUESTED", "APPROVAL_RETURNED", "APPROVAL_APPROVED",
                    "APPROVAL_REJECTED", "APPROVAL_SLA_ESCALATED", "APPROVAL_CONFIG_GAP" -> "approval";
            case "ORDER_RECEIVED_PENDING", "ORDER_ACK_PENDING" -> "sales-order";
            case "ACCEPTANCE_UNSUBMITTED", "ACCEPTANCE_OVERDUE", "ACCEPTANCE_REJECTED",
                    "ACCEPTANCE_ACCEPTED" -> "acceptance";
            // S14 engineer-self-service-portal-v2: 本人宛のself-service通知は要員が持つメニューへ紐付ける。
            // approval engineのAPPROVAL_*通知はmenuKey=approvalのため要員には不可視であり、
            // 各featureが本人向け通知を別途発行する（T089/T091実装ガイダンス）。
            case "CHANGE_REQUEST_APPLIED", "CHANGE_REQUEST_RETURNED", "CHANGE_REQUEST_REJECTED" -> "myProfile";
            case "EXPENSE_ACCOUNTING_SENT", "EXPENSE_PAID", "EXPENSE_REJECTED", "EXPENSE_RETURNED" -> "myExpenses";
            case "LEAVE_REJECTED", "LEAVE_RETURNED" -> "myLeave";
            case "SURVEY_CAMPAIGN", "SURVEY_REMINDER" -> "mySurveys";
            case "CERTIFICATION_EXPIRY" -> "engineer";
            // #1225: タスク担当者本人宛。menu_keyが無いと非管理者から不可視になる。
            // 要員にもtodoメニューを付与済み（V256）で、/todoは本人のタスクだけを出す。
            case "TASK_ASSIGNED", "TASK_DUE_CHANGED", "TASK_DUE_SOON", "TASK_OVERDUE" -> "todo";
            case "ASSET_OVERDUE", "ASSET_RETURN_REMINDER", "ASSET_LEASE_EXPIRING",
                    "ASSET_LOST_INCIDENT" -> "asset-management";
            default -> null;
        };
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void publish(String type, String title, String message, String linkUrl, String dedupeKey, String menuKey) {
        publishInternal(null, type, title, message, linkUrl, dedupeKey, menuKey);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void publishToUser(Long userId, String type, String title, String message, String linkUrl, String dedupeKey) {
        publishInternal(userId, type, title, message, linkUrl, dedupeKey, menuKeyForType(type));
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void publishToUser(Long userId, String type, String title, String message, String linkUrl, String dedupeKey, String menuKey) {
        publishInternal(userId, type, title, message, linkUrl, dedupeKey, menuKey);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public Long publishToUserAndGetOutboxId(Long userId, String type, String title, String message,
                                             String linkUrl, String dedupeKey, String menuKey) {
        return publishInternal(userId, type, title, message, linkUrl, dedupeKey, menuKey);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.NESTED,
            rollbackFor = Exception.class)
    public Long publishToUserAndGetOutboxIdWithoutDispatch(Long userId, String type, String title,
                                                            String message, String linkUrl,
                                                            String dedupeKey, String menuKey) {
        // outbox側の登録例外はNESTED savepointへrollbackし、bridgeが結果式へ変換する。
        // これにより外側の配布transactionをrollback-onlyへ汚染せず、通知だけの孤児も残さない。
        return publishInternal(userId, type, title, message, linkUrl, dedupeKey, menuKey, null, false);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void publishToOrganization(Long organizationId, String type, String title, String message,
                                       String linkUrl, String dedupeKey) {
        if (organizationId == null) {
            // #797: 宛先が解決できない通知を無言で捨てない（呼出側の宛先解決漏れを検知する）。
            log.warn("宛先組織が未指定のため通知を作成しません: type={} dedupeKey={}", type, dedupeKey);
            return;
        }
        publishInternal(null, type, title, message, linkUrl, dedupeKey, menuKeyForType(type), organizationId, true);
    }

    private Long publishInternal(Long userId, String type, String title, String message, String linkUrl, String dedupeKey, String menuKey) {
        return publishInternal(userId, type, title, message, linkUrl, dedupeKey, menuKey, null, true);
    }

    private Long publishInternal(Long userId, String type, String title, String message, String linkUrl,
                                 String dedupeKey, String menuKey, Long organizationId,
                                 boolean dispatchAfterCommit) {
        // 宛先ユーザーも組織も解決できない業務通知を全体配信へフォールバックさせない。
        // NULL組織を許すのは、明示的なプラットフォーム共通通知(SYSTEM)だけとする。
        if (userId == null && organizationId == null && !"SYSTEM".equals(type)) {
            // #797: 全体配信へのフォールバックはしないが、無言破棄にもしない。
            // 本文には個人情報が入り得るためtypeとdedupeKeyだけを残す。
            log.warn("宛先ユーザー・組織が未指定のため通知を作成しません: type={} dedupeKey={}",
                    type, dedupeKey);
            return null;
        }
        try {
            Notification notification = new Notification();
            String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
            if (userId != null && sysUserMapper.selectByIdAndTenant(userId, tenantId) == null) {
                // recipient IDだけを別tenantから持ち込む経路を許可しない。
                log.warn("宛先ユーザーがtenant内に存在しないため通知を作成しません: type={} dedupeKey={}",
                        type, dedupeKey);
                return null;
            }
            notification.setTenantId(tenantId);
            notification.setRecipientUserId(userId);
            notification.setType(type);
            // t_notification.title VARCHAR(200) / message VARCHAR(500)（outboxも同じ）。
            // 利用者入力や集約（阻害タスク名の連結等）を含む通知が列幅を超えると、
            // strict modeのinsert失敗で呼出元の業務transactionごとrollbackするため、
            // 保存直前に抜粋へ切り詰める。原文は各業務レコード側に残る。
            // key形式（["key", 引数…]）はJSONを壊さず引数側を切り詰める
            // （単純に切ると壊れたJSONが保存され、生JSONが表示されてしまう）。
            notification.setTitle(com.ses.service.notification.NotificationMessageText
                    .truncateForColumn(title, 200));
            notification.setMessage(com.ses.service.notification.NotificationMessageText
                    .truncateForColumn(message, 500));
            notification.setLinkUrl(linkUrl);
            notification.setMenuKey(menuKey);
            // 宛先ユーザーが明確な通知は、宛先の現在主所属へ固定する。NULLは全組織共通通知だけに残す。
            notification.setOrganizationId(organizationId != null ? organizationId : resolveRecipientOrganizationId(userId));
            // dedupe_key はグローバル一意のため、宛先ユーザーごとに個別発行するイベントでは受信者を含める。
            // これがないと同一eventの2人目以降がユニーク制約で破棄される（R3R-33）。
            notification.setDedupeKey(canonicalDedupeKey(userId, dedupeKey));
            notification.setCreatedAt(LocalDateTime.now(clock));
            notificationMapper.insert(notification);

            Long outboxId = null;
            if (notificationOutboxService != null) {
                outboxId = notificationOutboxService.enqueue(notification);
                if (outboxId != null && dispatchAfterCommit) {
                    final Long dispatchOutboxId = outboxId;
                    Runnable dispatch = () -> notificationOutboxService.dispatchOneAsync(dispatchOutboxId);
                    if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
                        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                                new org.springframework.transaction.support.TransactionSynchronization() {
                                    @Override
                                    public void afterCommit() {
                                        dispatch.run();
                                    }
                                });
                    } else {
                        dispatch.run();
                    }
                }
            } else if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
                // 旧構成（outbox beanなし）との互換経路。通常のSpring構成ではoutboxを使用する。
                final Notification finalNotification = notification;
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                        new org.springframework.transaction.support.TransactionSynchronization() {
                            @Override
                            public void afterCommit() {
                                webhookNotifier.notify(finalNotification);
                            }
                        }
                );
            } else {
                webhookNotifier.notify(notification);
            }
            return outboxId;
        } catch (DuplicateKeyException e) {
            // idempotent
            return null;
        }
    }

    private String canonicalDedupeKey(Long userId, String dedupeKey) {
        // #1008: t_notification.dedupe_key は NOT NULL・既定値なし。キーを渡さない呼出が
        // 実MySQLでinsert失敗し、呼出元の業務transaction・定時処理まで巻き込むため、
        // 未指定時は一意キーを生成して必ず保存できる形にする（重複防止は効かないが、
        // 呼出側がキーを渡していない以上、落とすより残す方が正しい）。
        String key = (dedupeKey == null || dedupeKey.isBlank())
                ? "AUTO:" + java.util.UUID.randomUUID()
                : dedupeKey.trim();
        String suffix = "";
        if (userId != null) {
            suffix = "#u" + userId;
            if (key.endsWith(suffix)) {
                key = key.substring(0, key.length() - suffix.length());
            }
        }
        // dedupe_key VARCHAR(200)。超過はinsert失敗になるため、宛先suffixを保って切り詰める。
        int maxKeyLength = 200 - suffix.length();
        if (key.length() > maxKeyLength) {
            key = key.substring(0, maxKeyLength);
        }
        return key + suffix;
    }

    private List<Long> scopedIds() {
        return organizationScopeService == null ? null
                : new java.util.ArrayList<>(organizationScopeService.allowedOrganizationIds());
    }

    private String explicitTenantId() {
        return com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
    }

    private Long resolveRecipientOrganizationId(Long userId) {
        if (userId == null || userOrganizationMapper == null) {
            return null;
        }
        return userOrganizationMapper.selectPrimaryOrganizationIdByTenant(
                explicitTenantId(), userId, LocalDate.now(clock));
    }
}
