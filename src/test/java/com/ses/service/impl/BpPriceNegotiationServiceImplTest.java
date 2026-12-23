package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.BpCompany;
import com.ses.entity.BpPriceNegotiation;
import com.ses.entity.Contract;
import com.ses.mapper.BpPriceNegotiationMapper;
import com.ses.mapper.ContractMapper;
import com.ses.service.BpCompanyService;
import com.ses.service.BpPriceNegotiationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #858 項目14: 価格協議記録（取適法観点で日時・相手・内容・結果を残す）。
 */
@ExtendWith(MockitoExtension.class)
class BpPriceNegotiationServiceImplTest {

    @Mock
    private BpPriceNegotiationMapper negotiationMapper;
    @Mock
    private BpCompanyService bpCompanyService;
    @Mock
    private ContractMapper contractMapper;
    @Mock
    private com.ses.mapper.SysUserMapper sysUserMapper;
    @InjectMocks
    private BpPriceNegotiationServiceImpl service;

    @org.junit.jupiter.api.BeforeAll
    static void initializeTableInfo() {
        // LambdaUpdateWrapper の列解決に必要な TableInfo を初期化する。
        org.apache.ibatis.builder.MapperBuilderAssistant assistant =
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), "");
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                assistant, BpPriceNegotiation.class);
    }

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "baseMapper", negotiationMapper);
        ReflectionTestUtils.setField(service, "contractMapper", contractMapper);
        ReflectionTestUtils.setField(service, "sysUserMapper", sysUserMapper);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("tester", "x", List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    void request_日時相手内容と記録者を保存する() {
        BpCompany company = new BpCompany();
        company.setId(7L);
        when(bpCompanyService.requireAccessibleBpCompany(7L)).thenReturn(company);
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("tenant-a");
        Contract contract = new Contract();
        contract.setId(99L);
        when(contractMapper.selectByIdForTenant(99L, "tenant-a")).thenReturn(contract);
        when(negotiationMapper.insert(any(BpPriceNegotiation.class))).thenAnswer(inv -> {
            ((BpPriceNegotiation) inv.getArgument(0)).setId(5L);
            return 1;
        });
        LocalDateTime negotiatedAt = LocalDateTime.now().minusDays(1).withNano(0);

        BpPriceNegotiation saved = service.requestNegotiation(
                new BpPriceNegotiationService.RequestCommand(7L, new BigDecimal("650000"),
                        "単価改定を協議", null, negotiatedAt, "田中部長",
                        new BigDecimal("600000"), 99L));

        assertEquals("REQUESTED", saved.getStatus());
        assertEquals("田中部長", saved.getCounterpartName());
        assertEquals(0, new BigDecimal("600000").compareTo(saved.getCurrentAmount()));
        assertEquals(99L, saved.getContractId());
        assertEquals(negotiatedAt, saved.getNegotiatedAt());
        assertEquals("tester", saved.getRecordedBy());
    }

    @Test
    void request_相手や内容が無いと400で未来日時は400() {
        BusinessException noCounterpart = assertThrows(BusinessException.class,
                () -> service.requestNegotiation(new BpPriceNegotiationService.RequestCommand(
                        7L, new BigDecimal("650000"), "協議", null, null, " ", null, null)));
        assertEquals(400, noCounterpart.getCode());
        assertTrue(noCounterpart.getMessage().contains("error.bpPriceNegotiation.counterpartRequired"));

        BusinessException future = assertThrows(BusinessException.class,
                () -> service.requestNegotiation(new BpPriceNegotiationService.RequestCommand(
                        7L, new BigDecimal("650000"), "協議", null,
                        LocalDateTime.now().plusDays(1), "田中部長", null, null)));
        assertEquals(400, future.getCode());
        assertTrue(future.getMessage().contains("error.bpPriceNegotiation.negotiatedAtFuture"));
        verify(negotiationMapper, never()).insert(any(BpPriceNegotiation.class));
    }

    @Test
    void respond_協議内容は残し結果を分けて保存する() {
        BpPriceNegotiation existing = new BpPriceNegotiation();
        existing.setId(5L);
        existing.setBpCompanyId(7L);
        existing.setStatus("REQUESTED");
        existing.setSummary("単価改定を協議");
        BpPriceNegotiation after = new BpPriceNegotiation();
        after.setId(5L);
        after.setBpCompanyId(7L);
        after.setStatus("AGREED");
        after.setSummary("単価改定を協議");
        after.setResultSummary("63万円で合意");
        when(negotiationMapper.selectById(5L)).thenReturn(existing, after);
        when(negotiationMapper.update(any(), any())).thenReturn(1);

        BpPriceNegotiation responded = service.respondNegotiation(
                new BpPriceNegotiationService.RespondCommand(
                        7L, 5L, "AGREED", new BigDecimal("630000"), "63万円で合意"));

        // 協議内容は上書きされず、結果は別列に入る
        assertEquals("単価改定を協議", responded.getSummary());
        assertEquals("63万円で合意", responded.getResultSummary());
        assertEquals("AGREED", responded.getStatus());
        verify(bpCompanyService).requireAccessibleBpCompany(eq(7L));
        verify(negotiationMapper).update(any(), any());
    }

    @Test
    void respond_合意単価や結果が無いと400で会社不一致は404で確定済みは409() {
        BpPriceNegotiation existing = new BpPriceNegotiation();
        existing.setId(5L);
        existing.setBpCompanyId(7L);
        existing.setStatus("REQUESTED");
        when(negotiationMapper.selectById(5L)).thenReturn(existing);

        BusinessException noAmount = assertThrows(BusinessException.class,
                () -> service.respondNegotiation(new BpPriceNegotiationService.RespondCommand(
                        7L, 5L, "AGREED", null, "合意")));
        assertEquals(400, noAmount.getCode());
        assertTrue(noAmount.getMessage().contains("error.bpPriceNegotiation.agreedAmountRequired"));

        BusinessException noResult = assertThrows(BusinessException.class,
                () -> service.respondNegotiation(new BpPriceNegotiationService.RespondCommand(
                        7L, 5L, "REJECTED", null, " ")));
        assertEquals(400, noResult.getCode());
        assertTrue(noResult.getMessage().contains("error.bpPriceNegotiation.resultRequired"));

        // 経路のBP会社と協議の会社が違う場合は存在を漏らさず404
        BpPriceNegotiation other = new BpPriceNegotiation();
        other.setId(6L);
        other.setBpCompanyId(8L);
        other.setStatus("REQUESTED");
        when(negotiationMapper.selectById(6L)).thenReturn(other);
        BusinessException mismatch = assertThrows(BusinessException.class,
                () -> service.respondNegotiation(new BpPriceNegotiationService.RespondCommand(
                        7L, 6L, "RESPONDED", null, null)));
        assertEquals(404, mismatch.getCode());

        // 合意・不合意で確定済みの記録は書き換えられない
        BpPriceNegotiation agreed = new BpPriceNegotiation();
        agreed.setId(7L);
        agreed.setBpCompanyId(7L);
        agreed.setStatus("AGREED");
        when(negotiationMapper.selectById(7L)).thenReturn(agreed);
        BusinessException closed = assertThrows(BusinessException.class,
                () -> service.respondNegotiation(new BpPriceNegotiationService.RespondCommand(
                        7L, 7L, "REJECTED", null, "覆す")));
        assertEquals(409, closed.getCode());
        verify(negotiationMapper, never()).update(any(), any());
        assertNotNull(existing);
    }

    @Test
    void list_記録者と回答記録者はログインIDではなく氏名で返す() {
        // #998: DB のログインIDは残し、表示名だけ同一tenantの氏名へ解決する。
        BpPriceNegotiation neg = new BpPriceNegotiation();
        neg.setId(5L);
        neg.setBpCompanyId(7L);
        neg.setRecordedBy("it.sales2");
        neg.setRespondedBy("it.admin1");
        BpPriceNegotiation legacy = new BpPriceNegotiation();
        legacy.setId(6L);
        legacy.setBpCompanyId(7L);
        legacy.setRecordedBy("retired.user");
        when(negotiationMapper.selectList(any())).thenReturn(List.of(neg, legacy));
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("tenant-a");
        com.ses.entity.SysUser sales = new com.ses.entity.SysUser();
        sales.setUsername("it.sales2");
        sales.setRealName("IT26 営業 二子");
        com.ses.entity.SysUser admin = new com.ses.entity.SysUser();
        admin.setUsername("it.admin1");
        admin.setRealName("IT26 管理者 一子");
        when(sysUserMapper.selectDisplayNamesByUsernamesAndTenant(any(), eq("tenant-a")))
                .thenReturn(List.of(sales, admin));

        List<BpPriceNegotiation> result = service.getNegotiationsByBpCompany(7L);

        assertEquals("it.sales2", result.get(0).getRecordedBy());
        assertEquals("IT26 営業 二子", result.get(0).getRecordedByName());
        assertEquals("IT26 管理者 一子", result.get(0).getRespondedByName());
        // 利用者が見つからない旧行は空欄にせずログインIDを出す。
        assertEquals("retired.user", result.get(1).getRecordedByName());
        verify(sysUserMapper).selectDisplayNamesByUsernamesAndTenant(any(), eq("tenant-a"));
    }
}
