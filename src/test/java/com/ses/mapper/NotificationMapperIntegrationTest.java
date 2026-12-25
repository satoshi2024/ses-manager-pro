package com.ses.mapper;

import com.ses.entity.Notification;
import com.ses.entity.NotificationRead;
import com.ses.entity.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * markAllReadForUser の一括既読化SQLをH2上で検証する（P8フォローアップ）。
 * 未読は既読化され、既に既読済みの行は重複挿入されずUNIQUE制約にも違反しないこと、
 * 他ユーザーの既読状態には影響しないことを確認する。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/engineer-schema-h2.sql")
@Transactional
class NotificationMapperIntegrationTest {

    @Autowired
    private NotificationMapper notificationMapper;

    @Autowired
    private NotificationReadMapper notificationReadMapper;

    @Autowired
    private SysUserMapper sysUserMapper;

    @BeforeEach
    void setUp() {
        ensureAdminUser(1L, "admin_test1");
        ensureAdminUser(2L, "admin_test2");
    }

    private void ensureAdminUser(Long id, String username) {
        SysUser user = sysUserMapper.selectById(id);
        if (user == null) {
            user = new SysUser();
            user.setId(id);
            user.setUsername(username);
            user.setPassword("password");
            user.setRealName("Test Admin");
            user.setRole("管理者");
            user.setStatus(1);
            sysUserMapper.insert(user);
        } else {
            user.setRole("管理者");
            sysUserMapper.updateById(user);
        }
    }

    private Long insertNotification(String dedupeKey) {
        Notification n = new Notification();
        n.setType("CONTRACT_END");
        n.setMenuKey("contract");
        n.setTitle("title");
        n.setMessage("message");
        n.setDedupeKey(dedupeKey);
        n.setCreatedAt(LocalDateTime.now());
        notificationMapper.insert(n);
        return n.getId();
    }

    @Test
    void markAllReadForUser_未読を一括既読化し既読済みは重複挿入しない() {
        Long n1 = insertNotification("k1");
        insertNotification("k2");

        // n1は事前に既読化済み（この状態でも重複INSERTでエラーにならないこと）
        NotificationRead pre = new NotificationRead();
        pre.setNotificationId(n1);
        pre.setUserId(1L);
        pre.setReadAt(LocalDateTime.now());
        notificationReadMapper.insert(pre);

        assertEquals(1L, notificationMapper.countUnread(1L));

        int inserted = notificationMapper.markAllReadForUser(1L);

        assertEquals(1, inserted, "未読だったn2のみが新規に既読化される");
        assertEquals(0L, notificationMapper.countUnread(1L));
    }

    @Test
    void markAllReadForUser_他ユーザーの未読件数には影響しない() {
        insertNotification("k3");

        notificationMapper.markAllReadForUser(1L);

        assertEquals(1L, notificationMapper.countUnread(2L), "ユーザー2はまだ未読のまま");
    }

    /** ENT-AUTH-E B13: 口座の安全の本人宛は、menu の無い role にも出る。他人宛と、宛先の無いもの・他の種類は出ない。 */
    @Test
    void 口座の安全の本人宛はmenuの無いroleにも一覧と件数に出て既読にできる() {
        SysUser user = new SysUser();
        user.setUsername("notification_no_menu");
        user.setPassword("password");
        user.setRealName("menu の無い role");
        user.setRole("menuの無いrole");
        user.setStatus(1);
        sysUserMapper.insert(user);
        Long mine = insertAccountSecurity("as1", user.getId(), "ACCOUNT_SECURITY");
        insertAccountSecurity("as2", 1L, "ACCOUNT_SECURITY");
        insertAccountSecurity("as3", null, "ACCOUNT_SECURITY");
        insertAccountSecurity("as4", user.getId(), "CONTRACT_END");
        String tenant = notificationMapper.selectById(mine).getTenantId();

        assertEquals(1L, notificationMapper.countUnread(user.getId()));
        assertEquals(1L, notificationMapper.countUnreadByTenant(tenant, user.getId()));
        assertEquals(1L, notificationMapper.countUnreadScopedByTenant(tenant, user.getId(), false, java.util.List.of()));
        assertEquals(java.util.List.of(mine), notificationMapper.selectPageForUserScopedByTenant(tenant, user.getId(), null, true,
                10, 0, false, java.util.List.of()).stream().map(com.ses.dto.notification.NotificationDto::getId).toList());
        assertEquals(1L, notificationMapper.countVisibleByTenant(tenant, mine, user.getId()));
        assertEquals(1, notificationMapper.markAllReadForUserByTenant(tenant, user.getId()));
        assertEquals(0L, notificationMapper.countUnread(user.getId()));
    }

