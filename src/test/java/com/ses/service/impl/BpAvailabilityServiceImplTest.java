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
    @Mock private com.ses.mapper.BpCompanyMapper bpCompanyMapper;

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

    private BpAvailability existingAvailability() {
        BpAvailability existing = new BpAvailability();
        existing.setId(1L);
        existing.setTenantId("default");
        existing.setInitialName("QA3-Q.A");
        existing.setBpCompany("旧BP株式会社");
        existing.setBpCompanyId(5L);
        existing.setRemarks("元の備考");
        return existing;
    }

    @Test
    void update_所属BPをBP会社IDで変更でき会社名はマスタ名に揃う() {
        // #291: 所属BPのある在庫が編集保存できなかった回帰テスト。
        BpAvailability existing = existingAvailability();
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);
        com.ses.entity.BpCompany company = new com.ses.entity.BpCompany();
        company.setId(9L);
        company.setLegalName("架空高原システム工房");
        when(bpCompanyMapper.selectById(9L)).thenReturn(company);
        when(baseMapper.updateByIdForTenant(eq(1L), eq("default"), any(BpAvailability.class))).thenReturn(1);

        BpAvailability update = new BpAvailability();
        update.setInitialName("QA3-Q.A");
        update.setBpCompanyId(9L);
        update.setBpCompany("画面表示名");
        update.setRemarks(null);

        assertTrue(service.updateForCurrentTenant(1L, update));
        assertEquals(9L, existing.getBpCompanyId());
        assertEquals("架空高原システム工房", existing.getBpCompany());
        // 明示的に送られた null はクリアとして反映される
        assertEquals(null, existing.getRemarks());
    }

    @Test
    void update_所属BP未送信の部分更新では既存の所属を保持する() {
        BpAvailability existing = existingAvailability();
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);
        when(baseMapper.updateByIdForTenant(eq(1L), eq("default"), any(BpAvailability.class))).thenReturn(1);

        BpAvailability update = new BpAvailability();
        update.setUnitPrice(650000L);

        assertTrue(service.updateForCurrentTenant(1L, update));
        assertEquals(5L, existing.getBpCompanyId());
        assertEquals("旧BP株式会社", existing.getBpCompany());
        assertEquals("元の備考", existing.getRemarks());
    }

    @Test
    void update_所属BPの明示クリアで両方nullになる() {
        BpAvailability existing = existingAvailability();
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);
        when(baseMapper.updateByIdForTenant(eq(1L), eq("default"), any(BpAvailability.class))).thenReturn(1);

        BpAvailability update = new BpAvailability();
        update.setBpCompanyId(null);
        update.setBpCompany(null);

        assertTrue(service.updateForCurrentTenant(1L, update));
        assertEquals(null, existing.getBpCompanyId());
        assertEquals(null, existing.getBpCompany());
    }

    @Test
    void update_会社名のみの自由入力は400になる() {
        BpAvailability existing = existingAvailability();
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);

        BpAvailability update = new BpAvailability();
        update.setBpCompany("架空高原システム工房");

        com.ses.common.exception.BusinessException e =
                org.junit.jupiter.api.Assertions.assertThrows(
                        com.ses.common.exception.BusinessException.class,
                        () -> service.updateForCurrentTenant(1L, update));
        assertEquals(400, e.getCode());
        assertEquals("error.bpAvailability.bpCompanyRequired", e.getMessageKey());
    }
}
