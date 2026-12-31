package com.ses.changerequest;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.ApprovalRoute;
import com.ses.entity.ApprovalRouteStep;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.EngineerChangeRequest;
import com.ses.entity.EngineerSkill;
import com.ses.entity.Notification;
import com.ses.entity.SkillTag;
import com.ses.entity.SysUser;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.ApprovalRouteMapper;
import com.ses.mapper.ApprovalRouteStepMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerChangeRequestMapper;
import com.ses.mapper.EngineerSkillMapper;
import com.ses.mapper.NotificationMapper;
import com.ses.mapper.SkillTagMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.changerequest.EngineerChangeRequestService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 変更申請（T089 A1）統合テスト。実approval engine・routeを経て
 * 下書き→申請→承認→反映の一気通貫、承認前master不変、競合→再申請、二重反映なし、
 * scope（本人A/本人B）、skill差し替え、原価/commission非公開を検証する（design §6.3 / R1.1〜R1.4, R5）。
 */
@SpringBootTest
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Transactional
class EngineerChangeRequestFlowIntegrationTest {

    private static final long LEGAL_ENTITY_ID = 1L;
    private static final String ORGANIZATION_CODE = "CR-FLOW-TEST";
    private Long organizationId;

    @BeforeEach
    void bindDefaultTenant() {
        AccountingTenantContextHolder.setTenantId("default");
        organizationId = ensureOrganizationFixture();
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    @Autowired
    private EngineerChangeRequestService changeRequestService;
    @Autowired
    private ApprovalEngineService approvalEngineService;
    @Autowired
    private EngineerChangeRequestMapper changeRequestMapper;
    @Autowired
    private ApprovalRequestMapper approvalRequestMapper;
    @Autowired
    private ApprovalRouteMapper approvalRouteMapper;
    @Autowired
    private ApprovalRouteStepMapper approvalRouteStepMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private EngineerMapper engineerMapper;
    @Autowired
    private EngineerAccountLinkMapper engineerAccountLinkMapper;
    @Autowired
    private EngineerSkillMapper engineerSkillMapper;
    @Autowired
    private com.ses.service.DocumentService documentService;
    @Autowired
    private com.ses.mapper.EngineerCareerMapper engineerCareerMapper;
    @Autowired
    private SkillTagMapper skillTagMapper;
    @Autowired
    private NotificationMapper notificationMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void 職務経歴変更申請でfingerprint競合時に再申請できる() {
        long applicant = insertUser();
        long approver = insertUser();
        long engineerId = createEngineer();
        link(engineerId, applicant);
        insertRoute("career.change", List.of(List.of(approver)));
        authenticate(applicant, "要員");

        // 経歴Aを追加
        com.ses.entity.EngineerCareer career = new com.ses.entity.EngineerCareer();
        career.setEngineerId(engineerId);
        career.setProjectName("旧案件");
        career.setRole("SE");
        career.setPeriodFrom(LocalDate.of(2023, 1, 1));
        career.setPeriodTo(LocalDate.of(2023, 12, 31));
        engineerCareerMapper.insert(career);

        // 下書き作成
        EngineerChangeRequestService.ChangeRequestDto draft = changeRequestService.createDraft(engineerId,
                "career.change", Map.of("careers", List.of(
                        Map.of("projectName", "新案件", "role", "PM",
                                "periodFrom", "2024-01-01", "periodTo", "2024-06-30")
                )));
        EngineerChangeRequestService.ChangeRequestDto submitted = changeRequestService.submit(engineerId, draft.id());

        // 申請中に直接経歴が変更されてfingerprintが変わったと仮定（別更新）
        career.setProjectName("更新された旧案件");
        engineerCareerMapper.updateById(career);

        // 承認実行 -> 競合検知（ApprovalRequest.status が CONFLICT になる）
        authenticate(approver, "HR");
        approvalEngineService.approve(submitted.approvalRequestId(), approver, "OK");

        ApprovalRequest ar = approvalRequestMapper.selectById(submitted.approvalRequestId());
        assertEquals("conflict", ar.getStatus());

        // 再申請 -> 承認 -> 反映
        authenticate(applicant, "要員");
        EngineerChangeRequestService.ChangeRequestDto resubmitted = changeRequestService.resubmit(engineerId, draft.id());
        assertEquals("申請中", resubmitted.status());

        authenticate(approver, "HR");
        approvalEngineService.approve(resubmitted.approvalRequestId(), approver, "OK");

        authenticate(applicant, "要員");
        EngineerChangeRequestService.ChangeRequestDto approved = changeRequestService.detailOwn(engineerId, draft.id());
        assertEquals("反映済", approved.status());
    }

    @Test
    void 他要員や未所有の文書添付を指定すると404になる() {
        long applicantA = insertUser();
        long engineerIdA = createEngineer();
        link(engineerIdA, applicantA);

        long applicantB = insertUser();
        long engineerIdB = createEngineer();
        link(engineerIdB, applicantB);

        // 要員Bが文書を作成
        authenticate(applicantB, "要員");
        com.ses.dto.document.DocumentRegisterRequest req = com.ses.dto.document.DocumentRegisterRequest.builder()
                .documentType("CHANGE_REQUEST_ATTACHMENT")
                .title("docB.pdf")
                .originalName("docB.pdf")
                .contentType("application/pdf")
                .sourceType("UPLOADED")
                .direction("INCOMING")
                .counterpartyType("INTERNAL")
                .transactionDate(LocalDate.now())
                .businessKey("doc-b-" + System.nanoTime())
                .versionDiscriminator("v1")
                .build();
        com.ses.entity.Document docB = documentService.registerReceived(req,
                new java.io.ByteArrayInputStream("content".getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        // 要員Aが要員Bの文書IDを指定して申請作成 -> 404
        authenticate(applicantA, "要員");
        BusinessException ex = assertThrows(BusinessException.class, () ->
                changeRequestService.createDraft(engineerIdA, "profile.change",
                        Map.of("nearestStation", "新駅"), "理由", docB.getId()));
        assertEquals(404, ex.getCode());
    }

    @Test
    void 電話番号変更申請が承認後に反映される() {
        long applicant = insertUser();
        long approver = insertUser();
        long engineerId = createEngineer();
        link(engineerId, applicant);
        insertRoute("profile.change", List.of(List.of(approver)));
        authenticate(applicant, "要員");

        EngineerChangeRequestService.ChangeRequestDto draft = changeRequestService.createDraft(engineerId,
                "profile.change", Map.of("phone", "090-1234-5678"));
        EngineerChangeRequestService.ChangeRequestDto submitted = changeRequestService.submit(engineerId, draft.id());

        authenticate(approver, "HR");
        approvalEngineService.approve(submitted.approvalRequestId(), approver, "OK");

        Engineer updatedEngineer = engineerMapper.selectById(engineerId);
        assertEquals("090-1234-5678", updatedEngineer.getPhone());

        // 本人profile GETでも反映されていること（R1-P1-02）
        authenticate(applicant, "要員");
        var myProfile = changeRequestService.myProfile(engineerId);
        assertEquals("090-1234-5678", myProfile.phone());
    }

    @Test
    void email変更申請後に管理者がSysUserのemailを直接変更すると承認時conflictになる() {
        long applicant = insertUser();
        long approver = insertUser();
        long engineerId = createEngineer();
        link(engineerId, applicant);
        insertRoute("profile.change", List.of(List.of(approver)));
        authenticate(applicant, "要員");

        EngineerChangeRequestService.ChangeRequestDto draft = changeRequestService.createDraft(engineerId,
                "profile.change", Map.of("email", "new-email@example.com"));
        EngineerChangeRequestService.ChangeRequestDto submitted = changeRequestService.submit(engineerId, draft.id());

        // 承認前に管理者がSysUserのemailを直接更新
        authenticate(approver, "HR");
        sysUserMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<com.ses.entity.SysUser>()
                .eq("id", applicant)
                .set("email", "concurrent-admin-changed@example.com"));

        // 承認試行 -> conflictになる（R1-P1-03）
        approvalEngineService.approve(submitted.approvalRequestId(), approver, "OK");
        com.ses.entity.ApprovalRequest ar = approvalRequestMapper.selectById(submitted.approvalRequestId());
        assertEquals("conflict", ar.getStatus());

        // 再申請可能
        authenticate(applicant, "要員");
        EngineerChangeRequestService.ChangeRequestDto resubmitted = changeRequestService.resubmit(engineerId, draft.id());
        assertEquals("申請中", resubmitted.status());
    }

    @Test
    void スキルマスタ選択肢が取得できる() {
        long applicant = insertUser();
        long engineerId = createEngineer();
        link(engineerId, applicant);
        authenticate(applicant, "要員");

        insertSkillTag();
        List<EngineerChangeRequestService.SkillOptionDto> options = changeRequestService.listSkillOptions();
        assertNotNull(options);
        assertTrue(options.size() > 0);
    }

    static final java.util.concurrent.atomic.AtomicInteger ROUTE_SEQ =
            new java.util.concurrent.atomic.AtomicInteger(2000);

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void プロフィール変更が承認後に1回だけ反映され承認前はmaster不変() {
        long applicant = insertUser();
        long approver = insertUser();
        long engineerId = createEngineer();
        link(engineerId, applicant);
        insertRoute("profile.change", List.of(List.of(approver)));
        authenticate(applicant, "要員");

        EngineerChangeRequestService.ChangeRequestDto draft = changeRequestService.createDraft(engineerId,
                "profile.change", Map.of("nearestStation", "新駅", "experienceYears", 8));
        assertEquals("下書き", draft.status());

        // allowlist外のfieldは拒否される（design §6.3）
        assertThrows(BusinessException.class, () -> changeRequestService.createDraft(engineerId,
                "profile.change", Map.of("costPrice", 999999)));

        // 承認前はmaster不変（R5）
        assertEquals("旧駅", engineerMapper.selectById(engineerId).getNearestStation());

        EngineerChangeRequestService.ChangeRequestDto applied = changeRequestService.submit(engineerId, draft.id());
        assertEquals("申請中", applied.status());
        assertNotNull(applied.approvalRequestId());

        authenticate(approver, "HR");
        approvalEngineService.approve(applied.approvalRequestId(), approver, "OK");

        EngineerChangeRequest after = changeRequestMapper.selectById(draft.id());
        assertEquals("反映済", after.getStatus());
        assertNotNull(after.getAppliedAt());
        Engineer master = engineerMapper.selectById(engineerId);
        assertEquals("新駅", master.getNearestStation());
        assertEquals(8, master.getExperienceYears());

        // 反映通知（本人向け。dedupeKeyは#u{userId}付与）
        assertEquals(1, countNotification(applicant, "CHANGE_REQUEST_APPLIED",
                "change-request-applied:" + draft.id()));

        // 二重反映なし（再approveはengineが拒否し、masterも不変のまま）
        int versionAtApproved = changeRequestMapper.selectById(draft.id()).getVersion();
        assertThrows(BusinessException.class, () -> approvalEngineService.approve(
                applied.approvalRequestId(), approver, "再承認"));
        assertEquals("反映済", changeRequestMapper.selectById(draft.id()).getStatus());
        assertEquals(versionAtApproved, changeRequestMapper.selectById(draft.id()).getVersion());
        assertEquals("新駅", engineerMapper.selectById(engineerId).getNearestStation());
    }

    @Test
    void master同時更新は競合になり再申請で反映される() {
        long applicant = insertUser();
        long approver = insertUser();
        long engineerId = createEngineer();
        link(engineerId, applicant);
        insertRoute("profile.change", List.of(List.of(approver)));
        authenticate(applicant, "要員");

        EngineerChangeRequestService.ChangeRequestDto draft = changeRequestService.createDraft(engineerId,
                "profile.change", Map.of("nearestStation", "変更駅"));
        EngineerChangeRequestService.ChangeRequestDto applied = changeRequestService.submit(engineerId, draft.id());

        // 申請後に他者（管理操作）が申請対象項目（nearestStation）自体を同時更新。
        // 対象外項目だけの更新ではconflictにしない（#1152追加コメント: 判定は申請対象項目単位）。
        Engineer current = engineerMapper.selectById(engineerId);
        current.setNearestStation("管理者が変更した駅");
        engineerMapper.updateById(current);

        authenticate(approver, "HR");
        approvalEngineService.approve(applied.approvalRequestId(), approver, "承認");
        ApprovalRequest approval = approvalRequestMapper.selectById(applied.approvalRequestId());
        assertEquals("conflict", approval.getStatus());
        assertEquals("申請中", changeRequestMapper.selectById(draft.id()).getStatus());
        assertEquals("管理者が変更した駅", engineerMapper.selectById(engineerId).getNearestStation());

        // 再申請（engineが最新fingerprintで再snapshot）→ 承認 → 反映
        authenticate(applicant, "要員");
        changeRequestService.resubmit(engineerId, draft.id());
        authenticate(approver, "HR");
        approvalEngineService.approve(applied.approvalRequestId(), approver, "再承認");
        assertEquals("反映済", changeRequestMapper.selectById(draft.id()).getStatus());
        assertEquals("変更駅", engineerMapper.selectById(engineerId).getNearestStation());
    }

    @Test
    void 本人Aの申請を本人Bは参照できない() {
        long userA = insertUser();
        long userB = insertUser();
        long engineerA = createEngineer();
        long engineerB = createEngineer();
        link(engineerA, userA);
        link(engineerB, userB);
        authenticate(userA, "要員");
        EngineerChangeRequestService.ChangeRequestDto draft = changeRequestService.createDraft(engineerA,
                "profile.change", Map.of("nearestStation", "A駅"));

        authenticate(userB, "要員");
        assertThrows(BusinessException.class, () -> changeRequestService.detailOwn(engineerB, draft.id()));
        assertThrows(BusinessException.class, () -> changeRequestService.submit(engineerB, draft.id()));
    }

    @Test
    void スキル変更申請が承認後に差し替えられる() {
        long applicant = insertUser();
        long approver = insertUser();
        long engineerId = createEngineer();
        link(engineerId, applicant);
        insertRoute("skill.change", List.of(List.of(approver)));

        long tagId = insertSkillTag();
        EngineerSkill skill = new EngineerSkill();
        skill.setEngineerId(engineerId);
        skill.setSkillId(tagId);
        skill.setProficiency("初級");
        skill.setExperienceYears(1);
        engineerSkillMapper.insert(skill);

        authenticate(applicant, "要員");
        EngineerChangeRequestService.ChangeRequestDto draft = changeRequestService.createDraft(engineerId,
                "skill.change", Map.of("skills", List.of(
                        Map.of("skillId", tagId, "proficiency", "上級", "experienceYears", 4))));
        // #736: 差分はskillId入りの生JSONでなく、スキル名入りの変更前/後で出る。
        String skillName = skillTagMapper.selectById(tagId).getSkillName();
        assertTrue(draft.diffJson().contains(skillName + " / 初級 / 1年"), draft.diffJson());
        assertTrue(draft.diffJson().contains(skillName + " / 上級 / 4年"), draft.diffJson());
        assertTrue(!draft.diffJson().contains("skillId"), draft.diffJson());
        EngineerChangeRequestService.ChangeRequestDto applied = changeRequestService.submit(engineerId, draft.id());
        String approvalDiff = approvalRequestMapper.selectById(applied.approvalRequestId()).getDiffJson();
        assertTrue(approvalDiff.contains(skillName + " / 初級 / 1年"), approvalDiff);
        assertTrue(approvalDiff.contains(skillName + " / 上級 / 4年"), approvalDiff);
        assertTrue(!approvalDiff.contains("skillId"), approvalDiff);

        authenticate(approver, "HR");
        approvalEngineService.approve(applied.approvalRequestId(), approver, "OK");

        EngineerSkill after = engineerSkillMapper.selectOne(new LambdaQueryWrapper<EngineerSkill>()
                .eq(EngineerSkill::getEngineerId, engineerId).eq(EngineerSkill::getSkillId, tagId));
        assertNotNull(after);
        assertEquals("上級", after.getProficiency());
        assertEquals(4, after.getExperienceYears());
        assertEquals("反映済", changeRequestMapper.selectById(draft.id()).getStatus());
    }

    @Test
    void 本人プロフィールレスポンスに原価commissionが含まれない() {
        long applicant = insertUser();
        long engineerId = createEngineer();
        link(engineerId, applicant);
        authenticate(applicant, "要員");

        EngineerChangeRequestService.MyProfileView view =
                changeRequestService.myProfile(engineerId);

        // 本人レスポンス（MyProfileView / PublicContract）の構造に内部原価・コミッション等の非公開項目が無いことを固定する
        java.util.List<String> profileFields = java.util.Arrays.stream(
                        EngineerChangeRequestService.MyProfileView.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList();
        java.util.List<String> contractFields = java.util.Arrays.stream(
                        EngineerChangeRequestService.PublicContract.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList();
        assertTrue(profileFields.stream().noneMatch(f -> f.toLowerCase().contains("cost")
                        || f.toLowerCase().contains("costcenter")
                        || f.toLowerCase().contains("commission")
                        || f.toLowerCase().contains("selling")
                        || f.toLowerCase().contains("bprate")),
                "本人profileレスポンスに内部原価/原価部門/commission/売価が含まれている: " + profileFields);
        // expectedUnitPrice は要員の希望単価として本人が申請・閲覧可能であることを確認
        assertTrue(profileFields.contains("expectedUnitPrice"),
                "本人profileレスポンスに要員希望単価(expectedUnitPrice)が含まれていない: " + profileFields);
        assertTrue(contractFields.stream().noneMatch(f -> f.toLowerCase().contains("cost")
                        || f.toLowerCase().contains("commission")
                        || f.toLowerCase().contains("selling")
                        || f.toLowerCase().contains("price")
                        || f.toLowerCase().contains("amount")
                        || f.toLowerCase().contains("billing")),
                "契約の公開条件に金銭項目が含まれている: " + contractFields);
        assertNotNull(view);
    }

    @Test
    void 終了した変更申請は導出状態で表示され申請中絞り込みと件数から外れる() {
        // #1707: 保存状態は「申請中」のままでも、差戻し・却下・競合・取下げ・承認済（未反映）は
        // 承認状態から導出して表示・絞り込み・承認待ち件数へ反映する（既存行もmigrationなしで直る）。
        long admin = insertUser();
        long engineerId = createEngineer();
        String engineerName = engineerMapper.selectById(engineerId).getFullName();
        java.util.Map<String, Long> changeIdByApprovalStatus = new java.util.HashMap<>();
        for (String approvalStatus : List.of("returned", "rejected", "conflict", "withdrawn", "approved", "in_review")) {
            ApprovalRequest approval = ApprovalRequest.builder()
                    .tenantId("default")
                    .requestNo("AR1707-" + approvalStatus + "-" + (System.nanoTime() % 100_000_000L))
                    .requestType("profile.change")
                    .targetType("CHANGE_REQUEST")
                    .targetId(engineerId)
                    .targetVersion(0L)
                    .applicantId(admin)
                    .routeSnapshotJson("[]")
                    .status(approvalStatus)
                    .payloadJson("{}")
                    .build();
            approvalRequestMapper.insert(approval);
            EngineerChangeRequest change = EngineerChangeRequest.builder()
                    .engineerId(engineerId)
                    .requestType("profile.change")
                    .payloadJson("{}")
                    .diffJson("{}")
                    .status("申請中")
                    .approvalRequestId(approval.getId())
                    .build();
            changeRequestMapper.insert(change);
            changeIdByApprovalStatus.put(approvalStatus, change.getId());
        }
        // 保存状態が取下げ・反映済の行は導出で上書きされない。
        changeRequestMapper.insert(EngineerChangeRequest.builder()
                .engineerId(engineerId).requestType("profile.change")
                .payloadJson("{}").diffJson("{}").status("取下げ").build());
        changeRequestMapper.insert(EngineerChangeRequest.builder()
                .engineerId(engineerId).requestType("profile.change")
                .payloadJson("{}").diffJson("{}").status("反映済").build());
        // 他tenantの returned 承認に紐付く申請はサブクエリのtenant条件で除外される（#611）。
        ApprovalRequest otherTenantApproval = ApprovalRequest.builder()
                .tenantId("other-tenant-611")
                .requestNo("AR611-other-" + (System.nanoTime() % 100_000_000L))
                .requestType("profile.change")
                .targetType("CHANGE_REQUEST")
                .targetId(engineerId)
                .targetVersion(0L)
                .applicantId(admin)
                .routeSnapshotJson("[]")
                .status("returned")
                .payloadJson("{}")
                .build();
        approvalRequestMapper.insert(otherTenantApproval);
        changeRequestMapper.insert(EngineerChangeRequest.builder()
                .engineerId(engineerId)
                .requestType("profile.change")
                .payloadJson("{}")
                .diffJson("{}")
                .status("申請中")
                .approvalRequestId(otherTenantApproval.getId())
                .build());
        authenticate(admin, "管理者");
        // 状態列（DTO status）が導出状態になる。
        assertEquals("差戻し", changeRequestService.detailManagement(changeIdByApprovalStatus.get("returned")).status());
        assertEquals("却下", changeRequestService.detailManagement(changeIdByApprovalStatus.get("rejected")).status());
        assertEquals("競合", changeRequestService.detailManagement(changeIdByApprovalStatus.get("conflict")).status());
        assertEquals("取下げ", changeRequestService.detailManagement(changeIdByApprovalStatus.get("withdrawn")).status());
        var approvedDetail = changeRequestService.detailManagement(changeIdByApprovalStatus.get("approved"));
        assertEquals("承認済", approvedDetail.status());
        assertTrue(approvedDetail.unappliedApproved(), "承認済で未反映の行は未反映として出る");
        assertEquals("申請中", changeRequestService.detailManagement(changeIdByApprovalStatus.get("in_review")).status());
        // 絞り込みも導出状態で効く。
        var returned = changeRequestService.pageManagement(engineerName, null, "差戻し", 1, 10);
        assertEquals(1, returned.getTotal());
        assertEquals("差戻し", returned.getRecords().get(0).status());
        var rejected = changeRequestService.pageManagement(engineerName, null, "却下", 1, 10);
        assertEquals(1, rejected.getTotal());
        assertEquals("却下", rejected.getRecords().get(0).status());
        var conflict = changeRequestService.pageManagement(engineerName, null, "競合", 1, 10);
        assertEquals(1, conflict.getTotal());
        assertEquals("競合", conflict.getRecords().get(0).status());
        var withdrawn = changeRequestService.pageManagement(engineerName, null, "取下げ", 1, 10);
        assertEquals(2, withdrawn.getTotal(), "承認取下げ（導出）と保存状態取下げの両方が出る");
        assertTrue(withdrawn.getRecords().stream().allMatch(r -> "取下げ".equals(r.status())));
        var approved = changeRequestService.pageManagement(engineerName, null, "承認済", 1, 10);
        assertEquals(1, approved.getTotal(), "反映済は承認済絞り込みへ入らない");
        assertEquals("承認済", approved.getRecords().get(0).status());
        // 「申請中」は承認待ちだけ（in_review＋他tenant承認で導出できない行）。
        var applied = changeRequestService.pageManagement(engineerName, null, "申請中", 1, 10);
        assertEquals(2, applied.getTotal());
        assertTrue(applied.getRecords().stream().allMatch(r -> "申請中".equals(r.status())));
        var reflected = changeRequestService.pageManagement(engineerName, null, "反映済", 1, 10);
        assertEquals(1, reflected.getTotal());
        // 本人一覧も同じ導出・絞り込み。
        assertEquals(2, changeRequestService.pageOwn(engineerId, "申請中", 1, 10).getTotal());
        var ownRejected = changeRequestService.pageOwn(engineerId, "却下", 1, 10);
        assertEquals(1, ownRejected.getTotal());
        assertEquals("却下", ownRejected.getRecords().get(0).status());
        // 承認待ち件数は終了分（差戻し・却下・競合・取下げ）を数えない。承認済（未反映）は残る。
        assertEquals(3, changeRequestService.pendingChangeRequestCount(engineerId));
        assertEquals(3, changeRequestService.myProfile(engineerId).pendingChangeRequests());
    }

    @Test
    void スキル変更申請の詳細はスキル名を解決して返す() {
        // #612: payload/diff の skillId をスキル名へ解決する。文字列skillId（payload側）も対象。マスタに無いIDは名前を出さない。
        long admin = insertUser();
        long engineerId = createEngineer();
        long tagId = insertSkillTag();
        String skillName = skillTagMapper.selectById(tagId).getSkillName();
        EngineerChangeRequest change = EngineerChangeRequest.builder()
                .engineerId(engineerId)
                .requestType("skill.change")
                .payloadJson("{\"skills\":[{\"skillId\":\"" + tagId + "\",\"proficiency\":\"上級\"}]}")
                .diffJson("{\"skills\":[{\"skillId\":" + tagId + "},{\"skillId\":999999999}]}")
                .status("申請中")
                .build();
        changeRequestMapper.insert(change);
        authenticate(admin, "管理者");
        var detail = changeRequestService.detailManagement(change.getId());
        assertEquals(skillName, detail.skillNames().get(tagId));
        assertTrue(!detail.skillNames().containsKey(999999999L),
                "マスタに無いスキルIDの名前を出してはいけない: " + detail.skillNames());
    }


    // ===== #1692 職務経歴の4項目（担当工程・OS・DB・フレームワーク） =====

    private com.ses.entity.EngineerCareer insertCareerWithFourFields(long engineerId) {
        com.ses.entity.EngineerCareer career = new com.ses.entity.EngineerCareer();
        career.setEngineerId(engineerId);
        career.setProjectName("既存案件");
        career.setRole("SE");
        career.setPeriodFrom(LocalDate.of(2023, 1, 1));
        career.setPeriodTo(LocalDate.of(2023, 12, 31));
        career.setPhases("BASIC_DESIGN,DEVELOPMENT");
        career.setOs("Windows");
        career.setDb("MySQL");
        career.setFramework("Spring Boot");
        engineerCareerMapper.insert(career);
        return career;
    }

    private java.util.List<com.ses.entity.EngineerCareer> careersOf(long engineerId) {
        return engineerCareerMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.EngineerCareer>()
                        .eq(com.ses.entity.EngineerCareer::getEngineerId, engineerId)
                        .orderByAsc(com.ses.entity.EngineerCareer::getId));
    }

    @Test
    void 職務経歴申請に4項目を含めて承認しても残る() {
        long applicant = insertUser();
        long approver = insertUser();
        long engineerId = createEngineer();
        link(engineerId, applicant);
        insertRoute("career.change", List.of(List.of(approver)));
        insertCareerWithFourFields(engineerId);
        authenticate(applicant, "要員");

        Map<String, Object> career = new java.util.LinkedHashMap<>();
        career.put("projectName", "既存案件");
        career.put("role", "SE");
        career.put("periodFrom", "2023-01-01");
        career.put("periodTo", "2023-12-31");
        career.put("phases", "BASIC_DESIGN,DEVELOPMENT");
        career.put("os", "Windows");
        career.put("db", "MySQL");
        career.put("framework", "Spring Boot");
        EngineerChangeRequestService.ChangeRequestDto draft = changeRequestService.createDraft(engineerId,
                "career.change", Map.of("careers", List.of(career)));
        EngineerChangeRequestService.ChangeRequestDto submitted = changeRequestService.submit(engineerId, draft.id());

        authenticate(approver, "HR");
        approvalEngineService.approve(submitted.approvalRequestId(), approver, "OK");

        java.util.List<com.ses.entity.EngineerCareer> after = careersOf(engineerId);
        assertEquals(1, after.size());
        assertEquals("BASIC_DESIGN,DEVELOPMENT", after.get(0).getPhases());
        assertEquals("Windows", after.get(0).getOs());
        assertEquals("MySQL", after.get(0).getDb());
        assertEquals("Spring Boot", after.get(0).getFramework());
    }

    @Test
    void 申請後にHRが4項目を変えたら承認は競合になり経歴は変わらない() {
        long applicant = insertUser();
        long approver = insertUser();
        long engineerId = createEngineer();
        link(engineerId, applicant);
        insertRoute("career.change", List.of(List.of(approver)));
        com.ses.entity.EngineerCareer existing = insertCareerWithFourFields(engineerId);
        authenticate(applicant, "要員");

        Map<String, Object> career = new java.util.LinkedHashMap<>();
        career.put("projectName", "既存案件");
        career.put("role", "PM");
        career.put("periodFrom", "2023-01-01");
        career.put("periodTo", "2023-12-31");
        career.put("phases", "BASIC_DESIGN,DEVELOPMENT");
        career.put("os", "Windows");
        career.put("db", "MySQL");
        career.put("framework", "Spring Boot");
        EngineerChangeRequestService.ChangeRequestDto draft = changeRequestService.createDraft(engineerId,
                "career.change", Map.of("careers", List.of(career)));
        EngineerChangeRequestService.ChangeRequestDto submitted = changeRequestService.submit(engineerId, draft.id());

        // 申請後にHRがOSを直す。
        existing.setOs("macOS");
        engineerCareerMapper.updateById(existing);

        authenticate(approver, "HR");
        approvalEngineService.approve(submitted.approvalRequestId(), approver, "OK");

        ApprovalRequest ar = approvalRequestMapper.selectById(submitted.approvalRequestId());
        assertEquals("conflict", ar.getStatus());
        java.util.List<com.ses.entity.EngineerCareer> after = careersOf(engineerId);
        assertEquals(1, after.size());
        assertEquals("SE", after.get(0).getRole());
        assertEquals("macOS", after.get(0).getOs());
        assertEquals("BASIC_DESIGN,DEVELOPMENT", after.get(0).getPhases());
    }

    @Test
    void 四項目が無い旧形式の申請を承認しても現在値が消えない() {
        long applicant = insertUser();
        long approver = insertUser();
        long engineerId = createEngineer();
        link(engineerId, applicant);
        insertRoute("career.change", List.of(List.of(approver)));
        insertCareerWithFourFields(engineerId);
        authenticate(applicant, "要員");

        // 旧形式: phases/os/db/framework を含まない。
        EngineerChangeRequestService.ChangeRequestDto draft = changeRequestService.createDraft(engineerId,
                "career.change", Map.of("careers", List.of(
                        Map.of("projectName", "既存案件", "role", "PM",
                                "periodFrom", "2023-01-01", "periodTo", "2023-12-31"))));
        EngineerChangeRequestService.ChangeRequestDto submitted = changeRequestService.submit(engineerId, draft.id());

        authenticate(approver, "HR");
        approvalEngineService.approve(submitted.approvalRequestId(), approver, "OK");

        java.util.List<com.ses.entity.EngineerCareer> after = careersOf(engineerId);
        assertEquals(1, after.size());
        assertEquals("PM", after.get(0).getRole());
        assertEquals("BASIC_DESIGN,DEVELOPMENT", after.get(0).getPhases());
        assertEquals("Windows", after.get(0).getOs());
        assertEquals("MySQL", after.get(0).getDb());
        assertEquals("Spring Boot", after.get(0).getFramework());
    }

    // ----------------------------------------------------------------
    // ヘルパー
    // ----------------------------------------------------------------

    private long countNotification(Long userId, String type, String dedupeKeyBase) {
        return notificationMapper.selectCount(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getType, type)
                .eq(Notification::getDedupeKey, dedupeKeyBase + "#u" + userId)
                .eq(Notification::getRecipientUserId, userId));
    }

    long insertUser() {
        SysUser user = SysUser.builder()
                .tenantId("default")
                .username("cr-" + System.nanoTime())
                .password("x")
                .realName("変更申請テスト")
                .role("管理者")
                .status(1)
                .build();
        sysUserMapper.insert(user);
        jdbcTemplate.update("INSERT INTO t_user_organization "
                        + "(tenant_id, user_id, organization_id, primary_flag, valid_from, version, deleted_flag) "
                        + "VALUES ('default', ?, ?, 1, CURRENT_DATE, 0, 0)",
                user.getId(), organizationId);
        return user.getId();
    }

    private Long ensureOrganizationFixture() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM m_organization_unit "
                        + "WHERE legal_entity_id = ? AND code = ? AND deleted_flag = 0",
                Integer.class, LEGAL_ENTITY_ID, ORGANIZATION_CODE);
        if (count == null || count == 0) {
            jdbcTemplate.update("INSERT INTO m_organization_unit "
                            + "(tenant_id, legal_entity_id, code, name, type, valid_from, status, version, deleted_flag) "
                            + "VALUES (?, ?, ?, '変更申請フローテスト法人', '法人', "
                            + "DATE '2020-01-01', '有効', 0, 0)",
                    1L, LEGAL_ENTITY_ID, ORGANIZATION_CODE);
        }
        return jdbcTemplate.queryForObject(
                "SELECT id FROM m_organization_unit "
                        + "WHERE legal_entity_id = ? AND code = ? AND deleted_flag = 0",
                Long.class, LEGAL_ENTITY_ID, ORGANIZATION_CODE);
    }

