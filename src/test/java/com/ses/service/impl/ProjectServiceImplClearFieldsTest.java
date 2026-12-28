package com.ses.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;


import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 案件の編集で空にした単価下限・上限・募集人数が NULL に戻ることのテスト（#524）。
 * not_null 戦略の updateById では null が飛ばされるため、明示送信された null だけを列指定で書く。
 */
class ProjectServiceImplClearFieldsTest {

    private final ProjectMapper projectMapper = mock(ProjectMapper.class);
    private final CustomerMapper customerMapper = mock(CustomerMapper.class);
    private final LegalEntityContextService legalEntityContextService = mock(LegalEntityContextService.class);
    private ProjectServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Project.class);
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        service = new ProjectServiceImpl(mock(ContractMapper.class), mock(ProposalMapper.class), customerMapper,
                (ObjectProvider<ProjectSkillService>) mock(ObjectProvider.class));
        ReflectionTestUtils.setField(service, "baseMapper", projectMapper);
        ReflectionTestUtils.setField(service, "legalEntityContextService", legalEntityContextService);
        Project old = new Project();
        old.setId(325L);
        old.setCustomerId(1L);
        old.setLegalEntityId(7L);
        old.setVersion(3);
        when(projectMapper.selectByIdForTenant(eq(325L), eq("default"))).thenReturn(old);
        Customer customer = new Customer();
        customer.setId(1L);
        customer.setLegalEntityId(7L);
        when(customerMapper.selectByIdForTenant(eq(1L), eq("default"))).thenReturn(customer);
        when(projectMapper.updateById(any(Project.class))).thenReturn(1);
        when(projectMapper.update(isNull(), any())).thenReturn(1);
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    @SuppressWarnings("unchecked")
    void update_空にした単価下限と募集人数はNULLで書き未送信の項目は触らない() throws Exception {
        ProjectSaveDto dto = new ObjectMapper().readValue(
                "{\"id\":325,\"projectName\":\"QA11-案件A\",\"customerId\":1,\"version\":3,"
                        + "\"unitPriceMin\":null,\"unitPriceMax\":800000,\"requiredCount\":null}",
                ProjectSaveDto.class);

        service.updateProjectWithSkills(dto);

        ArgumentCaptor<Wrapper<Project>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(projectMapper).update(isNull(), captor.capture());
        String sqlSet = captor.getValue().getSqlSet();
        assertThat(sqlSet).contains("unit_price_min=").contains("required_count=")
                .contains("version = COALESCE(version, 0) + 1")
                .doesNotContain("unit_price_max=");
        // 法人・読取時versionを条件にし、並行更新を上書きしない
        assertThat(captor.getValue().getSqlSegment()).contains("legal_entity_id").contains("version");
        assertThat(((com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?>) captor.getValue())
                .getParamNameValuePairs().values()).contains(7L, 4);
    }

    @Test
    @SuppressWarnings("unchecked")
    void update_空にした期間勤務地優先度概要備考はNULLで書く() throws Exception {
        // #1560: 登録・編集画面で入力できる詳細項目も、空欄保存で消せること
        ProjectSaveDto dto = new ObjectMapper().readValue(
                "{\"id\":325,\"projectName\":\"QA11-案件A\",\"customerId\":1,\"version\":3,"
                        + "\"startDate\":null,\"endDate\":null,\"workLocation\":null,"
                        + "\"priority\":null,\"description\":null,\"remarks\":null}",
                ProjectSaveDto.class);

        service.updateProjectWithSkills(dto);

        ArgumentCaptor<Wrapper<Project>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(projectMapper).update(isNull(), captor.capture());
        assertThat(captor.getValue().getSqlSet())
                .contains("start_date=").contains("end_date=").contains("work_location=")
                .contains("priority=").contains("description=").contains("remarks=");
    }

    @Test
    void update_値がある項目や未送信の項目ではNULL書き込みをしない() throws Exception {
        ProjectSaveDto dto = new ObjectMapper().readValue(
                "{\"id\":325,\"projectName\":\"QA11-案件A\",\"customerId\":1,\"version\":3,"
                        + "\"unitPriceMin\":500000,\"requiredCount\":2}",
                ProjectSaveDto.class);

        service.updateProjectWithSkills(dto);

        verify(projectMapper, never()).update(any(), any());
        verify(projectMapper).updateById(any(Project.class));
    }

    @Test
    void update_本体更新が競合したら409でNULLクリアしない() throws Exception {
        when(projectMapper.updateById(any(Project.class))).thenReturn(0);
        ProjectSaveDto dto = new ObjectMapper().readValue(
                "{\"id\":325,\"projectName\":\"QA11-案件A\",\"customerId\":1,\"version\":3,\"unitPriceMin\":null}",
                ProjectSaveDto.class);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.updateProjectWithSkills(dto))
                .isInstanceOf(com.ses.common.exception.BusinessException.class)
                .extracting(e -> ((com.ses.common.exception.BusinessException) e).getCode())
                .isEqualTo(409);
        verify(projectMapper, never()).update(any(), any());
    }

    @Test
    void update_NULLクリアが競合したら409になる() throws Exception {
        when(projectMapper.update(isNull(), any())).thenReturn(0);
        ProjectSaveDto dto = new ObjectMapper().readValue(
                "{\"id\":325,\"projectName\":\"QA11-案件A\",\"customerId\":1,\"version\":3,\"unitPriceMin\":null}",
                ProjectSaveDto.class);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.updateProjectWithSkills(dto))
                .isInstanceOf(com.ses.common.exception.BusinessException.class)
                .extracting(e -> ((com.ses.common.exception.BusinessException) e).getCode())
                .isEqualTo(409);
    }
}