    /** #318: SELECT n.* のcreated_atがDTOのcreatedAtへ入る（date整形の前提）。 */
    @Test
    void 通知一覧のDTOにcreated_atが入る() {
        Notification n = new Notification();
        n.setType("CONTRACT_END");
        n.setMenuKey("contract");
        n.setTitle("title");
        n.setMessage("message");
        n.setDedupeKey("date-318");
        n.setCreatedAt(LocalDateTime.of(2026, 12, 13, 1, 23, 45));
        notificationMapper.insert(n);

        var rows = notificationMapper.selectPageForUser(1L, null, null, 10, 0);
        var row = rows.stream().filter(r -> n.getId().equals(r.getId())).findFirst().orElseThrow();
        assertEquals(LocalDateTime.of(2026, 12, 13, 1, 23, 45), row.getCreatedAt());
    }

    /** #540: 通知種別の分類（category:*）で、複数の種別をまとめて絞り込める。個別種別は従来どおり完全一致。 */
    @Test
    void 通知種別の分類で承認やセキュリティの通知を絞り込める() {
        Long requested = insertAccountSecurity("cat-1", 1L, "APPROVAL_REQUESTED");
        Long gap = insertAccountSecurity("cat-2", 1L, "APPROVAL_CONFIG_GAP");
        Long lookalike = insertAccountSecurity("cat-3", 1L, "APPROVALXREQUESTED");
        Long security = insertAccountSecurity("cat-4", 1L, "ACCOUNT_SECURITY");
        Long fileScan = insertAccountSecurity("cat-5", 1L, "FILE_RESCAN");
        Long contract = insertAccountSecurity("cat-6", 1L, "CONTRACT_END");
        Long dsarDue = insertAccountSecurity("cat-7", 1L, "PRIVACY_DSAR_DUE");
        Long dsarClosed = insertAccountSecurity("cat-8", 1L, "PRIVACY_DSAR_CLOSED_PENDING");
        String tenant = notificationMapper.selectById(requested).getTenantId();
        java.util.Set<Long> mine = java.util.Set.of(requested, gap, lookalike, security, fileScan, contract,
                dsarDue, dsarClosed);

        java.util.function.Function<String, java.util.Set<Long>> ids = type -> notificationMapper
                .selectPageForUserByTenant(tenant, 1L, type, null, 100, 0).stream()
                .map(com.ses.dto.notification.NotificationDto::getId).filter(mine::contains)
                .collect(java.util.stream.Collectors.toSet());

        assertEquals(java.util.Set.of(requested, gap), ids.apply("category:approval"),
                "APPROVAL_ の前方一致。_ はワイルドカードとして扱わない");
        assertEquals(java.util.Set.of(security, fileScan, dsarDue, dsarClosed), ids.apply("category:security"),
                "DSAR の期限・完了待ち通知もセキュリティ分類に含める");
        assertEquals(java.util.Set.of(contract), ids.apply("CONTRACT_END"));
        assertEquals(java.util.Set.of(), ids.apply("category:unknown"), "未知の分類は何にも一致しない");
        assertEquals(notificationMapper.selectPageForUserByTenant(tenant, 1L, "category:approval", null, 100, 0).size(),
                notificationMapper.countPageForUserByTenant(tenant, 1L, "category:approval", null));
        assertEquals(java.util.Set.of(requested, gap), notificationMapper
                .selectPageForUserScopedByTenant(tenant, 1L, "category:approval", null, 100, 0, true, java.util.List.of())
                .stream().map(com.ses.dto.notification.NotificationDto::getId).filter(mine::contains)
                .collect(java.util.stream.Collectors.toSet()));
    }