    long createEngineer() {
        Engineer engineer = Engineer.builder()
                .tenantId("default")
                .legalEntityId(LEGAL_ENTITY_ID)
                .fullName("変更申請要員-" + System.nanoTime())
                .fullNameKana("ヘンコウ")
                .employmentType("正社員")
                .status("Bench")
                .nearestStation("旧駅")
                .build();
        engineerMapper.insert(engineer);
        return engineer.getId();
    }

    void link(Long engineerId, Long sysUserId) {
        // 共有H2には他classが残したlink行がありうるため、該当engineer/userの既存linkを先に削除する
        engineerAccountLinkMapper.delete(new LambdaQueryWrapper<EngineerAccountLink>()
                .eq(EngineerAccountLink::getEngineerId, engineerId));
        engineerAccountLinkMapper.delete(new LambdaQueryWrapper<EngineerAccountLink>()
                .eq(EngineerAccountLink::getSysUserId, sysUserId));
        EngineerAccountLink link = new EngineerAccountLink();
        link.setTenantId("default");
        link.setEngineerId(engineerId);
        link.setSysUserId(sysUserId);
        engineerAccountLinkMapper.insert(link);
    }

    long insertSkillTag() {
        // 共有H2には同名tagが残りうるため一意名で作成する
        com.ses.entity.SkillTag tag = new com.ses.entity.SkillTag();
        tag.setSkillName("Java-" + System.nanoTime());
        tag.setCategory("言語");
        skillTagMapper.insert(tag);
        return tag.getId();
    }

    void insertRoute(String requestType, List<List<Long>> steps) {
        // 共有H2に同typeのrouteが残っても最新が採用されるようversion_noを一意にする
        ApprovalRoute route = ApprovalRoute.builder()
                .tenantId(1L).requestType(requestType).organizationId(null)
                .minAmount(null).maxAmount(null)
                .versionNo(ROUTE_SEQ.incrementAndGet())
                .validFrom(LocalDate.now().minusDays(1)).activeFlag(1)
                .build();
        approvalRouteMapper.insert(route);
        for (int i = 0; i < steps.size(); i++) {
            int stepNo = i + 1;
            for (Long approverId : steps.get(i)) {
                ApprovalRouteStep step = ApprovalRouteStep.builder()
                        .routeId(route.getId()).stepNo(stepNo).parallelGroup(stepNo)
                        .approverType("USER").approverValue(String.valueOf(approverId))
                        .build();
                approvalRouteStepMapper.insert(step);
            }
        }
    }

    void authenticate(long userId, String role) {
        SysUser user = sysUserMapper.selectById(userId);
        user.setTenantId("default");
        user.setRole(role);
        LoginUser principal = new LoginUser(user,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)), "default");
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                principal, "n/a", principal.getAuthorities());
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}
