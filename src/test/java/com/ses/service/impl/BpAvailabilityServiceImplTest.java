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
    @Mock private com.ses.service.EngineerBpAffiliationService engineerBpAffiliationService;
    @Mock private com.ses.service.security.DataScopeService dataScopeService;

    @InjectMocks
    private BpAvailabilityServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        ReflectionTestUtils.setField(service, "baseMapper", baseMapper);
        ReflectionTestUtils.setField(service, "legalEntityContextService", legalEntityContextService);
        ReflectionTestUtils.setField(service, "dataScopeService", dataScopeService);
        ReflectionTestUtils.setField(service, "objectMapper", new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    @Test
    void promoteToEngineer_寄せたスキル名は要員と稼働情報の備考に残る() {
        BpAvailability availability = new BpAvailability();
        availability.setVersion(0);
        availability.setId(1L);
        availability.setLegalEntityId(1L);
        availability.setInitialName("AB");
        availability.setBpCompanyId(5L);
        availability.setSkillsJson("[\"Java17\"]");
        availability.setRemarks("元の備考");
        when(baseMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(availability);
        when(skillTagResolver.resolveOrCreateDetailed("Java17")).thenReturn(
                new SkillTagResolver.ResolvedSkill(100L, "Java17", "Java", true));
        doAnswer(invocation -> {
            Engineer engineer = invocation.getArgument(0);
            engineer.setId(99L);
            return true;
        }).when(engineerService).save(any(Engineer.class));
        when(baseMapper.promoteForTenant(eq(1L), eq("default"), eq(99L), any())).thenReturn(1);

        Engineer engineer = service.promoteToEngineer(1L);

        assertEquals(99L, engineer.getId());
        assertTrue(engineer.getRemarks().contains("スキル名の寄せ: 「Java17」→「Java」"));
        assertTrue(availability.getRemarks().contains("元の備考"));
        assertTrue(availability.getRemarks().contains("スキル名の寄せ: 「Java17」→「Java」"));
        verify(engineerService).updateById(engineer);
        // #984: 要員化と同じ処理で、要員化の日からの所属を作る
        verify(engineerBpAffiliationService).assignBpAffiliation(99L, 5L, java.time.LocalDate.now(), null);
    }

    private void setRole(String role) {
        var authority = new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                        "tester", null, java.util.List.of(authority)));
    }

    private BpAvailability promotableAvailability() {
        BpAvailability availability = new BpAvailability();
        availability.setVersion(0);
        availability.setId(1L);
        availability.setLegalEntityId(1L);
        availability.setInitialName("K.T");
        availability.setBpCompanyId(5L);
        availability.setBpCompany("検証BP商事株式会社");
        availability.setSkillsJson("[\"Java\",\"Docker\"]");
        availability.setStatus("提案可能");
        when(baseMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(availability);
        when(skillTagResolver.resolveOrCreateDetailed("Java")).thenReturn(
                new SkillTagResolver.ResolvedSkill(100L, "Java", "Java", false));
        when(skillTagResolver.resolveOrCreateDetailed("Docker")).thenReturn(
                new SkillTagResolver.ResolvedSkill(101L, "Docker", "Docker", false));
        doAnswer(invocation -> {
            Engineer engineer = invocation.getArgument(0);
            engineer.setId(99L);
            return true;
        }).when(engineerService).save(any(Engineer.class));
        // CAS 0 件のテストでは上書きするため lenient（#1690）
        org.mockito.Mockito.lenient()
                .when(baseMapper.promoteForTenant(eq(1L), eq("default"), eq(99L), any())).thenReturn(1);
        return availability;
    }

    // #1001: 営業の要員化は公式スキル反映の403で止まらず、スキルは未確定として備考に残る。
    @Test
    void promoteToEngineer_営業は要員化できスキルは未確定として備考に残る() {
        setRole("営業");
        BpAvailability availability = promotableAvailability();

        Engineer engineer = service.promoteToEngineer(1L);

        assertEquals(99L, engineer.getId());
        assertEquals("要員化済", availability.getStatus());
        assertEquals(99L, availability.getPromotedEngineerId());
        assertTrue(engineer.getRemarks().contains("未確定スキル（HR確認待ち）: Java、Docker"),
                engineer.getRemarks());
        verify(engineerSkillService, org.mockito.Mockito.never())
                .replaceSkills(any(), any(com.ses.dto.skill.SkillReplaceRequest.class));
        verify(engineerBpAffiliationService).assignBpAffiliation(99L, 5L, java.time.LocalDate.now(), null);
    }

    // #1001: HRの要員化は従来どおり公式スキルへ反映する。
    @Test
    void promoteToEngineer_HRは公式スキルへ反映する() {
        setRole("HR");
        promotableAvailability();

        Engineer engineer = service.promoteToEngineer(1L);

        assertTrue(!engineer.getRemarks().contains("未確定スキル"), engineer.getRemarks());
        verify(engineerSkillService).replaceSkills(eq(99L),
                any(com.ses.dto.skill.SkillReplaceRequest.class));
    }

    @Test
    void promoteToEngineer_BP会社の無い在庫は要員を作る前に止める() {
        BpAvailability availability = new BpAvailability();
        availability.setVersion(0);
        availability.setId(1L);
        availability.setLegalEntityId(1L);
        availability.setInitialName("AB");
        when(baseMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(availability);

        com.ses.common.exception.BusinessException e = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class, () -> service.promoteToEngineer(1L));

        assertEquals("error.bpAvailability.promoteBpCompanyRequired", e.getMessageKey());
        verify(engineerService, org.mockito.Mockito.never()).save(any(Engineer.class));
    }

    private BpAvailability existingAvailability() {
        BpAvailability existing = new BpAvailability();
        existing.setVersion(0);
        existing.setId(1L);
        existing.setTenantId("default");
        existing.setLegalEntityId(1L);
        existing.setStatus("提案可能");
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
        company.setTenantId(1L);
        company.setStatus("ACTIVE");
        company.setLegalName("架空高原システム工房");
        when(bpCompanyMapper.selectByIdForTenant(9L, 1L)).thenReturn(company);
        when(baseMapper.updateByIdForTenant(eq(1L), eq("default"), any(BpAvailability.class), eq(0))).thenReturn(1);

        BpAvailability update = new BpAvailability();
        update.setVersion(0);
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
        when(baseMapper.updateByIdForTenant(eq(1L), eq("default"), any(BpAvailability.class), eq(0))).thenReturn(1);

        BpAvailability update = new BpAvailability();
        update.setVersion(0);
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
        when(baseMapper.updateByIdForTenant(eq(1L), eq("default"), any(BpAvailability.class), eq(0))).thenReturn(1);

        BpAvailability update = new BpAvailability();
        update.setVersion(0);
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
        update.setVersion(0);
        update.setBpCompany("架空高原システム工房");

        com.ses.common.exception.BusinessException e =
                org.junit.jupiter.api.Assertions.assertThrows(
                        com.ses.common.exception.BusinessException.class,
                        () -> service.updateForCurrentTenant(1L, update));
        assertEquals(400, e.getCode());
        assertEquals("error.bpAvailability.bpCompanyRequired", e.getMessageKey());
    }

    private com.ses.entity.BpCompany bpCompany(long id, String status) {
        com.ses.entity.BpCompany company = new com.ses.entity.BpCompany();
        company.setId(id);
        company.setTenantId(1L);
        company.setStatus(status);
        company.setLegalName("架空高原システム工房");
        return company;
    }

    @Test
    void update_他tenantのBP会社IDは404で名称も取り込まない() {
        BpAvailability existing = existingAvailability();
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);
        // 他tenantの会社は同一tenant検索では見つからない（selectById は使わない）
        when(bpCompanyMapper.selectByIdForTenant(9L, 1L)).thenReturn(null);

        BpAvailability update = new BpAvailability();
        update.setVersion(0);
        update.setBpCompanyId(9L);
        update.setBpCompany("他tenantの会社名");

        com.ses.common.exception.BusinessException e =
                org.junit.jupiter.api.Assertions.assertThrows(
                        com.ses.common.exception.BusinessException.class,
                        () -> service.updateForCurrentTenant(1L, update));
        assertEquals(404, e.getCode());
        assertEquals(5L, existing.getBpCompanyId());
        assertEquals("旧BP株式会社", existing.getBpCompany());
        verify(bpCompanyMapper, org.mockito.Mockito.never()).selectById(any());
    }

    @Test
    void update_取引停止のBP会社へ変更は404になる() {
        BpAvailability existing = existingAvailability();
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);
        when(bpCompanyMapper.selectByIdForTenant(9L, 1L)).thenReturn(bpCompany(9L, "SUSPENDED"));

        BpAvailability update = new BpAvailability();
        update.setVersion(0);
        update.setBpCompanyId(9L);

        com.ses.common.exception.BusinessException e =
                org.junit.jupiter.api.Assertions.assertThrows(
                        com.ses.common.exception.BusinessException.class,
                        () -> service.updateForCurrentTenant(1L, update));
        assertEquals(404, e.getCode());
        assertEquals(5L, existing.getBpCompanyId());
    }

    @Test
    void update_営業範囲外のBP会社へ変更は404になる() {
        BpAvailability existing = existingAvailability();
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);
        com.ses.entity.BpCompany company = bpCompany(9L, "ACTIVE");
        company.setPrimarySalesUserId(99L);
        when(bpCompanyMapper.selectByIdForTenant(9L, 1L)).thenReturn(company);
        when(dataScopeService.isSalesDataScoped()).thenReturn(true);
        org.springframework.security.core.context.SecurityContextHolder.getContext()
                .setAuthentication(new org.springframework.security.authentication
                        .UsernamePasswordAuthenticationToken("42", null, java.util.List.of()));

        BpAvailability update = new BpAvailability();
        update.setVersion(0);
        update.setBpCompanyId(9L);

        com.ses.common.exception.BusinessException e =
                org.junit.jupiter.api.Assertions.assertThrows(
                        com.ses.common.exception.BusinessException.class,
                        () -> service.updateForCurrentTenant(1L, update));
        assertEquals(404, e.getCode());
        assertEquals(5L, existing.getBpCompanyId());
    }

    @Test
    void update_未変更の所属BPは取引停止後でも保持して保存できる() {
        // 候補に無い現在値（取引停止等）を画面が残して再送しても、他項目の編集を止めない。
        BpAvailability existing = existingAvailability();
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);
        when(baseMapper.updateByIdForTenant(eq(1L), eq("default"), any(BpAvailability.class), eq(0))).thenReturn(1);

        BpAvailability update = new BpAvailability();
        update.setVersion(0);
        update.setBpCompanyId(5L);
        update.setBpCompany("旧BP株式会社");
        update.setUnitPrice(700000L);

        assertTrue(service.updateForCurrentTenant(1L, update));
        assertEquals(5L, existing.getBpCompanyId());
        assertEquals("旧BP株式会社", existing.getBpCompany());
        verify(bpCompanyMapper, org.mockito.Mockito.never()).selectByIdForTenant(any(), any());
        verify(bpCompanyMapper, org.mockito.Mockito.never()).selectById(any());
    }

    @Test
    void update_他法人の行は法人チェックで拒否される() {
        BpAvailability existing = existingAvailability();
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);
        org.mockito.Mockito.doThrow(com.ses.common.exception.BusinessException.of(403, "LEGAL_ENTITY_MISMATCH"))
                .when(legalEntityContextService).assertCurrent(1L);

        BpAvailability update = new BpAvailability();
        update.setVersion(0);
        update.setUnitPrice(700000L);

        com.ses.common.exception.BusinessException e =
                org.junit.jupiter.api.Assertions.assertThrows(
                        com.ses.common.exception.BusinessException.class,
                        () -> service.updateForCurrentTenant(1L, update));
        assertEquals(403, e.getCode());
        verify(baseMapper, org.mockito.Mockito.never())
                .updateByIdForTenant(any(), any(), any(), any());
    }

    @Test
    void update_promotedEngineerIdの付け替えは拒否され同一値の再送は許される() {
        BpAvailability existing = existingAvailability();
        existing.setStatus("要員化済");
        existing.setPromotedEngineerId(50L);
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);

        BpAvailability update = new BpAvailability();
        update.setVersion(0);
        update.setPromotedEngineerId(51L);
        com.ses.common.exception.BusinessException e =
                org.junit.jupiter.api.Assertions.assertThrows(
                        com.ses.common.exception.BusinessException.class,
                        () -> service.updateForCurrentTenant(1L, update));
        assertEquals(409, e.getCode());
        assertEquals("error.bpAvailability.promotedEngineerIdReadOnly", e.getMessageKey());
        assertEquals(50L, existing.getPromotedEngineerId());

        when(baseMapper.updateByIdForTenant(eq(1L), eq("default"), any(BpAvailability.class), eq(0))).thenReturn(1);
        BpAvailability same = new BpAvailability();
        same.setVersion(0);
        same.setPromotedEngineerId(50L);
        same.setStatus("要員化済");
        assertTrue(service.updateForCurrentTenant(1L, same));
        assertEquals(50L, existing.getPromotedEngineerId());
    }

    @Test
    void update_reviewやpromoteを迂回するstatus遷移は拒否される() {
        // 未確認→提案可能（review迂回）と提案可能→要員化済（promote迂回）、未知status。
        for (String[] pair : new String[][]{
                {"未確認", "提案可能"}, {"未確認", "却下"},
                {"提案可能", "要員化済"}, {"提案可能", "未確認"},
                {"要員化済", "提案可能"}, {"提案可能", "存在しない状態"}}) {
            BpAvailability existing = existingAvailability();
            existing.setStatus(pair[0]);
            when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);
            BpAvailability update = new BpAvailability();
            update.setVersion(0);
            update.setStatus(pair[1]);
            com.ses.common.exception.BusinessException e =
                    org.junit.jupiter.api.Assertions.assertThrows(
                            com.ses.common.exception.BusinessException.class,
                            () -> service.updateForCurrentTenant(1L, update),
                            pair[0] + " -> " + pair[1]);
            assertEquals(409, e.getCode());
            assertEquals("error.bpAvailability.statusTransitionInvalid", e.getMessageKey());
            assertEquals(pair[0], existing.getStatus());
        }
        verify(baseMapper, org.mockito.Mockito.never())
                .updateByIdForTenant(any(), any(), any(), any());
    }

    @Test
    void update_正当なstatus遷移と同一statusの再送は保存できる() {
        when(baseMapper.updateByIdForTenant(eq(1L), eq("default"), any(BpAvailability.class), eq(0))).thenReturn(1);
        for (String[] pair : new String[][]{
                {"提案可能", "失効"}, {"失効", "提案可能"},
                {"却下", "未確認"}, {"未確認", "未確認"}, {"要員化済", "要員化済"}}) {
            BpAvailability existing = existingAvailability();
            existing.setStatus(pair[0]);
            when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);
            BpAvailability update = new BpAvailability();
            update.setVersion(0);
            update.setStatus(pair[1]);
            assertTrue(service.updateForCurrentTenant(1L, update), pair[0] + " -> " + pair[1]);
            assertEquals(pair[1], existing.getStatus());
        }
    }

    @Test
    void update_イニシャルと備考の列長超過は500でなく項目別の400になる() {
        // #558: initial_name VARCHAR(50) / remarks VARCHAR(500) を超えると DB 例外で500になっていた
        BpAvailability existing = existingAvailability();
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);

        BpAvailability longName = new BpAvailability();
        longName.setVersion(0);
        longName.setInitialName("A".repeat(51));
        com.ses.common.exception.BusinessException nameEx = org.junit.jupiter.api.Assertions.assertThrows(com.ses.common.exception.BusinessException.class,
                () -> service.updateForCurrentTenant(1L, longName));
        assertEquals(400, nameEx.getCode());
        assertEquals("error.bpAvailability.validation.initialNameTooLong", nameEx.getMessageKey());

        BpAvailability longRemarks = new BpAvailability();
        longRemarks.setVersion(0);
        longRemarks.setRemarks("あ".repeat(501));
        com.ses.common.exception.BusinessException remarksEx = org.junit.jupiter.api.Assertions.assertThrows(com.ses.common.exception.BusinessException.class,
                () -> service.updateForCurrentTenant(1L, longRemarks));
        assertEquals("error.bpAvailability.validation.remarksTooLong", remarksEx.getMessageKey());
        verify(baseMapper, org.mockito.Mockito.never()).updateByIdForTenant(any(), any(), any(), any());
    }

    @Test
    void update_負の単価と経験年数は400になり保存しない() {
        // #559: 単価・経験年数に負の値を入れても保存され、一覧に「-50,000」と表示されていた
        BpAvailability existing = existingAvailability();
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);

        BpAvailability negativePrice = new BpAvailability();
        negativePrice.setVersion(0);
        negativePrice.setUnitPrice(-80000L);
        assertEquals("error.bpAvailability.validation.unitPriceNegative",
                org.junit.jupiter.api.Assertions.assertThrows(com.ses.common.exception.BusinessException.class,
                        () -> service.updateForCurrentTenant(1L, negativePrice)).getMessageKey());

        BpAvailability negativeYears = new BpAvailability();
        negativeYears.setVersion(0);
        negativeYears.setExperienceYears(-2);
        assertEquals("error.bpAvailability.validation.experienceYearsNegative",
                org.junit.jupiter.api.Assertions.assertThrows(com.ses.common.exception.BusinessException.class,
                        () -> service.updateForCurrentTenant(1L, negativeYears)).getMessageKey());
        verify(baseMapper, org.mockito.Mockito.never()).updateByIdForTenant(any(), any(), any(), any());
    }

    @Test
    void update_単価と経験年数の0は保存できる() {
        BpAvailability existing = existingAvailability();
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);
        when(baseMapper.updateByIdForTenant(eq(1L), eq("default"), any(BpAvailability.class), eq(0))).thenReturn(1);

        BpAvailability update = new BpAvailability();
        update.setVersion(0);
        update.setUnitPrice(0L);
        update.setExperienceYears(0);

        assertTrue(service.updateForCurrentTenant(1L, update));
        assertEquals(0L, existing.getUnitPrice());
        assertEquals(0, existing.getExperienceYears());
    }

    // #1690: version の無い編集保存は古い画面として 409 にする。
    @Test
    void update_version無しは409になる() {
        BpAvailability existing = existingAvailability();
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);

        BpAvailability update = new BpAvailability();
        update.setVersion(null);
        update.setUnitPrice(700000L);

        com.ses.common.exception.BusinessException e = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.updateForCurrentTenant(1L, update));
        assertEquals(409, e.getCode());
        assertEquals("error.common.optimisticLock", e.getMessageKey());
        verify(baseMapper, org.mockito.Mockito.never())
                .updateByIdForTenant(any(), any(), any(), any());
    }

    // #1690: 読取後に先の編集・要員化が入った古い画面の保存は CAS 0 件で 409。
    @Test
    void update_古いversionは409になる() {
        BpAvailability existing = existingAvailability();
        existing.setVersion(1);
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(existing);
        when(baseMapper.updateByIdForTenant(eq(1L), eq("default"), any(BpAvailability.class), eq(0)))
                .thenReturn(0);

        BpAvailability update = new BpAvailability();
        update.setVersion(0);
        update.setUnitPrice(700000L);

        com.ses.common.exception.BusinessException e = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.updateForCurrentTenant(1L, update));
        assertEquals(409, e.getCode());
        assertEquals("error.common.optimisticLock", e.getMessageKey());
    }

    // #1690: 行ロック後に要員化済みと分かれば要員を作らず alreadyPromoted。
    @Test
    void promote_既に要員化済みは409で要員を作らない() {
        BpAvailability availability = new BpAvailability();
        availability.setVersion(0);
        availability.setId(1L);
        availability.setLegalEntityId(1L);
        availability.setInitialName("AB");
        availability.setBpCompanyId(5L);
        availability.setStatus("要員化済");
        availability.setPromotedEngineerId(50L);
        when(baseMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(availability);

        com.ses.common.exception.BusinessException e = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class, () -> service.promoteToEngineer(1L));
        assertEquals(409, e.getCode());
        assertEquals("error.bpAvailability.alreadyPromoted", e.getMessageKey());
        verify(engineerService, org.mockito.Mockito.never()).save(any(Engineer.class));
    }

    // #1690: 要員化 CAS が 0 件なら alreadyPromoted で全体を巻き戻す。
    @Test
    void promote_CAS0件はalreadyPromotedになる() {
        promotableAvailability();
        when(baseMapper.promoteForTenant(eq(1L), eq("default"), eq(99L), any())).thenReturn(0);

        com.ses.common.exception.BusinessException e = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class, () -> service.promoteToEngineer(1L));
        assertEquals(409, e.getCode());
        assertEquals("error.bpAvailability.alreadyPromoted", e.getMessageKey());
    }
}
