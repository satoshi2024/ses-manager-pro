package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.dto.skill.SkillReplaceRequest;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerCareer;
import com.ses.entity.EngineerChangeRequest;
import com.ses.entity.EngineerSkill;
import com.ses.mapper.EngineerCareerMapper;
import com.ses.mapper.EngineerChangeRequestMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerSkillMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.EngineerService;
import com.ses.service.EngineerSkillService;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.changerequest.EngineerChangeRequestService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #1152追加コメント: 同じ要員が2件（スキルと職務経歴等）を同時に申請中にすると、片方の承認後に
 * もう片方が内容非重複でも必ずconflictになり「申請中」のまま残っていた。
 * conflict判定（targetVersionのfingerprint）を申請対象項目単位にし、非重複の同時申請は
 * 両方反映でき、重複・本当に変更された場合は従来どおりconflict（409）になることを固定する。
 *
 * <p>モックはDB状態を模す: スキル反映は要員行のversion/updated_atを進め（実DBでは
 * ON UPDATE CURRENT_TIMESTAMP）、プロフィール反映もupdated_atを進め、職務経歴反映は
 * 全件delete+insertで新しい行idになる。</p>
 */
class ChangeRequestParallelApprovalIssue1152Test {

    private static final long ENGINEER_ID = 50L;

    private Engineer engineer;
    private List<EngineerSkill> skills;
    private List<EngineerCareer> careers;
    private Map<Long, EngineerChangeRequest> changes;
    private EngineerChangeRequestApprovalAdapter adapter;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");

        engineer = new Engineer();
        engineer.setId(ENGINEER_ID);
        engineer.setStatus(StatusConstants.ENGINEER_ACTIVE);
        engineer.setOrganizationId(10L);
        engineer.setLegalEntityId(20L);
        engineer.setVersion(1);
        engineer.setPhone("090-0000-0000");
        engineer.setNearestStation("東京");
        engineer.setUpdatedAt(LocalDateTime.of(2026, 12, 24, 10, 0));

        skills = new ArrayList<>(List.of(skill(1L, "中級", 3)));
        careers = new ArrayList<>(List.of(career(100L, "旧案件")));
        changes = new HashMap<>();

        EngineerChangeRequestMapper changeRequestMapper = mock(EngineerChangeRequestMapper.class);
        when(changeRequestMapper.selectById(any())).thenAnswer(inv -> changes.get(inv.getArgument(0)));
        when(changeRequestMapper.update(isNull(), any())).thenReturn(1);

        EngineerMapper engineerMapper = mock(EngineerMapper.class);
        when(engineerMapper.selectById(ENGINEER_ID)).thenReturn(engineer);
        // #1692: 職務経歴の承認は競合確認の前に要員行をロックする。
        when(engineerMapper.selectByIdForUpdate(ENGINEER_ID)).thenReturn(engineer);
        when(engineerMapper.selectByIdForTenant(eq(ENGINEER_ID), any())).thenReturn(engineer);

        EngineerSkillMapper skillMapper = mock(EngineerSkillMapper.class);
        when(skillMapper.selectList(any())).thenAnswer(inv -> new ArrayList<>(skills));

        EngineerCareerMapper careerMapper = mock(EngineerCareerMapper.class);
        when(careerMapper.selectList(any())).thenAnswer(inv -> new ArrayList<>(careers));
        when(careerMapper.delete(any())).thenAnswer(inv -> {
            int size = careers.size();
            careers.clear();
            return size;
        });
        AtomicLong careerIds = new AtomicLong(200L);
        when(careerMapper.insert(any(EngineerCareer.class))).thenAnswer(inv -> {
            EngineerCareer row = inv.getArgument(0);
            row.setId(careerIds.getAndIncrement());
            careers.add(row);
            return 1;
        });

        EngineerService engineerService = mock(EngineerService.class);
        when(engineerService.updateWithStatusGuard(any(Engineer.class))).thenAnswer(inv -> {
            touchEngineer();
            return true;
        });