    /**
     * #1225: 本人宛に作られる種類は、menuを持たないroleでも本人には一覧・件数・既読で出る。
     * 他人宛・宛先なし・本人向け別通知がある却下（APPROVAL_REJECTED）は従来どおり隠れる。
     */
    @Test
    void 本人宛の承認結果等はmenuの無いroleにも出て他人宛は出ない() {
        SysUser user = new SysUser();
        user.setUsername("notification_self_types");
        user.setPassword("password");
        user.setRealName("menu の無い role");
        user.setRole("menuの無いrole");
        user.setStatus(1);
        sysUserMapper.insert(user);
        java.util.List<Long> mine = new java.util.ArrayList<>();
        for (String type : java.util.List.of("APPROVAL_APPROVED", "APPROVAL_STEP_APPROVED",
                "APPROVAL_CONFLICT", "OVERTIME_COMPLIANCE", "CERTIFICATION_EXPIRY",
                "CERTIFICATION_REINSTATEMENT", "TASK_ASSIGNED", "TASK_DUE_CHANGED",
                "TASK_DUE_SOON", "TASK_OVERDUE", "CASE_BLOCKED", "CASE_COMPLETED",
                "DUAL_CONFIRMATION_PENDING", "DUAL_CONFIRMATION_CONFIRMED",
                "DUAL_CONFIRMATION_REJECTED", "FILE_RESCAN", "HEALTH_GROUP_CHANGED")) {
            mine.add(insertSelfNotification("self-" + type, user.getId(), type, "approval"));
        }
        insertSelfNotification("self-other", 1L, "APPROVAL_APPROVED", "approval");
        insertSelfNotification("self-broadcast", null, "APPROVAL_APPROVED", "approval");
        insertSelfNotification("self-rejected", user.getId(), "APPROVAL_REJECTED", "approval");
        String tenant = notificationMapper.selectById(mine.get(0)).getTenantId();

        assertEquals((long) mine.size(), notificationMapper.countUnread(user.getId()));
        assertEquals((long) mine.size(), notificationMapper.countUnreadByTenant(tenant, user.getId()));
        assertEquals(new java.util.HashSet<>(mine),
                new java.util.HashSet<>(notificationMapper
                        .selectPageForUserByTenant(tenant, user.getId(), null, true, 100, 0)
                        .stream().map(com.ses.dto.notification.NotificationDto::getId).toList()));
        assertEquals(1L, notificationMapper.countVisibleByTenant(tenant, mine.get(0), user.getId()));
        assertEquals(mine.size(), notificationMapper.markAllReadForUserByTenant(tenant, user.getId()));
        assertEquals(0L, notificationMapper.countUnread(user.getId()));
    }

    /**
     * #1283 review 中1: 要員ロール（sys_user.role='要員'。V1/V32 の ENUM 実値）本人あての
     * 健康・面談・1on1 通知は、対応 menu（health-worker / interview / oneOnOneManagement）を
     * 持たなくても一覧・未読数・既読に出る。他人宛・宛先なしは従来どおり隠れる。
     */
    @Test
    void 要員本人あての健康面談1on1通知は一覧と未読数に出る() {
        SysUser user = new SysUser();
        user.setUsername("notification_engineer_role");
        user.setPassword("password");
        user.setRealName("要員ロール本人");
        user.setRole("要員");
        user.setStatus(1);
        sysUserMapper.insert(user);
        java.util.Map<String, String> menuByType = java.util.Map.of(
                "HEALTH_NOTICE", "health-worker",
                "INTERVIEW_CONFIRMED", "interview",
                "INTERVIEW_CHANGED", "interview",
                "INTERVIEW_CANCELLED", "interview",
                "INTERVIEW_REMINDER", "interview",
                "ONE_ON_ONE_REQUESTED", "oneOnOneManagement",
                "ONE_ON_ONE_SCHEDULED", "oneOnOneManagement",
                "ONE_ON_ONE_CANCELLED", "oneOnOneManagement");
        java.util.List<Long> mine = new java.util.ArrayList<>();
        menuByType.forEach((type, menuKey) ->
                mine.add(insertSelfNotification("engineer-" + type, user.getId(), type, menuKey)));
        insertSelfNotification("engineer-other", 1L, "HEALTH_NOTICE", "health-worker");
        insertSelfNotification("engineer-broadcast", null, "INTERVIEW_REMINDER", "interview");
        String tenant = notificationMapper.selectById(mine.get(0)).getTenantId();

        assertEquals((long) mine.size(), notificationMapper.countUnread(user.getId()));
        assertEquals((long) mine.size(), notificationMapper.countUnreadByTenant(tenant, user.getId()));
        assertEquals((long) mine.size(),
                notificationMapper.countUnreadScopedByTenant(tenant, user.getId(), false, java.util.List.of()));
        assertEquals(new java.util.HashSet<>(mine),
                new java.util.HashSet<>(notificationMapper
                        .selectPageForUserByTenant(tenant, user.getId(), null, true, 100, 0)
                        .stream().map(com.ses.dto.notification.NotificationDto::getId).toList()));
        for (Long id : mine) {
            assertEquals(1L, notificationMapper.countVisibleByTenant(tenant, id, user.getId()));
            assertEquals(1L, notificationMapper.countVisible(id, user.getId()));
        }
        assertEquals(mine.size(), notificationMapper.markAllReadForUserByTenant(tenant, user.getId()));
        assertEquals(0L, notificationMapper.countUnread(user.getId()));
    }

