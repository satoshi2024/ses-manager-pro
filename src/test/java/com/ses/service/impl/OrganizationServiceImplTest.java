package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.OrganizationUnit;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountingHistory;
import com.ses.entity.SysUser;
import com.ses.entity.UserOrganization;
import com.ses.mapper.EngineerAccountingHistoryMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.service.OrganizationService;
import com.ses.service.ManagementBudgetService;
import com.ses.service.CostCenterService;
import com.ses.test.DisableDefaultLegalEntityTestFixture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 組織階層・所属期間のF1業務ルール検証。 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Sql("/sql/engineer-schema-h2.sql")
@DisableDefaultLegalEntityTestFixture
class OrganizationServiceImplTest {

    @Autowired
    private OrganizationService organizationService;

    @Autowired
    private ManagementBudgetService managementBudgetService;

    @Autowired
    private CostCenterService costCenterService;

    @Autowired
    private SysUserMapper sysUserMapper;

    @Autowired
    private UserOrganizationMapper userOrganizationMapper;

    @Autowired
    private EngineerMapper engineerMapper;

    @Autowired
    private EngineerAccountingHistoryMapper engineerAccountingHistoryMapper;

    @Autowired
    private com.ses.mapper.EngineerAccountLinkMapper engineerAccountLinkMapper;

