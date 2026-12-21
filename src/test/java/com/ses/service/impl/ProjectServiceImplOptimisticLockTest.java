package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.project.ProjectSaveDto;
import com.ses.entity.Customer;
import com.ses.entity.Project;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ProposalMapper;
import com.ses.service.ProjectSkillService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.LegalEntityContextService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 案件同時編集の楽観ロック（#854）。窓Xが先に保存して版が進んだ後、古い版で開いた
 * 窓Yの保存が後勝ちで上書きせず409になること、版未送信は400になることを検証する。
 */
class ProjectServiceImplOptimisticLockTest {

    private final ProjectMapper projectMapper = mock(ProjectMapper.class);
    private final CustomerMapper customerMapper = mock(CustomerMapper.class);
    private final LegalEntityContextService legalEntityContextService = mock(LegalEntityContextService.class);
    private ProjectServiceImpl service;
    private Project current;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        service = new ProjectServiceImpl(mock(ContractMapper.class), mock(ProposalMapper.class), customerMapper,
                (ObjectProvider<ProjectSkillService>) mock(ObjectProvider.class));
        ReflectionTestUtils.setField(service, "baseMapper", projectMapper);
        ReflectionTestUtils.setField(service, "legalEntityContextService", legalEntityContextService);
        current = new Project();
        current.setId(7L);
        current.setCustomerId(1L);
        current.setLegalEntityId(7L);
        current.setRequiredCount(2);
        current.setVersion(2);
        when(projectMapper.selectByIdForTenant(eq(7L), eq("default"))).thenReturn(current);
        Customer customer = new Customer();
        customer.setId(1L);
        customer.setLegalEntityId(7L);
        when(customerMapper.selectByIdForTenant(eq(1L), eq("default"))).thenReturn(customer);
        when(projectMapper.updateById(any(Project.class))).thenReturn(1);
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    private ProjectSaveDto dto(Integer version) {
        ProjectSaveDto dto = new ProjectSaveDto();
        dto.setId(7L);
        dto.setProjectName("IT27 ヘルプデスク派遣（Y）");
        dto.setCustomerId(1L);
        dto.setRequiredCount(1);
        dto.setVersion(version);
        return dto;
    }

    @Test
    void update_古い版は409で先の更新を上書きしない() {
        // 窓X保存後の現在版は2、窓Yは編集開始時点の版1で保存する。
        assertThatThrownBy(() -> service.updateProjectWithSkills(dto(1)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(409);
        verify(projectMapper, never()).updateById(any(Project.class));
    }

    @Test
    void update_版未送信は400で更新しない() {
        assertThatThrownBy(() -> service.updateProjectWithSkills(dto(null)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(400);
        verify(projectMapper, never()).updateById(any(Project.class));
    }

    @Test
    void update_負の版は400で更新しない() {
        assertThatThrownBy(() -> service.updateProjectWithSkills(dto(-1)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(400);
        verify(projectMapper, never()).updateById(any(Project.class));
    }

    @Test
    void update_現在版ならCAS用に版を渡して更新できる() {
        assertThat(service.updateProjectWithSkills(dto(2))).isTrue();
        ArgumentCaptor<Project> captor = ArgumentCaptor.forClass(Project.class);
        verify(projectMapper).updateById(captor.capture());
        assertThat(captor.getValue().getVersion()).isEqualTo(2);
    }

    @Test
    void update_読取後に競合してCASが0件なら409() {
        when(projectMapper.updateById(any(Project.class))).thenReturn(0);
        assertThatThrownBy(() -> service.updateProjectWithSkills(dto(2)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(409);
    }

    @Test
    void update_tenant外は版未送信でも404が先() {
        when(projectMapper.selectByIdForTenant(eq(7L), eq("default"))).thenReturn(null);
        assertThatThrownBy(() -> service.updateProjectWithSkills(dto(null)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(404);
    }

    @Test
    void updateById_版未設定の汎用更新は409で素通りさせない() {
        Project entity = new Project();
        entity.setId(7L);
        entity.setCustomerId(1L);
        assertThatThrownBy(() -> service.updateById(entity))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(409);
        verify(projectMapper, never()).updateById(any(Project.class));
    }

    @Test
    void save_クライアント送信の版は新規作成で無視する() {
        ProjectSaveDto dto = dto(99);
        dto.setId(null);
        when(projectMapper.insert(any(Project.class))).thenAnswer(invocation -> {
            Project inserted = invocation.getArgument(0);
            inserted.setId(8L);
            return 1;
        });
        service.saveProjectWithSkills(dto);
        ArgumentCaptor<Project> captor = ArgumentCaptor.forClass(Project.class);
        verify(projectMapper).insert(captor.capture());
        assertThat(captor.getValue().getVersion()).isNull();
        assertThat(dto.getId()).isEqualTo(8L);
    }
}
