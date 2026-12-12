package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.entity.BpAvailability;
import com.ses.entity.Engineer;
import com.ses.mapper.BpAvailabilityMapper;
import com.ses.service.EngineerService;
import com.ses.service.EngineerSkillService;
import com.ses.service.SkillTagResolver;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.scheduler.TenantAwareBatchRunner;
import com.ses.service.security.LegalEntityContextService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** BP 稼働情報の要員化で、寄せたスキル名が備考に残ること。 */
@ExtendWith(MockitoExtension.class)
class BpAvailabilityServiceImplTest {

    @Mock private EngineerService engineerService;
    @Mock private EngineerSkillService engineerSkillService;
    @Mock private SkillTagResolver skillTagResolver;
    @Mock private TenantAwareBatchRunner tenantAwareBatchRunner;
    @Mock private BpAvailabilityMapper baseMapper;
    @Mock private LegalEntityContextService legalEntityContextService;

    @InjectMocks
    private BpAvailabilityServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        ReflectionTestUtils.setField(service, "baseMapper", baseMapper);
        ReflectionTestUtils.setField(service, "legalEntityContextService", legalEntityContextService);
        ReflectionTestUtils.setField(service, "objectMapper", new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void promoteToEngineer_寄せたスキル名は要員と稼働情報の備考に残る() {
        BpAvailability availability = new BpAvailability();
        availability.setId(1L);
        availability.setLegalEntityId(1L);
        availability.setInitialName("AB");
        availability.setSkillsJson("[\"Java17\"]");
        availability.setRemarks("元の備考");
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(availability);
        when(skillTagResolver.resolveOrCreateDetailed("Java17")).thenReturn(
                new SkillTagResolver.ResolvedSkill(100L, "Java17", "Java", true));
        doAnswer(invocation -> {
            Engineer engineer = invocation.getArgument(0);
            engineer.setId(99L);
            return true;
        }).when(engineerService).save(any(Engineer.class));
        when(baseMapper.updateByIdForTenant(eq(1L), eq("default"), any(BpAvailability.class))).thenReturn(1);

        Engineer engineer = service.promoteToEngineer(1L);

        assertEquals(99L, engineer.getId());
        assertTrue(engineer.getRemarks().contains("スキル名の寄せ: 「Java17」→「Java」"));
        assertTrue(availability.getRemarks().contains("元の備考"));
        assertTrue(availability.getRemarks().contains("スキル名の寄せ: 「Java17」→「Java」"));
        verify(engineerService).updateById(engineer);
    }
}