        EngineerSkillService skillService = mock(EngineerSkillService.class);
        doAnswer(inv -> {
            SkillReplaceRequest request = inv.getArgument(1);
            skills.clear();
            request.getSkills().forEach(item ->
                    skills.add(skill(item.getSkillId(), item.getProficiency(), item.getExperienceYears())));
            // 実装は要員行のversionをbumpし、updated_atも進む。
            touchEngineer();
            return null;
        }).when(skillService).replaceSkills(eq(ENGINEER_ID), any(SkillReplaceRequest.class));

        adapter = new EngineerChangeRequestApprovalAdapter(changeRequestMapper, engineerMapper,
                skillMapper, careerMapper, engineerService, skillService,
                mock(EngineerAccountLinkService.class), mock(NotificationService.class),
                mock(SysUserMapper.class), new ObjectMapper(), Clock.systemDefaultZone());
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void スキルと職務経歴の同時申請は両方反映される() {
        ApprovalRequest skillApproval = submit(1L, EngineerChangeRequestService.TYPE_SKILL,
                "{\"skills\":[{\"skillId\":1,\"proficiency\":\"上級\",\"experienceYears\":5}]}");
        ApprovalRequest careerApproval = submit(2L, EngineerChangeRequestService.TYPE_CAREER,
                "{\"careers\":[{\"projectName\":\"新案件\"}]}");

        adapter.applyApproved(skillApproval);
        // スキル反映で要員行のupdated_atが進んでも、職務経歴は非重複なのでconflictにしない。
        adapter.applyApproved(careerApproval);

        assertEquals("上級", skills.get(0).getProficiency());
        assertEquals("新案件", careers.get(0).getProjectName());
    }

    @Test
    void 職務経歴とプロフィールの同時申請は両方反映される() {
        ApprovalRequest careerApproval = submit(1L, EngineerChangeRequestService.TYPE_CAREER,
                "{\"careers\":[{\"projectName\":\"新案件\"}]}");
        ApprovalRequest profileApproval = submit(2L, EngineerChangeRequestService.TYPE_PROFILE,
                "{\"phone\":\"080-1111-1111\"}");

        adapter.applyApproved(careerApproval);
        adapter.applyApproved(profileApproval);

        assertEquals("新案件", careers.get(0).getProjectName());
        assertEquals("080-1111-1111", engineer.getPhone());
    }

    @Test
    void 非重複項目のプロフィール同時申請は両方反映される() {
        ApprovalRequest phoneApproval = submit(1L, EngineerChangeRequestService.TYPE_PROFILE,
                "{\"phone\":\"080-1111-1111\"}");
        ApprovalRequest stationApproval = submit(2L, EngineerChangeRequestService.TYPE_PROFILE,
                "{\"nearestStation\":\"品川\"}");

        adapter.applyApproved(phoneApproval);
        adapter.applyApproved(stationApproval);

        assertEquals("080-1111-1111", engineer.getPhone());
        assertEquals("品川", engineer.getNearestStation());
    }

    @Test
    void 同じ項目のプロフィール同時申請は後がconflictになる() {
        ApprovalRequest first = submit(1L, EngineerChangeRequestService.TYPE_PROFILE,
                "{\"phone\":\"080-1111-1111\"}");
        ApprovalRequest second = submit(2L, EngineerChangeRequestService.TYPE_PROFILE,
                "{\"phone\":\"070-2222-2222\"}");

        adapter.applyApproved(first);
        BusinessException e = assertThrows(BusinessException.class, () -> adapter.applyApproved(second));
        assertEquals(409, e.getCode());
        assertEquals("080-1111-1111", engineer.getPhone());
    }