    /**
     * #1248: 保持期間を過ぎた既読だけを消す。未読・口座の安全・直近の既読・
     * 見えるはずの利用者に未読が残る全員宛は消さない（fail-safe）。
     */
    @Test
    void 古い既読だけを消し未読と口座の安全と全員宛の未読残りは消さない() {
        String tenant = "purge-1248";
        SysUser adminA = insertPurgeUser("purge_admin_a", tenant);
        SysUser adminB = insertPurgeUser("purge_admin_b", tenant);
        LocalDateTime old = LocalDateTime.now().minusDays(200);
        LocalDateTime cutoff = LocalDateTime.now().minusDays(180);

        Long selfRead = insertPurgeNotification("purge-self-read", tenant, "CONTRACT_END",
                adminA.getId(), old);
        markPurgeRead(selfRead, adminA.getId());
        Long selfUnread = insertPurgeNotification("purge-self-unread", tenant, "CONTRACT_END",
                adminA.getId(), old);
        Long securityRead = insertPurgeNotification("purge-security", tenant, "ACCOUNT_SECURITY",
                adminA.getId(), old);
        markPurgeRead(securityRead, adminA.getId());
        Long recentRead = insertPurgeNotification("purge-recent", tenant, "CONTRACT_END",
                adminA.getId(), LocalDateTime.now());
        markPurgeRead(recentRead, adminA.getId());
        Long broadcast = insertPurgeNotification("purge-broadcast", tenant, "CONTRACT_END",
                null, old);
        markPurgeRead(broadcast, adminA.getId());

        notificationMapper.purgeReadOlderThan(cutoff, 1000);

        assertNull(notificationMapper.selectById(selfRead), "古い既読の本人宛は消える");
        assertEquals(selfUnread, notificationMapper.selectById(selfUnread).getId(), "未読は消えない");
        assertEquals(securityRead, notificationMapper.selectById(securityRead).getId(),
                "口座の安全は既読でも消えない");
        assertEquals(recentRead, notificationMapper.selectById(recentRead).getId(),
                "保持期間内の既読は消えない");
        assertEquals(broadcast, notificationMapper.selectById(broadcast).getId(),
                "見えるはずの利用者に未読が残る全員宛は消えない");

        markPurgeRead(broadcast, adminB.getId());
        notificationMapper.purgeReadOlderThan(cutoff, 1000);
        assertNull(notificationMapper.selectById(broadcast),
                "全員既読になった古い全員宛は消える");
    }

    private SysUser insertPurgeUser(String username, String tenant) {
        SysUser user = new SysUser();
        user.setTenantId(tenant);
        user.setUsername(username);
        user.setPassword("password");
        user.setRealName(username);
        user.setRole("管理者");
        user.setStatus(1);
        sysUserMapper.insert(user);
        return user;
    }

    private Long insertPurgeNotification(String dedupeKey, String tenant, String type,
                                         Long recipientUserId, LocalDateTime createdAt) {
        Notification n = new Notification();
        n.setTenantId(tenant);
        n.setType(type);
        n.setRecipientUserId(recipientUserId);
        n.setMenuKey("contract");
        n.setTitle("title");
        n.setMessage("message");
        n.setDedupeKey(dedupeKey);
        n.setCreatedAt(createdAt);
        notificationMapper.insert(n);
        return n.getId();
    }

    private void markPurgeRead(Long notificationId, Long userId) {
        NotificationRead read = new NotificationRead();
        read.setNotificationId(notificationId);
        read.setUserId(userId);
        read.setReadAt(LocalDateTime.now());
        notificationReadMapper.insert(read);
    }

    private Long insertSelfNotification(String dedupeKey, Long recipientUserId, String type,
                                        String menuKey) {
        Notification n = new Notification();
        n.setType(type);
        n.setRecipientUserId(recipientUserId);
        n.setMenuKey(menuKey);
        n.setTitle("title");
        n.setMessage("message");
        n.setDedupeKey(dedupeKey);
        n.setCreatedAt(LocalDateTime.now());
        notificationMapper.insert(n);
        return n.getId();
    }

    private Long insertAccountSecurity(String dedupeKey, Long recipientUserId, String type) {
        Notification n = new Notification();
        n.setType(type);
        n.setRecipientUserId(recipientUserId);
        n.setTitle("title");
        n.setMessage("message");
        n.setDedupeKey(dedupeKey);
        n.setCreatedAt(LocalDateTime.now());
        notificationMapper.insert(n);
        return n.getId();
    }
}
