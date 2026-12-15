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
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;

@Service
@RequiredArgsConstructor
public class NotificationServiceImpl implements NotificationService {

    private final NotificationMapper notificationMapper;
    private final NotificationReadMapper notificationReadMapper;
    private final WebhookNotifier webhookNotifier;
    private final MessageSource messageSource;
    private final ObjectMapper objectMapper = new ObjectMapper();
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private OrganizationScopeService organizationScopeService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationOutboxService notificationOutboxService;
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
        list.forEach(this::translateDto);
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
        records.forEach(this::translateDto);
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

    private void translateDto(NotificationDto dto) {
        // #318: dateはどの経路でも埋められておらず常にnullだった。created_atから表示文字列を作る。
        if (dto.getDate() == null && dto.getCreatedAt() != null) {
            dto.setDate(dto.getCreatedAt().format(NOTIFICATION_DATE_FORMAT));
        }
        // #680: 旧い配布通知に残る内部用語（snapshot）は、保存済みの行も表示時に業務の言葉へ読み替える。
        if ("snapshotを確認できます（ダウンロード時に再認証が必要です）。".equals(dto.getMessage())) {
            dto.setMessage(messageSource.getMessage("notification.msg.MANAGEMENT_REPORT", null,
                    "月次管理レポートを確認できます（ダウンロード時に再認証が必要です）。",
                    LocaleContextHolder.getLocale()));
            return;
        }
        if (dto.getMessage() != null && dto.getMessage().startsWith("[")) {
            try {
                List<String> parts = objectMapper.readValue(dto.getMessage(), new TypeReference<List<String>>(){});
                if (!parts.isEmpty()) {
                    String key = parts.get(0);
                    Object[] args = parts.subList(1, parts.size()).toArray();
                    localizeCodeArguments(key, args);
                    String translated = messageSource.getMessage(key, args, dto.getMessage(), LocaleContextHolder.getLocale());
                    dto.setMessage(translated);
                }
            } catch (Exception e) {
                // Not JSON or missing key, ignore and leave as is
            }
        }
    }

    /**
     * 文言の引数のうち内部コードを渡しているものと、その表示名のkeyの接頭辞（#537）。
     * 保存済みの通知も表示時に置き換えるため、書込側はコードのまま残し、閲覧者の言語で表示名へ写す。
     */
    private static final java.util.Map<String, java.util.Map<Integer, String>> CODE_ARGUMENT_LABEL_PREFIXES =
            java.util.Map.of(
                    "notification.msg.APPROVAL_REQUESTED", java.util.Map.of(1, "approval.requestType."),
                    // #537: 差戻し・承認・却下・競合・ステップ承認も申請種別を付け、表示時に閲覧者の言語の表示名へ写す。
                    // 種別を持たない保存済みの旧通知は旧keyのまま読めるよう、新key（.withType）にだけ対応表を持つ。
                    "notification.msg.APPROVAL_RETURNED.withType", java.util.Map.of(2, "approval.requestType."),
                    "notification.msg.APPROVAL_APPROVED.withType", java.util.Map.of(2, "approval.requestType."),
                    "notification.msg.APPROVAL_REJECTED.withType", java.util.Map.of(2, "approval.requestType."),
                    "notification.msg.APPROVAL_CONFLICT.withType", java.util.Map.of(2, "approval.requestType."),
                    "notification.msg.APPROVAL_STEP_APPROVED.withType", java.util.Map.of(2, "approval.requestType."),
                    "notification.msg.APPROVAL_SLA_ESCALATED.withType", java.util.Map.of(3, "approval.requestType."));

    private void localizeCodeArguments(String key, Object[] args) {
        java.util.Map<Integer, String> prefixes = CODE_ARGUMENT_LABEL_PREFIXES.get(key);
        if (prefixes == null) {
            return;
        }
        prefixes.forEach((index, prefix) -> {
            if (index < args.length && args[index] instanceof String code && !code.isBlank()) {
                // 未定義のコードは設定の確認に必要なため、コードのまま残す。
                args[index] = messageSource.getMessage(prefix + code, null, code, LocaleContextHolder.getLocale());
            }
        });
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
            case "TIMESHEET_SUBMITTED" -> "work-record";
            case "TIMESHEET_REJECTED" -> "my-timesheet";
            case "INVOICE_OVERDUE", "BP_AMOUNT_MISMATCH", "PORTAL_INVOICE_INQUIRY" -> "invoice";
            case "CONTRACT_END", "CONTRACT_DRAFT", "CONTRACT_RENEWAL_DRAFT", "RENEWAL_ESCALATION" -> "contract";
            case "BENCH_LONG", "FOLLOWUP_OVERDUE" -> "engineer";
            case "PROJECT_URGENT" -> "project";
            case "PROPOSAL_STALE" -> "proposal";
            case "FOLLOW_UP" -> "customer";
            case "MAIL_FAILED" -> "user";
            case "CASHFLOW_ALERT" -> "dashboard";
            case "APPROVAL_REQUESTED", "APPROVAL_RETURNED", "APPROVAL_APPROVED",
                    "APPROVAL_REJECTED", "APPROVAL_SLA_ESCALATED", "APPROVAL_CONFIG_GAP" -> "approval";
            case "ORDER_RECEIVED_PENDING", "ORDER_ACK_PENDING" -> "sales-order";
            case "ACCEPTANCE_UNSUBMITTED", "ACCEPTANCE_OVERDUE", "ACCEPTANCE_REJECTED" -> "acceptance";
            // S14 engineer-self-service-portal-v2: 本人宛のself-service通知は要員が持つメニューへ紐付ける。
            // approval engineのAPPROVAL_*通知はmenuKey=approvalのため要員には不可視であり、
            // 各featureが本人向け通知を別途発行する（T089/T091実装ガイダンス）。
            case "CHANGE_REQUEST_APPLIED" -> "myProfile";
            case "EXPENSE_ACCOUNTING_SENT", "EXPENSE_PAID" -> "myExpenses";
            case "SURVEY_CAMPAIGN" -> "mySurveys";
            case "CERTIFICATION_EXPIRY" -> "engineer";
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
            return null;
        }
        try {
            Notification notification = new Notification();
            String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
            if (userId != null && sysUserMapper.selectByIdAndTenant(userId, tenantId) == null) {
                // recipient IDだけを別tenantから持ち込む経路を許可しない。
                return null;
            }
            notification.setTenantId(tenantId);
            notification.setRecipientUserId(userId);
            notification.setType(type);
            notification.setTitle(title);
            notification.setMessage(message);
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
                    Runnable dispatch = () -> notificationOutboxService.dispatchOne(dispatchOutboxId);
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
        if (userId == null || dedupeKey == null) {
            return dedupeKey;
        }
        String suffix = "#u" + userId;
        return dedupeKey.endsWith(suffix) ? dedupeKey : dedupeKey + suffix;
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
