package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerCareer;
import com.ses.entity.EngineerChangeRequest;
import com.ses.mapper.EngineerCareerMapper;
import com.ses.mapper.EngineerChangeRequestMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerSkillMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.EngineerService;
import com.ses.service.EngineerSkillService;
import com.ses.service.NotificationService;
import com.ses.service.changerequest.EngineerChangeRequestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PR #1702 review 低1: 旧形式（担当工程・OS・DB・フレームワーク無し）の経歴申請で、
 * 期間・案件名が一致しない行を並び順で対応付けない。一意に決まらない時は
 * 別案件の値を入れず、理由付きで止める。完全一致する行の引き継ぎは従来どおり。
 */
class EngineerChangeRequestCareerInheritAmbiguousTest {

    private static final long CHANGE_ID = 40L;
    private static final long ENGINEER_ID = 50L;

    private EngineerChangeRequestMapper changeRequestMapper;
    private EngineerMapper engineerMapper;
    private EngineerCareerMapper careerMapper;
    private EngineerChangeRequestApprovalAdapter adapter;
    private EngineerChangeRequest change;

    @BeforeEach
    void setUp() {
        changeRequestMapper = mock(EngineerChangeRequestMapper.class);
        engineerMapper = mock(EngineerMapper.class);
        careerMapper = mock(EngineerCareerMapper.class);
        adapter = new EngineerChangeRequestApprovalAdapter(changeRequestMapper, engineerMapper,
                mock(EngineerSkillMapper.class), careerMapper, mock(EngineerService.class),
                mock(EngineerSkillService.class), mock(EngineerAccountLinkService.class),
                mock(NotificationService.class), mock(SysUserMapper.class),
                new ObjectMapper(), Clock.systemDefaultZone());

        change = new EngineerChangeRequest();
        change.setId(CHANGE_ID);
        change.setEngineerId(ENGINEER_ID);
        change.setRequestType(EngineerChangeRequestService.TYPE_CAREER);
        change.setStatus(EngineerChangeRequestService.STATUS_APPLIED);
        change.setVersion(0);
        when(changeRequestMapper.selectById(CHANGE_ID)).thenReturn(change);
        when(changeRequestMapper.update(isNull(), any())).thenReturn(1);

        Engineer engineer = new Engineer();
        engineer.setId(ENGINEER_ID);
        when(engineerMapper.selectById(ENGINEER_ID)).thenReturn(engineer);
        when(engineerMapper.selectByIdForUpdate(ENGINEER_ID)).thenReturn(engineer);
    }

    private EngineerCareer existing(long id, String projectName, String from, String to, String os) {
        EngineerCareer career = new EngineerCareer();
        career.setId(id);
        career.setEngineerId(ENGINEER_ID);
        career.setProjectName(projectName);
        career.setPeriodFrom(LocalDate.parse(from));
        career.setPeriodTo(LocalDate.parse(to));
        career.setPhases("DEVELOPMENT");
        career.setOs(os);
        career.setDb("MySQL");
        career.setFramework("Spring Boot");
        return career;
    }

    private void payload(String careersJson) {
        change.setPayloadJson("{\"careers\":" + careersJson + "}");
    }

    private ApprovalRequest approvedRequest() {
        ApprovalRequest request = new ApprovalRequest();
        request.setTargetId(CHANGE_ID);
        request.setTargetVersion(adapter.currentVersion(CHANGE_ID));
        return request;
    }

    private List<EngineerCareer> insertedCareers() {
        ArgumentCaptor<EngineerCareer> captor = ArgumentCaptor.forClass(EngineerCareer.class);
        verify(careerMapper, times(2)).insert(captor.capture());
        return captor.getAllValues();
    }

    @Test
    void 案件名が変わった旧形式は並び順で引き継がず理由付きで止める() {
        when(careerMapper.selectList(any())).thenReturn(List.of(
                existing(1L, "既存案件", "2023-01-01", "2023-12-31", "Windows")));
        // 旧形式: 4項目なし。件数は同じだが案件名が違うため対応先が一意に決まらない。
        payload("[{\"projectName\":\"改名後案件\",\"role\":\"PM\","
                + "\"periodFrom\":\"2023-01-01\",\"periodTo\":\"2023-12-31\"}]");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> adapter.applyApproved(approvedRequest()));