    @Test
    void スキル同時申請は後がconflictになる() {
        ApprovalRequest first = submit(1L, EngineerChangeRequestService.TYPE_SKILL,
                "{\"skills\":[{\"skillId\":1,\"proficiency\":\"上級\",\"experienceYears\":5}]}");
        ApprovalRequest second = submit(2L, EngineerChangeRequestService.TYPE_SKILL,
                "{\"skills\":[{\"skillId\":2,\"proficiency\":\"初級\",\"experienceYears\":1}]}");

        adapter.applyApproved(first);
        BusinessException e = assertThrows(BusinessException.class, () -> adapter.applyApproved(second));
        assertEquals(409, e.getCode());
        assertEquals(1, skills.size());
        assertEquals("上級", skills.get(0).getProficiency());
    }

    @Test
    void 職務経歴が外部で変更されたらconflictになる() {
        ApprovalRequest careerApproval = submit(1L, EngineerChangeRequestService.TYPE_CAREER,
                "{\"careers\":[{\"projectName\":\"新案件\"}]}");
        careers.set(0, career(101L, "HRが書き換えた案件"));

        BusinessException e = assertThrows(BusinessException.class, () -> adapter.applyApproved(careerApproval));
        assertEquals(409, e.getCode());
        assertEquals("HRが書き換えた案件", careers.get(0).getProjectName());
    }

    @Test
    void 対象外項目だけの外部更新ではconflictにならない() {
        ApprovalRequest profileApproval = submit(1L, EngineerChangeRequestService.TYPE_PROFILE,
                "{\"phone\":\"080-1111-1111\"}");
        // HRが申請対象外の最寄駅と要員行のupdated_atを更新した状態。
        engineer.setNearestStation("新宿");
        touchEngineer();

        adapter.applyApproved(profileApproval);

        assertEquals("080-1111-1111", engineer.getPhone());
        assertEquals("新宿", engineer.getNearestStation());
    }

    @Test
    void 退社等の状態変更ではconflictになる() {
        ApprovalRequest skillApproval = submit(1L, EngineerChangeRequestService.TYPE_SKILL,
                "{\"skills\":[{\"skillId\":1,\"proficiency\":\"上級\",\"experienceYears\":5}]}");
        engineer.setStatus(StatusConstants.ENGINEER_BENCH);
        touchEngineer();

        BusinessException e = assertThrows(BusinessException.class, () -> adapter.applyApproved(skillApproval));
        assertEquals(409, e.getCode());
        assertEquals("中級", skills.get(0).getProficiency());
    }

    /** 申請時点のfingerprintをtargetVersionに持つ承認済み申請を作る（approval engineの申請時snapshot相当）。 */
    private ApprovalRequest submit(long changeId, String type, String payloadJson) {
        EngineerChangeRequest change = new EngineerChangeRequest();
        change.setId(changeId);
        change.setEngineerId(ENGINEER_ID);
        change.setRequestType(type);
        change.setStatus(EngineerChangeRequestService.STATUS_APPLIED);
        change.setVersion(0);
        change.setPayloadJson(payloadJson);
        changes.put(changeId, change);

        ApprovalRequest approval = new ApprovalRequest();
        approval.setTargetId(changeId);
        approval.setTargetVersion(adapter.currentVersion(changeId));
        return approval;
    }

    private void touchEngineer() {
        engineer.setVersion(engineer.getVersion() + 1);
        engineer.setUpdatedAt(engineer.getUpdatedAt().plusMinutes(1));
    }

    private EngineerSkill skill(long skillId, String proficiency, Integer experienceYears) {
        EngineerSkill skill = new EngineerSkill();
        skill.setEngineerId(ENGINEER_ID);
        skill.setSkillId(skillId);
        skill.setProficiency(proficiency);
        skill.setExperienceYears(experienceYears);
        return skill;
    }

    private EngineerCareer career(long id, String projectName) {
        EngineerCareer career = new EngineerCareer();
        career.setId(id);
        career.setEngineerId(ENGINEER_ID);
        career.setProjectName(projectName);
        return career;
    }
}
