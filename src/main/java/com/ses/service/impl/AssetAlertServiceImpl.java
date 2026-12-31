package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.entity.Asset;
import com.ses.entity.AssetAssignment;
import com.ses.entity.AssetLostIncident;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.SysUser;
import com.ses.entity.UserOrganization;
import com.ses.mapper.AssetAssignmentMapper;
import com.ses.mapper.AssetMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.service.AssetAlertService;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class AssetAlertServiceImpl implements AssetAlertService {

    private final AssetAssignmentMapper assetAssignmentMapper;
    private final AssetMapper assetMapper;
    private final EngineerAccountLinkMapper engineerAccountLinkMapper;
    private final SysUserMapper sysUserMapper;
    private final UserOrganizationMapper userOrganizationMapper;
    private final NotificationService notificationService;
    private final AssetAssigneeNameResolver assigneeNameResolver;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int checkOverdueAssignments() {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        LocalDate today = LocalDate.now();
        List<AssetAssignment> activeList = assetAssignmentMapper.selectList(new LambdaQueryWrapper<AssetAssignment>()
                .eq(AssetAssignment::getStatus, "ACTIVE")
                .isNotNull(AssetAssignment::getExpectedReturnDate)
                .lt(AssetAssignment::getExpectedReturnDate, today));

        int alertCount = 0;
        for (AssetAssignment as : activeList) {
            // 状態の1列だけを、まだACTIVEで期限を過ぎた行に限って書く（#1697）。
            // 全列の書き戻しでは返却などの並行更新と重なると版違いで0件になり、
            // 期限超過になっていないのに通知だけが出る。0件は通知しない。
            int updated = assetAssignmentMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AssetAssignment>()
                            .eq(AssetAssignment::getId, as.getId())
                            .eq(AssetAssignment::getStatus, "ACTIVE")
                            .isNotNull(AssetAssignment::getExpectedReturnDate)
                            .lt(AssetAssignment::getExpectedReturnDate, today)
                            .set(AssetAssignment::getStatus, "OVERDUE")
                            .set(AssetAssignment::getUpdatedAt, java.time.LocalDateTime.now())
                            .setSql("version = COALESCE(version, 0) + 1"));
            if (updated != 1) {
                continue;
            }
            as.setStatus("OVERDUE");

            Asset asset = assetMapper.selectById(as.getAssetId());
            String dedupeKey = "asset:overdue:" + as.getId() + ":" + today;

            // #1230: 題名・本文ともkey形式で保存する。
            publishToRelevantUsers(
                    "ASSET_OVERDUE",
                    com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.ASSET_OVERDUE.title", assetLabel(asset)),
                    com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.ASSET_OVERDUE", assetLabel(asset),
                            assigneeDisplayName(as), as.getExpectedReturnDate()),
                    as.getAssetId(),
                    dedupeKey,
                    recipientsForAssignment(as, true)
            );
            alertCount++;
        }

        // 7日前 / 3日前 / 当日 接近通知
        List<Integer> reminderDays = List.of(0, 3, 7);
        for (int days : reminderDays) {
            LocalDate targetDate = today.plusDays(days);
            List<AssetAssignment> upcomingList = assetAssignmentMapper.selectList(new LambdaQueryWrapper<AssetAssignment>()
                    .eq(AssetAssignment::getStatus, "ACTIVE")
                    .eq(AssetAssignment::getExpectedReturnDate, targetDate));

            for (AssetAssignment assignment : upcomingList) {
                String dedupeKey = "asset:reminder:" + assignment.getId() + ":" + days + ":" + today;
                String title = days == 0
                        ? com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.ASSET_RETURN_REMINDER.titleToday")
                        : com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.ASSET_RETURN_REMINDER.title", days);
                Asset reminderAsset = assetMapper.selectById(assignment.getAssetId());
                String content = com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.ASSET_RETURN_REMINDER",
                        assetLabel(reminderAsset), targetDate);
                publishToRelevantUsers(
                        "ASSET_RETURN_REMINDER",
                        title,
                        content,
                        assignment.getAssetId(),
                        dedupeKey,
                        recipientsForAssignment(assignment, true)
                );
            }
        }

        log.info("Overdue and upcoming asset assignments check completed: found={}", alertCount);
        return alertCount;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int checkExpiringLeases() {
        AccountingTenantContextHolder.requireTenantContext();
        LocalDate today = LocalDate.now();
        LocalDate threshold = today.plusDays(30);

        List<Asset> expiringList = assetMapper.selectList(new LambdaQueryWrapper<Asset>()
                .ne(Asset::getStatus, "DISPOSED")
                .isNotNull(Asset::getLeaseExpiry)
                .between(Asset::getLeaseExpiry, today, threshold));

        int alertCount = 0;
        for (Asset asset : expiringList) {
            String dedupeKey = "asset:lease-expiring:" + asset.getId() + ":" + asset.getLeaseExpiry();
            List<AssetAssignment> currentAssignments = assetAssignmentMapper.selectList(new LambdaQueryWrapper<AssetAssignment>()
                    .eq(AssetAssignment::getAssetId, asset.getId())
                    .in(AssetAssignment::getStatus, List.of("ACTIVE", "OVERDUE")));
            Set<Long> recipients = new LinkedHashSet<>(managementUserIds());
            currentAssignments.forEach(assignment -> recipients.addAll(recipientsForAssignment(assignment, false)));
            publishToRelevantUsers(
                    "ASSET_LEASE_EXPIRING",
                    com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.ASSET_LEASE_EXPIRING.title", asset.getAssetTag()),
                    com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.ASSET_LEASE_EXPIRING", asset.getAssetName(), asset.getLeaseExpiry()),
                    asset.getId(),
                    dedupeKey,
                    recipients
            );
            alertCount++;
        }
        log.info("Expiring leases check completed: found={}", alertCount);
        return alertCount;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void notifyLostAssetIncident(Asset asset, AssetLostIncident incident) {
        AccountingTenantContextHolder.requireTenantContext();
        if (asset == null) return;
        if (incident == null || incident.getId() == null) return;
        String dedupeKey = "asset:lost:" + incident.getId();
        Set<Long> recipients = new LinkedHashSet<>(managementUserIds());
        if (incident.getReportedBy() != null) {
            recipients.add(incident.getReportedBy());
        }
        assetAssignmentMapper.selectList(new LambdaQueryWrapper<AssetAssignment>()
                        .eq(AssetAssignment::getAssetId, asset.getId())
                        .in(AssetAssignment::getStatus, List.of("ACTIVE", "OVERDUE")))
                .forEach(assignment -> recipients.addAll(recipientsForAssignment(assignment, false)));
        publishToRelevantUsers(
                "ASSET_LOST_INCIDENT",
                com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.ASSET_LOST_INCIDENT.title", assetLabel(asset)),
                com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.ASSET_LOST_INCIDENT", assetLabel(asset),
                        reporterDisplayName(incident.getReportedBy())),
                asset.getId(),
                dedupeKey,
                recipients
        );
        log.warn("Lost asset incident notification published for assetTag={}", asset.getAssetTag());
    }

    @Override
    public List<AssetAssignment> getOverdueAssignments() {
        AccountingTenantContextHolder.requireTenantContext();
        LocalDate today = LocalDate.now();
        return assetAssignmentMapper.selectList(new LambdaQueryWrapper<AssetAssignment>()
                .and(w -> w.eq(AssetAssignment::getStatus, "OVERDUE")
                        .or(ow -> ow.eq(AssetAssignment::getStatus, "ACTIVE")
                .isNotNull(AssetAssignment::getExpectedReturnDate)
                .lt(AssetAssignment::getExpectedReturnDate, today))));
    }

    /** 対象者、対象者の現行上長、管理担当（管理者/HR）へ個別通知する。全体配信へフォールバックしない。 */
    private String assigneeDisplayName(AssetAssignment assignment) {
        if (assigneeNameResolver != null) {
            String name = assigneeNameResolver.resolve(assignment.getAssigneeType(), assignment.getAssigneeId());
            if (name != null) {
                return name;
            }
        } else if ("USER".equals(assignment.getAssigneeType())) {
            return userDisplayName(assignment.getAssigneeId());
        }
        return AssetAssigneeNameResolver.typeLabel(assignment.getAssigneeType());
    }

    private String reporterDisplayName(Long reportedBy) {
        // 同一tenantの利用者だけを解決し、他tenant・不明は氏名もIDも出さない（#319）。
        return userDisplayName(reportedBy);
    }

    private Set<Long> recipientsForAssignment(AssetAssignment assignment, boolean includeManagement) {
        Set<Long> recipients = new LinkedHashSet<>();
        if (assignment == null || assignment.getAssigneeId() == null) {
            return recipients;
        }
        if ("USER".equals(assignment.getAssigneeType())) {
            recipients.add(assignment.getAssigneeId());
        } else if ("ENGINEER".equals(assignment.getAssigneeType())) {
            String tenantId = AccountingTenantContextHolder.requireTenantContext();
            EngineerAccountLink link = engineerAccountLinkMapper
                    .selectByEngineerIdAndTenant(assignment.getAssigneeId(), tenantId);
            if (link != null && link.getSysUserId() != null) {
                recipients.add(link.getSysUserId());
            }
        }
        Set<Long> initial = new LinkedHashSet<>(recipients);
        for (Long userId : initial) {
            userOrganizationMapper.selectList(new LambdaQueryWrapper<UserOrganization>()
                            .eq(UserOrganization::getUserId, userId)
                            .eq(UserOrganization::getTenantId, AccountingTenantContextHolder.requireTenantContext())
                            .eq(UserOrganization::getPrimaryFlag, 1)
                            .le(UserOrganization::getValidFrom, LocalDate.now())
                            .and(w -> w.isNull(UserOrganization::getValidTo).or().ge(UserOrganization::getValidTo, LocalDate.now())))
                    .stream().map(UserOrganization::getManagerUserId)
                    .filter(java.util.Objects::nonNull)
                    .forEach(recipients::add);
        }
        if (includeManagement) {
            recipients.addAll(managementUserIds());
        }
        return recipients;
    }

    private Set<Long> managementUserIds() {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Set<Long> ids = new LinkedHashSet<>();
        for (String role : List.of("管理者", "HR")) {
            ids.addAll(sysUserMapper.selectActiveByRoleAndTenant(role, tenantId).stream()
                    .map(SysUser::getId).filter(java.util.Objects::nonNull).toList());
        }
        return ids;
    }

    private void publishToRelevantUsers(String type, String title, String message, Long assetId,
                                        String dedupeKey, Set<Long> recipientIds) {
        for (Long recipientId : recipientIds) {
            SysUser recipient = sysUserMapper.selectByIdAndTenant(
                    recipientId, AccountingTenantContextHolder.requireTenantContext());
            if (recipient == null || !Integer.valueOf(1).equals(recipient.getStatus())) {
                continue;
            }
            // 要員は資産台帳を開けないため、本人の画面へ案内する。
            boolean self = "要員".equals(recipient.getRole());
            String menuKey = self ? "my-assets" : "asset-management";
            String linkUrl = self ? com.ses.common.constant.NotificationLinks.myAsset(assetId) : com.ses.common.constant.NotificationLinks.asset(assetId);
            notificationService.publishToUser(recipientId, type, title, message, linkUrl, dedupeKey, menuKey);
        }
    }

    /** 資産の表示名（管理番号＋資産名）。内部IDは出さない（#319）。 */
    private String assetLabel(Asset asset) {
        if (asset == null) {
            return "管理番号未設定の資産";
        }
        String tag = asset.getAssetTag() != null && !asset.getAssetTag().isBlank()
                ? asset.getAssetTag() : "管理番号未設定";
        String name = asset.getAssetName();
        return name != null && !name.isBlank() ? tag + "（" + name + "）" : tag;
    }

    /**
     * 利用者の表示名。同一tenantの利用者だけを解決し、他tenant・不明な場合は
     * 氏名もIDも出さず「不明」とする（#319）。
     */
    private String userDisplayName(Long userId) {
        if (userId == null) {
            return "不明";
        }
        SysUser user = sysUserMapper.selectByIdAndTenant(
                userId, AccountingTenantContextHolder.requireTenantContext());
        if (user == null) {
            return "不明";
        }
        if (user.getRealName() != null && !user.getRealName().isBlank()) {
            return user.getRealName();
        }
        return user.getUsername() != null && !user.getUsername().isBlank() ? user.getUsername() : "不明";
    }

}