    @Test
    void 親子登録と子孫取得ができる() {
        OrganizationUnit division = organization("DIV-01", "開発事業部", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(division);
        OrganizationUnit team = organization("TEAM-01", "第一課", division.getId(),
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(team);

        assertEquals(2, organizationService.descendantIds(division.getId(),
                LocalDate.of(2026, 7, 1)).size());
    }

    @Test
    void 階層循環と同一コードの期間重複を拒否する() {
        OrganizationUnit parent = organization("ORG-01", "親", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(parent);
        OrganizationUnit child = organization("ORG-02", "子", parent.getId(),
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(child);

        // 公開の updateById override は削除した（NF01 §11 F-8）。組織属性の更新入口は updateOrganization だけ。
        parent.setParentId(child.getId());
        assertThrows(BusinessException.class, () -> organizationService.updateOrganization(parent, 0));

        OrganizationUnit overlap = organization("ORG-01", "同一コード", null,
                LocalDate.of(2026, 6, 1), null);
        assertThrows(BusinessException.class, () -> organizationService.save(overlap));
    }

    @Test
    void 主所属の期間重複と参照中削除を拒否し無効化は許可する() {
        OrganizationUnit first = organization("ORG-PRIMARY-1", "第一部", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(first);
        OrganizationUnit second = organization("ORG-PRIMARY-2", "第二部", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(second);

        Long userId = sysUserMapper.selectByUsername("admin").getId();
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(first.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 1, 1)).build());

        SysUser member = new SysUser();
        member.setUsername("org-member");
        member.setPassword("pass");
        member.setRealName("組織メンバー");
        member.setRole("HR");
        member.setStatus(1);
        sysUserMapper.insert(member);
        organizationService.assignUser(UserOrganization.builder()
                .userId(member.getId()).organizationId(second.getId()).primaryFlag(0)
                .managerUserId(userId).validFrom(LocalDate.of(2026, 1, 1)).build());
        assertEquals(userId, organizationService.listUserOrganizations(member.getId(),
                LocalDate.of(2026, 7, 1)).get(0).getManagerUserId());

        assertThrows(BusinessException.class, () -> organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(second.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 6, 1)).build()));
        assertThrows(BusinessException.class, () -> organizationService.removeById(first.getId()));

        // 在籍者を残したまま無効化すると、その所属者は存在しない組織に所属したままになる。
        assertThrows(BusinessException.class, () -> organizationService.deactivate(first.getId()));

        UserOrganization active = organizationService.listUserOrganizations(userId, LocalDate.of(2026, 7, 1)).get(0);
        assertTrue(organizationService.releaseAssignment(active.getId(), LocalDate.of(2026, 6, 30),
                active.getVersion()));
        assertTrue(organizationService.deactivate(first.getId()));
        assertEquals("無効", organizationService.getById(first.getId()).getStatus());
    }

    /** 属性の編集で組織IDが変わると所属・原価部門・予算・snapshotが全部旧IDに取り残される。 */
    @Test
    void 組織の属性更新は同じIDのままversionCASで行う() {
        OrganizationUnit unit = organization("ORG-RENAME", "旧名称", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(unit);
        Long originalId = unit.getId();

        OrganizationUnit patch = organization("ORG-RENAME", "新名称", null,
                LocalDate.of(2026, 1, 1), null);
        patch.setId(originalId);
        assertTrue(organizationService.updateOrganization(patch, 0));

        assertEquals("新名称", organizationService.getById(originalId).getName());
        assertEquals(1, organizationService.getById(originalId).getVersion());
        // 版番号が古いままの2回目は409相当で弾く。
        assertThrows(BusinessException.class, () -> organizationService.updateOrganization(patch, 0));
    }

    /** 統合は「生きている参照」を統合先へ移し、過去実績(snapshot)は動かさない。 */
    @Test
    void 統合は子組織所属原価部門を統合先へ付け替える() {
        OrganizationUnit source = organization("ORG-MERGE-SRC", "統合元", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(source);
        OrganizationUnit target = organization("ORG-MERGE-DST", "統合先", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(target);
        OrganizationUnit child = organization("ORG-MERGE-CHILD", "統合元の課", source.getId(),
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(child);

        Long userId = sysUserMapper.selectByUsername("admin").getId();
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(source.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 1, 1)).build());

        assertTrue(organizationService.merge(source.getId(), target.getId(), 0));

        assertEquals(target.getId(), organizationService.getById(child.getId()).getParentId());
        // 統合日前は旧所属を維持し、統合日以後だけ統合先へ遷移する。
        assertEquals(source.getId(), organizationService.listUserOrganizations(userId,
                LocalDate.of(2026, 7, 1)).get(0).getOrganizationId());
        assertEquals(target.getId(), organizationService.listUserOrganizations(userId,
                LocalDate.now()).get(0).getOrganizationId());
        assertEquals("無効", organizationService.getById(source.getId()).getStatus());
        assertEquals(target.getId(), organizationService.getById(source.getId()).getMergedInto());
        // 統合済み組織の名前は引けること。過去snapshotの組織別合計を突合するのに必要(R4)。
        assertEquals("統合元", organizationService.namesByIds(java.util.List.of(source.getId())).get(source.getId()));
    }

    @Test
    void 統合先所属との部分重複は未被覆期間を分割して保持する() {
        OrganizationUnit source = organization("ORG-MERGE-PARTIAL-SRC", "部分重複元", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(source);
        OrganizationUnit target = organization("ORG-MERGE-PARTIAL-DST", "部分重複先", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(target);
        Long userId = sysUserMapper.selectByUsername("admin").getId();
        LocalDate today = LocalDate.now();
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(source.getId()).primaryFlag(0)
                .positionName("元属性").validFrom(today.minusDays(10)).validTo(today.plusDays(30)).build());
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(target.getId()).primaryFlag(0)
                .positionName("先属性").validFrom(today.plusDays(10)).validTo(today.plusDays(20)).build());

        assertTrue(organizationService.merge(source.getId(), target.getId(), 0));

        List<UserOrganization> beforeTarget = organizationService.listUserOrganizations(userId, today.plusDays(5));
        assertEquals(1, beforeTarget.size());
        assertEquals(target.getId(), beforeTarget.get(0).getOrganizationId());
        assertEquals("元属性", beforeTarget.get(0).getPositionName());
        List<UserOrganization> coveredByExisting = organizationService.listUserOrganizations(userId, today.plusDays(15));
        assertEquals(1, coveredByExisting.size());
        assertEquals("先属性", coveredByExisting.get(0).getPositionName());
        List<UserOrganization> afterTarget = organizationService.listUserOrganizations(userId, today.plusDays(25));
        assertEquals(1, afterTarget.size());
        assertEquals("元属性", afterTarget.get(0).getPositionName());
    }

    @Test
    void 統合元の主所属と統合先の副所属を安全に主所属へ切り替える() {
        OrganizationUnit source = organization("ORG-MERGE-PRIMARY-SRC", "主所属元", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(source);
        OrganizationUnit target = organization("ORG-MERGE-PRIMARY-DST", "主所属先", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(target);
        Long userId = sysUserMapper.selectByUsername("admin").getId();
        LocalDate today = LocalDate.now();
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(source.getId()).primaryFlag(1)
                .validFrom(today.minusDays(10)).build());
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(target.getId()).primaryFlag(0)
                .validFrom(today.minusDays(10)).build());

        assertTrue(organizationService.merge(source.getId(), target.getId(), 0));

        List<UserOrganization> beforeMergeDate = organizationService.listUserOrganizations(userId, today.minusDays(1));
        assertEquals(1, beforeMergeDate.stream().filter(row -> Integer.valueOf(1).equals(row.getPrimaryFlag())).count());
        assertEquals(source.getId(), beforeMergeDate.stream()
                .filter(row -> Integer.valueOf(1).equals(row.getPrimaryFlag()))
                .findFirst().orElseThrow().getOrganizationId(),
                "統合前の日付ではsourceだけが主所属である");

        List<UserOrganization> active = userOrganizationMapper.selectByUserForUpdate(userId).stream()
                .filter(row -> row.getValidFrom() != null && !row.getValidFrom().isAfter(today)
                        && (row.getValidTo() == null || !row.getValidTo().isBefore(today)))
                .toList();
        assertEquals(1, active.stream().filter(row -> Integer.valueOf(1).equals(row.getPrimaryFlag())).count());
        assertEquals(target.getId(), active.stream().filter(row -> Integer.valueOf(1).equals(row.getPrimaryFlag()))
                .findFirst().orElseThrow().getOrganizationId());
    }

    @Test
    void 有限sourceと開放targetと後続主所属を期間分割して統合できる() {
        OrganizationUnit source = organization("ORG-MERGE-FINITE-SRC", "有限主所属元", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(source);
        OrganizationUnit target = organization("ORG-MERGE-FINITE-DST", "有限統合先", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(target);
        OrganizationUnit later = organization("ORG-MERGE-FINITE-LATER", "後続主所属", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(later);
        Long userId = sysUserMapper.selectByUsername("admin").getId();
        LocalDate today = LocalDate.now();
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(source.getId()).primaryFlag(1)
                .validFrom(today).validTo(today.plusDays(10)).build());
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(target.getId()).primaryFlag(0)
                .validFrom(today).validTo(null).build());
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(later.getId()).primaryFlag(1)
                .validFrom(today.plusDays(11)).validTo(null).build());

        assertTrue(organizationService.merge(source.getId(), target.getId(), 0));

        for (LocalDate asOf : List.of(today, today.plusDays(5), today.plusDays(11), today.plusDays(30))) {
            long primaryCount = organizationService.listUserOrganizations(userId, asOf).stream()
                    .filter(row -> Integer.valueOf(1).equals(row.getPrimaryFlag())).count();
            assertEquals(1, primaryCount, "任意の日付で主所属は1件だけ: " + asOf);
        }
        List<UserOrganization> targetRows = userOrganizationMapper.selectByUserForUpdate(userId).stream()
                .filter(row -> target.getId().equals(row.getOrganizationId())).toList();
        assertTrue(targetRows.stream().anyMatch(row -> today.equals(row.getValidFrom())
                && today.plusDays(10).equals(row.getValidTo())
                && Integer.valueOf(1).equals(row.getPrimaryFlag())));
        assertTrue(targetRows.stream().anyMatch(row -> today.plusDays(11).equals(row.getValidFrom())
                && row.getValidTo() == null
                && Integer.valueOf(0).equals(row.getPrimaryFlag())));
    }

    @Test
    void 未来sourceの中央被覆は前段既存区間と後段新規区間へ分割する() {
        OrganizationUnit source = organization("ORG-MERGE-CENTER-SRC", "中央元", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(source);
        OrganizationUnit target = organization("ORG-MERGE-CENTER-DST", "中央先", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(target);
        Long userId = sysUserMapper.selectByUsername("admin").getId();
        LocalDate today = LocalDate.now();
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(source.getId()).primaryFlag(1)
                .validFrom(today.plusDays(5)).validTo(today.plusDays(20)).build());
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(target.getId()).primaryFlag(0)
                .validFrom(today.plusDays(10)).validTo(today.plusDays(15)).build());

        assertTrue(organizationService.merge(source.getId(), target.getId(), 0));

        List<UserOrganization> rows = userOrganizationMapper.selectByUserForUpdate(userId);
        assertTrue(rows.stream().noneMatch(row -> source.getId().equals(row.getOrganizationId())));
        List<UserOrganization> targetRows = rows.stream()
                .filter(row -> target.getId().equals(row.getOrganizationId())).toList();
        assertEquals(3, targetRows.size());
        assertTrue(targetRows.stream().anyMatch(row -> today.plusDays(5).equals(row.getValidFrom())
                && today.plusDays(9).equals(row.getValidTo())
                && Integer.valueOf(1).equals(row.getPrimaryFlag())));
        assertTrue(targetRows.stream().anyMatch(row -> today.plusDays(10).equals(row.getValidFrom())
                && today.plusDays(15).equals(row.getValidTo())
                && Integer.valueOf(1).equals(row.getPrimaryFlag())));
        assertTrue(targetRows.stream().anyMatch(row -> today.plusDays(16).equals(row.getValidFrom())
                && today.plusDays(20).equals(row.getValidTo())
                && Integer.valueOf(1).equals(row.getPrimaryFlag())));
    }

    @Test
    void 未来所属の前段が覆われた場合は統合元の原記録を残さず尾段だけを移す() {
        OrganizationUnit source = organization("ORG-MERGE-PREFIX-SRC", "前段元", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(source);
        OrganizationUnit target = organization("ORG-MERGE-PREFIX-DST", "前段先", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(target);
        Long userId = sysUserMapper.selectByUsername("admin").getId();
        LocalDate today = LocalDate.now();
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(source.getId()).primaryFlag(0)
                .positionName("元属性").validFrom(today.plusDays(5)).validTo(today.plusDays(20)).build());
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(target.getId()).primaryFlag(0)
                .positionName("先属性").validFrom(today.plusDays(5)).validTo(today.plusDays(10)).build());

        assertTrue(organizationService.merge(source.getId(), target.getId(), 0));

        List<UserOrganization> activeRows = userOrganizationMapper.selectByUserForUpdate(userId);
        assertTrue(activeRows.stream().noneMatch(row -> source.getId().equals(row.getOrganizationId())),
                "前段が覆われた未来のsource原記録を残してはいけない");
        List<UserOrganization> targetRows = activeRows.stream()
                .filter(row -> target.getId().equals(row.getOrganizationId())).toList();
        assertEquals(2, targetRows.size());
        assertTrue(targetRows.stream().anyMatch(row -> today.plusDays(5).equals(row.getValidFrom())
                && today.plusDays(10).equals(row.getValidTo())));
        assertTrue(targetRows.stream().anyMatch(row -> today.plusDays(11).equals(row.getValidFrom())
                && today.plusDays(20).equals(row.getValidTo())));
    }

    @Test
    void 統合日開始の所属は昨日終了にせず同じ行を統合先へ更新する() {
        OrganizationUnit source = organization("ORG-MERGE-SAME-DAY-SRC", "同日元", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(source);
        OrganizationUnit target = organization("ORG-MERGE-SAME-DAY-DST", "同日先", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(target);
        Long userId = sysUserMapper.selectByUsername("admin").getId();
        LocalDate today = LocalDate.now();
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(source.getId()).primaryFlag(0)
                .validFrom(today).validTo(today.plusDays(10)).build());

        assertTrue(organizationService.merge(source.getId(), target.getId(), 0));

        UserOrganization assignment = organizationService.listUserOrganizations(userId, today).get(0);
        assertEquals(target.getId(), assignment.getOrganizationId());
        assertEquals(today, assignment.getValidFrom());
        assertEquals(today.plusDays(10), assignment.getValidTo());
    }

    @Test
    void 統合前に開始する未来所属は開始日と終了日を保ったまま移す() {
        OrganizationUnit source = organization("ORG-MERGE-FUTURE-SRC", "未来元", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(source);
        OrganizationUnit target = organization("ORG-MERGE-FUTURE-DST", "未来先", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(target);
        Long userId = sysUserMapper.selectByUsername("admin").getId();
        LocalDate today = LocalDate.now();
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(source.getId()).primaryFlag(0)
                .validFrom(today.plusDays(5)).validTo(today.plusDays(20)).build());

        assertTrue(organizationService.merge(source.getId(), target.getId(), 0));

        UserOrganization assignment = organizationService.listUserOrganizations(userId, today.plusDays(10)).get(0);
        assertEquals(target.getId(), assignment.getOrganizationId());
        assertEquals(today.plusDays(5), assignment.getValidFrom());
        assertEquals(today.plusDays(20), assignment.getValidTo());
    }

    @Test
    void 同日開始の会計履歴は昨日終了にせず組織を原地更新する() {
        OrganizationUnit source = organization("ORG-MERGE-HISTORY-SRC", "履歴元", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(source);
        OrganizationUnit target = organization("ORG-MERGE-HISTORY-DST", "履歴先", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(target);

        Engineer engineer = Engineer.builder()
                .fullName("同日履歴要員").employmentType("正社員").status("Bench")
                .organizationId(source.getId()).expectedUnitPrice(new BigDecimal("500000")).build();
        engineerMapper.insert(engineer);
        LocalDate today = LocalDate.now();
        engineerAccountingHistoryMapper.insert(EngineerAccountingHistory.builder()
                .engineerId(engineer.getId()).organizationId(source.getId())
                .expectedUnitPrice(new BigDecimal("500000")).validFrom(today).validTo(null).build());

        assertTrue(organizationService.merge(source.getId(), target.getId(), 0));

        List<EngineerAccountingHistory> histories = engineerAccountingHistoryMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<EngineerAccountingHistory>()
                        .eq(EngineerAccountingHistory::getEngineerId, engineer.getId()));
        assertEquals(1, histories.size());
        assertEquals(target.getId(), histories.get(0).getOrganizationId());
        assertEquals(today, histories.get(0).getValidFrom());
        assertNull(histories.get(0).getValidTo());
        assertTrue(histories.stream().allMatch(history -> history.getValidTo() == null
                || !history.getValidFrom().isAfter(history.getValidTo())));
    }

    @Test
    void 未来開始の会計履歴は原地更新して開始日と無期限を保つ() {
        OrganizationUnit source = organization("ORG-MERGE-FUTURE-HISTORY-SRC", "未来履歴元", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(source);
        OrganizationUnit target = organization("ORG-MERGE-FUTURE-HISTORY-DST", "未来履歴先", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(target);

        Engineer engineer = Engineer.builder()
                .fullName("未来履歴要員").employmentType("正社員").status("Bench")
                .organizationId(source.getId()).expectedUnitPrice(new BigDecimal("500000")).build();
        engineerMapper.insert(engineer);
        LocalDate validFrom = LocalDate.now().plusDays(5);
        engineerAccountingHistoryMapper.insert(EngineerAccountingHistory.builder()
                .engineerId(engineer.getId()).organizationId(source.getId())
                .expectedUnitPrice(new BigDecimal("500000")).validFrom(validFrom).validTo(null).build());

        assertTrue(organizationService.merge(source.getId(), target.getId(), 0));

        List<EngineerAccountingHistory> histories = engineerAccountingHistoryMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<EngineerAccountingHistory>()
                        .eq(EngineerAccountingHistory::getEngineerId, engineer.getId()));
        assertEquals(1, histories.size());
        assertEquals(target.getId(), histories.get(0).getOrganizationId());
        assertEquals(validFrom, histories.get(0).getValidFrom());
        assertNull(histories.get(0).getValidTo());
    }

    /** 退職・停止時に有効な所属が残ると、退職者が組織scopeと部門損益の帰属に居座り続ける。 */
    @Test
    void 退職時に有効な所属と上長参照を閉じる() {
        OrganizationUnit unit = organization("ORG-RETIRE", "退職部", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(unit);

        SysUser leaver = new SysUser();
        leaver.setUsername("retiring-user");
        leaver.setPassword("pass");
        leaver.setRealName("退職者");
        leaver.setRole("HR");
        leaver.setStatus(1);
        sysUserMapper.insert(leaver);

        SysUser member = new SysUser();
        member.setUsername("remaining-user");
        member.setPassword("pass");
        member.setRealName("残留者");
        member.setRole("HR");
        member.setStatus(1);
        sysUserMapper.insert(member);

        organizationService.assignUser(UserOrganization.builder()
                .userId(leaver.getId()).organizationId(unit.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 1, 1)).build());
        organizationService.assignUser(UserOrganization.builder()
                .userId(member.getId()).organizationId(unit.getId()).primaryFlag(1)
                .managerUserId(leaver.getId()).validFrom(LocalDate.of(2026, 1, 1)).build());

        assertEquals(1, organizationService.closeAssignmentsForUser(leaver.getId(), LocalDate.of(2026, 6, 30)));

        assertTrue(organizationService.listUserOrganizations(leaver.getId(), LocalDate.of(2026, 7, 1)).isEmpty());
        assertEquals(LocalDate.of(2026, 6, 30), organizationService
                .listUserOrganizations(leaver.getId(), LocalDate.of(2026, 6, 1)).get(0).getValidTo());
        assertNull(organizationService.listUserOrganizations(member.getId(), LocalDate.of(2026, 7, 1))
                .get(0).getManagerUserId());
    }

    @Test
    void 予算upsertはversionを検査する() {
        OrganizationUnit unit = organization("ORG-BUDGET", "予算部", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(unit);
        var budget = com.ses.entity.ManagementBudget.builder()
                .organizationId(unit.getId()).budgetMonth(LocalDate.of(2026, 7, 1))
                .revenue(BigDecimal.valueOf(1000000)).grossProfit(BigDecimal.valueOf(300000))
                .utilizationCount(5).hireCount(1).build();
        managementBudgetService.upsert(budget, null);
        assertEquals(0, budget.getVersion());

        budget.setRevenue(BigDecimal.valueOf(1100000));
        managementBudgetService.upsert(budget, 0);
        assertEquals(1, budget.getVersion());

        assertThrows(BusinessException.class, () -> managementBudgetService.upsert(budget, 0));
    }

    @Test
    void 同日異動は旧所属と新所属の重複を作らず拒否する() {
        OrganizationUnit source = organization("TRANSFER-SAME-DAY-SRC", "異動元", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(source);
        OrganizationUnit target = organization("TRANSFER-SAME-DAY-DST", "異動先", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(target);
        Long userId = sysUserMapper.selectByUsername("admin").getId();
        LocalDate start = LocalDate.now().minusDays(1);
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(source.getId()).primaryFlag(1).validFrom(start).build());
        UserOrganization current = organizationService.listUserOrganizations(userId, LocalDate.now()).get(0);

        assertThrows(BusinessException.class, () -> organizationService.transferUser(
                UserOrganization.builder().userId(userId).organizationId(target.getId()).primaryFlag(1)
                        .validFrom(start).build(), current.getVersion()));
    }

    @Test
    void 所属とsnapshotで参照中の組織期間変更を拒否する() {
        OrganizationUnit unit = organization("ORG-PERIOD-REF", "期間固定部", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(unit);
        Long userId = sysUserMapper.selectByUsername("admin").getId();
        organizationService.assignUser(UserOrganization.builder()
                .userId(userId).organizationId(unit.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 1, 1)).build());

        OrganizationUnit patch = organization("ORG-PERIOD-REF", "期間固定部", null,
                LocalDate.of(2026, 2, 1), null);
        patch.setId(unit.getId());
        assertThrows(BusinessException.class, () -> organizationService.updateOrganization(patch, 0));
    }

    @Test
    void 法人が異なる親子組織と統合を拒否する() {
        OrganizationUnit parent = organization("LEGAL-1-PARENT", "法人一の親", null,
                LocalDate.of(2026, 1, 1), null);
        parent.setLegalEntityId(1L);
        organizationService.save(parent);

        OrganizationUnit crossLegalChild = organization("LEGAL-2-CHILD", "法人二の子", parent.getId(),
                LocalDate.of(2026, 1, 1), null);
        crossLegalChild.setLegalEntityId(2L);
        assertThrows(BusinessException.class, () -> organizationService.save(crossLegalChild));

        OrganizationUnit source = organization("LEGAL-1-SOURCE", "法人一の統合元", null,
                LocalDate.of(2026, 1, 1), null);
        source.setLegalEntityId(1L);
        organizationService.save(source);
        OrganizationUnit target = organization("LEGAL-2-TARGET", "法人二の統合先", null,
                LocalDate.of(2026, 1, 1), null);
        target.setLegalEntityId(2L);
        organizationService.save(target);
        assertThrows(BusinessException.class, () -> organizationService.merge(source.getId(), target.getId(), 0));
    }

    @Test
    void 参照中組織の法人変更を拒否する() {
        OrganizationUnit unit = organization("LEGAL-CHANGE", "法人変更対象", null,
                LocalDate.of(2026, 1, 1), null);
        unit.setLegalEntityId(1L);
        organizationService.save(unit);
        Long adminId = sysUserMapper.selectByUsername("admin").getId();
        organizationService.assignUser(UserOrganization.builder()
                .userId(adminId).organizationId(unit.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 1, 1)).build());

        OrganizationUnit patch = organization("LEGAL-CHANGE", "法人変更対象", null,
                LocalDate.of(2026, 1, 1), null);
        patch.setId(unit.getId());
        patch.setLegalEntityId(2L);
        assertThrows(BusinessException.class, () -> organizationService.updateOrganization(patch, 0));
    }

    @Test
    void 予算の組織と原価部門が不一致なら保存を拒否する() {
        OrganizationUnit first = organization("BUDGET-ORG-A", "予算法人一", null,
                LocalDate.of(2026, 1, 1), null);
        first.setLegalEntityId(1L);
        organizationService.save(first);
        OrganizationUnit second = organization("BUDGET-ORG-B", "原価部門所属", null,
                LocalDate.of(2026, 1, 1), null);
        second.setLegalEntityId(1L);
        organizationService.save(second);
        var center = com.ses.entity.CostCenter.builder()
                .legalEntityId(1L).organizationId(second.getId()).code("CC-B")
                .name("法人一別部門").validFrom(LocalDate.of(2026, 1, 1)).status("有効").version(0).build();
        costCenterService.save(center);

        var budget = com.ses.entity.ManagementBudget.builder()
                .organizationId(first.getId()).costCenterId(center.getId())
                .budgetMonth(LocalDate.of(2026, 7, 1)).revenue(BigDecimal.valueOf(1000000))
                .grossProfit(BigDecimal.valueOf(300000)).utilizationCount(5).hireCount(1).build();
        assertThrows(BusinessException.class, () -> managementBudgetService.upsert(budget, null));
    }

    @Test
    void 無効化済みまたは存在しない上長を所属へ設定できない() {
        OrganizationUnit unit = organization("ORG-MANAGER-GUARD", "上長検証部", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(unit);

        SysUser disabled = new SysUser();
        disabled.setUsername("disabled-manager");
        disabled.setPassword("pass");
        disabled.setRealName("無効上長");
        disabled.setRole("HR");
        disabled.setStatus(0);
        sysUserMapper.insert(disabled);
        SysUser member = new SysUser();
        member.setUsername("manager-guard-member");
        member.setPassword("pass");
        member.setRealName("所属対象");
        member.setRole("HR");
        member.setStatus(1);
        sysUserMapper.insert(member);

        UserOrganization disabledManagerAssignment = UserOrganization.builder()
                .userId(member.getId()).organizationId(unit.getId()).managerUserId(disabled.getId())
                .validFrom(LocalDate.of(2026, 1, 1)).build();
        assertThrows(BusinessException.class, () -> organizationService.assignUser(disabledManagerAssignment));

        UserOrganization missingManagerAssignment = UserOrganization.builder()
                .userId(member.getId()).organizationId(unit.getId()).managerUserId(999999L)
                .validFrom(LocalDate.of(2026, 1, 1)).build();
        assertThrows(BusinessException.class, () -> organizationService.assignUser(missingManagerAssignment));
    }

    /**
     * 統合は「統合日から」有効。統合前の日付で照会したツリーは統合前の親子・状態を返す。
     *
     * <p>現在の parent_id / status を読むと、今日の統合結果が昨日のツリーにも反映され、
     * 統合元の部門責任者が統合前の自組織データを遡って見られなくなる（第十三次Review P1-1）。
     */
    @Test
    void 統合前の日付では統合前の親子と状態が解決される() {
        OrganizationUnit source = organization("HIST-SRC", "統合元", null,
                LocalDate.now().minusYears(1), null);
        organizationService.save(source);
        OrganizationUnit child = organization("HIST-CHILD", "統合元の課", source.getId(),
                LocalDate.now().minusYears(1), null);
        organizationService.save(child);
        OrganizationUnit target = organization("HIST-TGT", "統合先", null,
                LocalDate.now().minusYears(1), null);
        organizationService.save(target);

        LocalDate yesterday = LocalDate.now().minusDays(1);
        assertTrue(organizationService.descendantIds(source.getId(), yesterday).contains(child.getId()),
                "統合前は子組織が統合元配下にある");

        organizationService.merge(source.getId(), target.getId(),
                organizationService.getById(source.getId()).getVersion());

        // 統合日以降は統合先配下。
        assertTrue(organizationService.descendantIds(target.getId(), LocalDate.now()).contains(child.getId()),
                "統合後は子組織が統合先配下になる");
        // 統合前の日付では過去のツリーが保たれる。
        assertTrue(organizationService.descendantIds(source.getId(), yesterday).contains(child.getId()),
                "統合前の日付では子組織は統合元配下のまま");
        assertTrue(!organizationService.descendantIds(target.getId(), yesterday).contains(child.getId()),
                "統合前の日付で子組織が統合先配下に現れてはいけない");
        // 統合元は統合前の日付では「有効」として解決される。
        assertTrue(organizationService.listTree(null, yesterday).stream()
                        .anyMatch(unit -> unit.getId().equals(source.getId())),
                "統合前の日付では統合元がツリーに残る");
        assertTrue(organizationService.listTree(null, LocalDate.now()).stream()
                        .noneMatch(unit -> unit.getId().equals(source.getId())),
                "統合後の統合元は無効なのでツリーから消える");
    }

    /** 統合日に有効でない組織は統合元・統合先のどちらにも使えない（P1-2）。 */
    @Test
    void 統合日に有効でない組織は統合できない() {
        OrganizationUnit source = organization("MRG-SRC", "統合元", null, LocalDate.now().minusYears(1), null);
        organizationService.save(source);
        OrganizationUnit future = organization("MRG-FUTURE", "未来組織", null,
                LocalDate.now().plusMonths(1), null);
        organizationService.save(future);
        OrganizationUnit expired = organization("MRG-EXPIRED", "終了組織", null,
                LocalDate.now().minusYears(2), LocalDate.now().minusDays(1));
        organizationService.save(expired);

        Integer version = organizationService.getById(source.getId()).getVersion();
        assertThrows(BusinessException.class,
                () -> organizationService.merge(source.getId(), future.getId(), version),
                "未来にしか有効でない組織は統合先にできない");
        assertThrows(BusinessException.class,
                () -> organizationService.merge(source.getId(), expired.getId(), version),
                "有効期間を過ぎた組織は統合先にできない");

        // 統合済みの組織を再度統合元にはできない。
        OrganizationUnit target = organization("MRG-TGT", "統合先", null, LocalDate.now().minusYears(1), null);
        organizationService.save(target);
        organizationService.merge(source.getId(), target.getId(),
                organizationService.getById(source.getId()).getVersion());
        Integer mergedVersion = organizationService.getById(source.getId()).getVersion();
        assertThrows(BusinessException.class,
                () -> organizationService.merge(source.getId(), target.getId(), mergedVersion),
                "統合済みの組織は再統合できない");
    }

    /** 親組織の有効期間が子を包含していないと、親失効後に親のいない子が残る（P1-3）。 */
    @Test
    void 親組織の有効期間が子を包含しない場合は拒否する() {
        OrganizationUnit parent = organization("PER-PARENT", "期間限定親", null,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 6, 30));
        organizationService.save(parent);

        OrganizationUnit longerChild = organization("PER-CHILD", "親より長い子", parent.getId(),
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));
        assertThrows(BusinessException.class, () -> organizationService.save(longerChild));

        OrganizationUnit openChild = organization("PER-CHILD-OPEN", "無期限の子", parent.getId(),
                LocalDate.of(2026, 1, 1), null);
        assertThrows(BusinessException.class, () -> organizationService.save(openChild));

        OrganizationUnit ok = organization("PER-CHILD-OK", "包含される子", parent.getId(),
                LocalDate.of(2026, 2, 1), LocalDate.of(2026, 5, 31));
        assertTrue(organizationService.save(ok));
    }

    /** 所属期間が組織の有効期間を超えると、組織失効後も所属だけが有効に残る（P1-3）。 */
    @Test
    void 所属期間が組織の有効期間を超える場合は拒否する() {
        OrganizationUnit unit = organization("ASG-PERIOD", "期間限定組織", null,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 6, 30));
        organizationService.save(unit);
        SysUser member = insertUser("assign-period-user", "所属者", "営業");

        UserOrganization openEnded = UserOrganization.builder()
                .userId(member.getId()).organizationId(unit.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 2, 1)).validTo(null).build();
        assertThrows(BusinessException.class, () -> organizationService.assignUser(openEnded),
                "有期限の組織へ無期限の所属は作れない");

        UserOrganization tooLong = UserOrganization.builder()
                .userId(member.getId()).organizationId(unit.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 2, 1)).validTo(LocalDate.of(2026, 12, 31)).build();
        assertThrows(BusinessException.class, () -> organizationService.assignUser(tooLong));

        UserOrganization ok = UserOrganization.builder()
                .userId(member.getId()).organizationId(unit.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 2, 1)).validTo(LocalDate.of(2026, 5, 31)).build();
        assertTrue(organizationService.assignUser(ok).getId() != null);
    }

    /** 終了日が未来の在籍者も「在籍中」。終了日の有無だけで判定してはいけない（P1-4）。 */
    @Test
    void 終了日が未来の在籍者がいる組織は無効化できない() {
        OrganizationUnit unit = organization("DEACT-FUTURE", "在籍者あり組織", null,
                LocalDate.now().minusYears(1), null);
        organizationService.save(unit);
        SysUser member = insertUser("deact-future-user", "未来終了の所属者", "営業");
        organizationService.assignUser(UserOrganization.builder()
                .userId(member.getId()).organizationId(unit.getId()).primaryFlag(1)
                .validFrom(LocalDate.now().minusMonths(1))
                .validTo(LocalDate.now().plusMonths(1))
                .build());

        Integer version = organizationService.getById(unit.getId()).getVersion();
        assertThrows(BusinessException.class,
                () -> organizationService.updateStatus(unit.getId(), "無効", version),
                "終了日が未来の在籍者が残っている組織は無効化できない");
    }

    private SysUser insertUser(String username, String realName, String role) {
        SysUser user = new SysUser();
        user.setUsername(username);
        user.setPassword("pass");
        user.setRealName(realName);
        user.setRole(role);
        user.setStatus(1);
        sysUserMapper.insert(user);
        return user;
    }

    /** #306: 有効終了日・親を空にして保存したら消え、送らなければ今のまま残る。 */
    @Test
    void 有効終了日と親は明示的に空にした時だけ消える() {
        OrganizationUnit parent = organization("CLR-PARENT", "親", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(parent);
        OrganizationUnit unit = organization("CLR-UNIT", "子", parent.getId(),
                LocalDate.of(2026, 1, 1), LocalDate.of(2027, 3, 31));
        organizationService.save(unit);

        // 送っていない（builder の null は未送信扱い）更新では終了日・親が残る。
        OrganizationUnit rename = organization("CLR-UNIT", "子（改名）", null,
                LocalDate.of(2026, 1, 1), null);
        rename.setId(unit.getId());
        assertTrue(organizationService.updateOrganization(rename, 0));
        OrganizationUnit kept = organizationService.getById(unit.getId());
        assertEquals(LocalDate.of(2027, 3, 31), kept.getValidTo(), "未送信の終了日は残る");
        assertEquals(parent.getId(), kept.getParentId(), "未送信の親は残る");

        // 明示的に空（setter で null）なら無期限・親なしになる。
        OrganizationUnit clear = organization("CLR-UNIT", "子（改名）", null,
                LocalDate.of(2026, 1, 1), null);
        clear.setId(unit.getId());
        clear.setValidTo(null);
        clear.setParentId(null);
        assertTrue(organizationService.updateOrganization(clear, kept.getVersion()));
        OrganizationUnit cleared = organizationService.getById(unit.getId());
        assertNull(cleared.getValidTo(), "空にした終了日は消える");
        assertNull(cleared.getParentId(), "空にした親は消える");

        // 状態変更・法人割り当てでも終了日・親を空で上書きしない。
        OrganizationUnit dated = organization("CLR-DATED", "期間つき", parent.getId(),
                LocalDate.of(2026, 1, 1), LocalDate.of(2027, 3, 31));
        organizationService.save(dated);
        organizationService.updateStatus(dated.getId(), "無効",
                organizationService.getById(dated.getId()).getVersion());
        OrganizationUnit afterStatus = organizationService.getById(dated.getId());
        assertEquals(LocalDate.of(2027, 3, 31), afterStatus.getValidTo(), "無効化で終了日が消えない");
        assertEquals(parent.getId(), afterStatus.getParentId(), "無効化で親が消えない");
    }

    /**
     * 親が無効化された後も、親を現在値のまま保持する子の編集は保存できる。
     * 親を別の無効な組織へ変更する場合・無効な親の下へ新規登録する場合は拒否する。
     */
    @Test
    void 無効な親でも現在値のままなら子の編集を保存できる() {
        OrganizationUnit parent = organization("INACTIVE-PARENT", "親", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(parent);
        OrganizationUnit otherInactive = organization("INACTIVE-OTHER", "別の無効な組織", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(otherInactive);
        OrganizationUnit child = organization("INACTIVE-CHILD", "子", parent.getId(),
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(child);

        // 子を先に無効化してから親を無効化する（有効な子がいる親は無効化できない）。
        organizationService.updateStatus(child.getId(), "無効",
                organizationService.getById(child.getId()).getVersion());
        organizationService.updateStatus(parent.getId(), "無効",
                organizationService.getById(parent.getId()).getVersion());
        organizationService.updateStatus(otherInactive.getId(), "無効",
                organizationService.getById(otherInactive.getId()).getVersion());

        // 親を現在値のまま保持した改名は保存できる。
        OrganizationUnit rename = organization("INACTIVE-CHILD", "子（改名）", parent.getId(),
                LocalDate.of(2026, 1, 1), null);
        rename.setId(child.getId());
        // builder では出現記録が付かないため、親を明示送信する形にする（#306）。
        rename.setParentId(parent.getId());
        rename.setStatus("無効");
        assertTrue(organizationService.updateOrganization(rename,
                organizationService.getById(child.getId()).getVersion()));
        assertEquals("子（改名）", organizationService.getById(child.getId()).getName());
        assertEquals(parent.getId(), organizationService.getById(child.getId()).getParentId());

        // 親を別の無効な組織へ変更するのは拒否する。
        OrganizationUnit reparent = organization("INACTIVE-CHILD", "子（改名）", otherInactive.getId(),
                LocalDate.of(2026, 1, 1), null);
        reparent.setId(child.getId());
        reparent.setParentId(otherInactive.getId());
        reparent.setStatus("無効");
        Integer version = organizationService.getById(child.getId()).getVersion();
        assertThrows(BusinessException.class,
                () -> organizationService.updateOrganization(reparent, version));

        // 無効な親の下への新規登録も拒否する。
        OrganizationUnit newChild = organization("INACTIVE-NEW", "新しい子", parent.getId(),
                LocalDate.of(2026, 1, 1), null);
        assertThrows(BusinessException.class, () -> organizationService.save(newChild));
    }

    @Test
    void 異動は連携要員の台帳所属と会計履歴へ連動し期間削除で戻せる() {
        // #1140: 連動しないと異動後の休暇を前の部のマネージャーが承認できてしまう。
        OrganizationUnit source = organization("TRANSFER-SYNC-SRC", "開発1部", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(source);
        OrganizationUnit target = organization("TRANSFER-SYNC-DST", "開発2部", null,
                LocalDate.of(2026, 1, 1), null);
        organizationService.save(target);

        SysUser member = new SysUser();
        member.setUsername("transfer-sync-member");
        member.setPassword("pass");
        member.setRealName("異動要員");
        member.setRole("要員");
        member.setStatus(1);
        sysUserMapper.insert(member);
        Engineer engineer = Engineer.builder()
                .fullName("異動要員").employmentType("正社員").status("Bench")
                .organizationId(source.getId()).build();
        engineerMapper.insert(engineer);
        com.ses.entity.EngineerAccountLink link = new com.ses.entity.EngineerAccountLink();
        link.setEngineerId(engineer.getId());
        link.setSysUserId(member.getId());
        engineerAccountLinkMapper.insert(link);
        engineerAccountingHistoryMapper.insert(EngineerAccountingHistory.builder()
                .engineerId(engineer.getId()).organizationId(source.getId())
                .validFrom(LocalDate.of(2026, 1, 1)).validTo(null).build());

        LocalDate start = LocalDate.now().minusDays(30);
        organizationService.assignUser(UserOrganization.builder()
                .userId(member.getId()).organizationId(source.getId()).primaryFlag(1)
                .validFrom(start).build());
        UserOrganization current = organizationService
                .listUserOrganizations(member.getId(), LocalDate.now()).get(0);

        LocalDate transferDate = LocalDate.now().minusDays(1);
        UserOrganization transferred = organizationService.transferUser(
                UserOrganization.builder().userId(member.getId()).organizationId(target.getId())
                        .primaryFlag(1).validFrom(transferDate).build(), current.getVersion());

        assertEquals(target.getId(), engineerMapper.selectById(engineer.getId()).getOrganizationId());
        EngineerAccountingHistory atTransfer =
                engineerAccountingHistoryMapper.selectAt(engineer.getId(), transferDate);
        assertEquals(target.getId(), atTransfer.getOrganizationId());
        EngineerAccountingHistory beforeTransfer =
                engineerAccountingHistoryMapper.selectAt(engineer.getId(), transferDate.minusDays(1));
        assertEquals(source.getId(), beforeTransfer.getOrganizationId());

        // 開始日を間違えた期間は削除でき、旧期間を再び開くと台帳も戻る。
        UserOrganization mistaken = userOrganizationMapper.selectById(transferred.getId());
        assertTrue(organizationService.deleteAssignmentPeriod(mistaken.getId(), mistaken.getVersion()));
        UserOrganization oldPeriod = userOrganizationMapper.selectList(
                        new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<UserOrganization>()
                                .eq(UserOrganization::getUserId, member.getId())
                                .eq(UserOrganization::getOrganizationId, source.getId()))
                .get(0);
        UserOrganization reopen = UserOrganization.builder()
                .userId(member.getId()).organizationId(source.getId())
                .primaryFlag(1).validFrom(start).validTo(null).build();
        // BaseEntity.id は @Builder 対象外のため build 後に設定する。
        reopen.setId(oldPeriod.getId());
        assertTrue(organizationService.updateUserOrganization(reopen, oldPeriod.getVersion()));
        assertNull(userOrganizationMapper.selectById(oldPeriod.getId()).getValidTo());
        assertEquals(source.getId(), engineerMapper.selectById(engineer.getId()).getOrganizationId());
    }

    private OrganizationUnit organization(String code, String name, Long parentId,
                                          LocalDate validFrom, LocalDate validTo) {
        return OrganizationUnit.builder()
                .code(code).name(name).type("部")
                .parentId(parentId).validFrom(validFrom).validTo(validTo)
                .status("有効").version(0).build();
    }
}