        assertEquals(400, ex.getCode());
        assertEquals("error.changeRequest.careerInheritAmbiguous", ex.getMessageKey());
        verify(careerMapper, never()).delete(any());
        verify(careerMapper, never()).insert(any(EngineerCareer.class));
    }

    @Test
    void 並びが変わっても完全一致する行から引き継ぐ() {
        when(careerMapper.selectList(any())).thenReturn(List.of(
                existing(1L, "案件A", "2023-01-01", "2023-12-31", "Windows"),
                existing(2L, "案件B", "2024-01-01", "2024-12-31", "Linux")));
        // 申請側はB・Aの順。並び順で対応付けるとOSが入れ替わる。
        payload("[{\"projectName\":\"案件B\",\"periodFrom\":\"2024-01-01\",\"periodTo\":\"2024-12-31\"},"
                + "{\"projectName\":\"案件A\",\"periodFrom\":\"2023-01-01\",\"periodTo\":\"2023-12-31\"}]");

        adapter.applyApproved(approvedRequest());

        List<EngineerCareer> inserted = insertedCareers();
        assertEquals("案件B", inserted.get(0).getProjectName());
        assertEquals("Linux", inserted.get(0).getOs());
        assertEquals("案件A", inserted.get(1).getProjectName());
        assertEquals("Windows", inserted.get(1).getOs());
    }

    @Test
    void 新規経歴の追加は完全一致行の引き継ぎと両立する() {
        when(careerMapper.selectList(any())).thenReturn(List.of(
                existing(1L, "既存案件", "2023-01-01", "2023-12-31", "Windows")));
        payload("[{\"projectName\":\"既存案件\",\"periodFrom\":\"2023-01-01\",\"periodTo\":\"2023-12-31\"},"
                + "{\"projectName\":\"新規案件\",\"periodFrom\":\"2024-01-01\",\"periodTo\":\"2024-12-31\"}]");

        adapter.applyApproved(approvedRequest());

        List<EngineerCareer> inserted = insertedCareers();
        assertEquals("Windows", inserted.get(0).getOs());
        assertEquals("新規案件", inserted.get(1).getProjectName());
        assertNull(inserted.get(1).getOs());
        assertNull(inserted.get(1).getPhases());
    }

    @Test
    void 同じ期間と案件名の行が複数あり値が食い違う旧形式は止める() {
        when(careerMapper.selectList(any())).thenReturn(List.of(
                existing(1L, "既存案件", "2023-01-01", "2023-12-31", "Windows"),
                existing(2L, "既存案件", "2023-01-01", "2023-12-31", "Linux")));
        payload("[{\"projectName\":\"既存案件\",\"periodFrom\":\"2023-01-01\",\"periodTo\":\"2023-12-31\"}]");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> adapter.applyApproved(approvedRequest()));

        assertEquals("error.changeRequest.careerInheritAmbiguous", ex.getMessageKey());
        verify(careerMapper, never()).delete(any());
        verify(careerMapper, never()).insert(any(EngineerCareer.class));
    }

    @Test
    void 引き継ぐ現在値が空なら案件名が変わっても止めない() {
        EngineerCareer blank = existing(1L, "既存案件", "2023-01-01", "2023-12-31", null);
        blank.setPhases(null);
        blank.setDb(null);
        blank.setFramework(null);
        when(careerMapper.selectList(any())).thenReturn(List.of(blank));
        payload("[{\"projectName\":\"改名後案件\",\"periodFrom\":\"2023-01-01\",\"periodTo\":\"2023-12-31\"},"
                + "{\"projectName\":\"もう一件\",\"periodFrom\":\"2024-01-01\",\"periodTo\":\"2024-12-31\"}]");

        adapter.applyApproved(approvedRequest());

        List<EngineerCareer> inserted = insertedCareers();
        assertNull(inserted.get(0).getOs());
        assertNull(inserted.get(1).getOs());
    }
}
