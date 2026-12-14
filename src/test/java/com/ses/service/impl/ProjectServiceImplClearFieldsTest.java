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

import java.math.BigDecimal;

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
        when(projectMapper.selectByIdForTenant(eq(325L), eq("default"))).thenReturn(old);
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

    @Test
    @SuppressWarnings("unchecked")
    void update_空にした単価下限と募集人数はNULLで書き未送信の項目は触らない() throws Exception {
        ProjectSaveDto dto = new ObjectMapper().readValue(
                "{\"id\":325,\"projectName\":\"QA11-案件A\",\"customerId\":1,"
                        + "\"unitPriceMin\":null,\"unitPriceMax\":800000,\"requiredCount\":null}",
                ProjectSaveDto.class);

        service.updateProjectWithSkills(dto);

        ArgumentCaptor<Wrapper<Project>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(projectMapper).update(isNull(), captor.capture());
        String sqlSet = captor.getValue().getSqlSet();
        assertThat(sqlSet).contains("unit_price_min=").contains("required_count=")
                .doesNotContain("unit_price_max=");
    }

    @Test
    void update_値がある項目や未送信の項目ではNULL書き込みをしない() throws Exception {
        ProjectSaveDto dto = new ObjectMapper().readValue(
                "{\"id\":325,\"projectName\":\"QA11-案件A\",\"customerId\":1,"
                        + "\"unitPriceMin\":500000,\"requiredCount\":2}",
                ProjectSaveDto.class);

        service.updateProjectWithSkills(dto);

        verify(projectMapper, never()).update(any(), any());
        verify(projectMapper).updateById(any(Project.class));
    }
}
