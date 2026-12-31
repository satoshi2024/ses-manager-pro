package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.BpCompany;
import com.ses.entity.SysUser;
import com.ses.mapper.BpBankAccountMapper;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.BpTermsMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.BpTermsResolver;
import com.ses.service.security.DataScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * BP会社更新の営業データ範囲・担当営業変更・法適用メモ保護の単体テスト。
 * 設定キャッシュに依存せず範囲制限を再現するため DataScopeService をモックする。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BpCompanyUpdateScopeUnitTest {

    @Mock
    private BpBankAccountMapper bankAccountMapper;
    @Mock
    private BpTermsMapper termsMapper;
    @Mock
    private BpTermsResolver termsResolver;
    @Mock
    private SysUserMapper sysUserMapper;
    @Mock
    private DataScopeService dataScopeService;
    @Mock
    private BpCompanyMapper bpCompanyMapper;

    private BpCompanyServiceImpl service;
    private BpCompany existing;

    @BeforeEach
    void setUp() {
        // LambdaUpdateWrapper の列解決に必要なTableInfoを初期化する（mock単体のため）。
        var assistant = new org.apache.ibatis.builder.MapperBuilderAssistant(
                new com.baomidou.mybatisplus.core.MybatisConfiguration(), "");
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                assistant, com.ses.entity.BpTerms.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                assistant, BpCompany.class);
        service = new BpCompanyServiceImpl(bankAccountMapper, termsMapper, termsResolver,
                sysUserMapper, dataScopeService);
        ReflectionTestUtils.setField(service, "baseMapper", bpCompanyMapper);
        existing = BpCompany.builder()
                .tenantId(1L)
                .legalName("範囲テスト株式会社")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .primarySalesUserId(10L)
                .applicabilityNote("管理者が記録したメモ")
                .version(3)
                .build();
        existing.setId(100L);
        when(bpCompanyMapper.selectById(100L)).thenReturn(existing);
        when(bpCompanyMapper.updateById(any(BpCompany.class))).thenReturn(1);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private void authenticateAs(long userId, String role) {
        SysUser user = SysUser.builder().username("user" + userId).role(role).status(1).build();
        user.setId(userId);
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new LoginUser(user, authorities), null, authorities));
    }

    private BpCompany updateRequest() {
        BpCompany req = new BpCompany();
        req.setId(100L);
        req.setLegalName("範囲テスト株式会社");
        req.setEntityType("CORPORATE");
        req.setVersion(3);
        return req;
    }

    @Test
    @DisplayName("範囲制限営業は他人のBP会社を更新できず404になる")
    void scopedSalesCannotUpdateOtherSalesCompany() {
        when(dataScopeService.isSalesDataScoped()).thenReturn(true);
        authenticateAs(20L, "営業");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.updateBpCompany(updateRequest(), Set.of()));
        assertEquals(404, ex.getCode());
        verify(bpCompanyMapper, never()).updateById(any(BpCompany.class));
    }

    @Test
    @DisplayName("範囲制限営業は自分のBP会社を更新できる")
    void scopedSalesCanUpdateOwnCompany() {
        when(dataScopeService.isSalesDataScoped()).thenReturn(true);
        authenticateAs(10L, "営業");

        BpCompany req = updateRequest();
        req.setLegalName("範囲テスト改名株式会社");
        BpCompany updated = service.updateBpCompany(req, Set.of());
        assertEquals("範囲テスト改名株式会社", updated.getLegalName());
    }

    @Test
    @DisplayName("担当営業の変更は管理者のみで、有効な営業ユーザーだけを指定できる")
    void primarySalesUserChangeRequiresAdminAndValidSalesUser() {
        when(dataScopeService.isSalesDataScoped()).thenReturn(false);

        // 非管理者による変更は403
        authenticateAs(10L, "営業");
        BpCompany bySales = updateRequest();
        bySales.setPrimarySalesUserId(20L);
        BusinessException forbidden = assertThrows(BusinessException.class,
                () -> service.updateBpCompany(bySales, Set.of("primarySalesUserId")));
        assertEquals(403, forbidden.getCode());

        // 管理者でも営業以外・無効ユーザーは400
        authenticateAs(1L, "管理者");
        when(sysUserMapper.selectById(20L)).thenReturn(
                SysUser.builder().role("HR").status(1).build());
        BpCompany toHr = updateRequest();
        toHr.setPrimarySalesUserId(20L);
        BusinessException invalid = assertThrows(BusinessException.class,
                () -> service.updateBpCompany(toHr, Set.of("primarySalesUserId")));
        assertEquals(400, invalid.getCode());

        when(sysUserMapper.selectById(21L)).thenReturn(
                SysUser.builder().role("営業").status(0).build());
        BpCompany toInactive = updateRequest();
        toInactive.setPrimarySalesUserId(21L);
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.updateBpCompany(toInactive, Set.of("primarySalesUserId"))).getCode());

        // 管理者が有効な営業へ変更するのは成功する
        when(sysUserMapper.selectById(22L)).thenReturn(
                SysUser.builder().role("営業").status(1).build());
        BpCompany toSales = updateRequest();
        toSales.setPrimarySalesUserId(22L);
        BpCompany updated = service.updateBpCompany(toSales, Set.of("primarySalesUserId"));
        assertEquals(22L, updated.getPrimarySalesUserId());
    }

    @Test
    @DisplayName("担当営業の同値再送は変更として扱わない（ステータス更新経路）")
    void primarySalesUserSameValueIsNotAChange() {
        when(dataScopeService.isSalesDataScoped()).thenReturn(false);
        authenticateAs(10L, "営業");

        BpCompany req = updateRequest();
        req.setPrimarySalesUserId(10L);
        BpCompany updated = service.updateBpCompany(req, Set.of("primarySalesUserId"));
        assertEquals(10L, updated.getPrimarySalesUserId());
    }

    @Test
    @DisplayName("汎用更新ではapplicabilityNoteを書き換えられない")
    void genericUpdateCannotOverwriteApplicabilityNote() {
        when(dataScopeService.isSalesDataScoped()).thenReturn(false);
        authenticateAs(1L, "管理者");

        BpCompany req = updateRequest();
        req.setApplicabilityNote("汎用編集からの改竄");
        service.updateBpCompany(req, Set.of("applicabilityNote"));

        ArgumentCaptor<BpCompany> captor = ArgumentCaptor.forClass(BpCompany.class);
        verify(bpCompanyMapper).updateById(captor.capture());
        assertEquals("管理者が記録したメモ", captor.getValue().getApplicabilityNote());
    }

    @Test
    @DisplayName("範囲制限営業は他人のBP会社へ条件・口座を追加できず、子リソースも読めない")
    void scopedSalesCannotTouchOtherSalesCompanyChildren() {
        when(dataScopeService.isSalesDataScoped()).thenReturn(true);
        authenticateAs(20L, "営業");

        com.ses.entity.BpTerms terms = new com.ses.entity.BpTerms();
        terms.setEffectiveFrom(java.time.LocalDate.of(2026, 1, 1));
        assertEquals(404, assertThrows(BusinessException.class,
                () -> service.addTerms(100L, terms)).getCode());
        assertEquals(404, assertThrows(BusinessException.class,
                () -> service.addBankAccount(100L, "銀行", "支店", "ORDINARY",
                        "1234567", "名義", java.time.LocalDate.now(), null)).getCode());
        assertEquals(404, assertThrows(BusinessException.class,
                () -> service.getBankAccounts(100L)).getCode());
        verify(termsMapper, never()).insert(any(com.ses.entity.BpTerms.class));
        verify(bankAccountMapper, never()).insert(any(com.ses.entity.BpBankAccount.class));
    }

    @Test
    @DisplayName("範囲制限営業は自分のBP会社へ条件を追加できる")
    void scopedSalesCanAddTermsToOwnCompany() {
        when(dataScopeService.isSalesDataScoped()).thenReturn(true);
        authenticateAs(10L, "営業");
        when(termsMapper.selectList(any())).thenReturn(List.of());

        com.ses.entity.BpTerms terms = new com.ses.entity.BpTerms();
        terms.setEffectiveFrom(java.time.LocalDate.of(2026, 1, 1));
        com.ses.entity.BpTerms saved = service.addTerms(100L, terms);
        assertEquals(100L, saved.getBpCompanyId());
        verify(termsMapper).insert(terms);
    }

    @Test
    @DisplayName("範囲OFFでも不存在BP会社への条件追加は404")
    void missingCompanyRejectedEvenWhenScopeOff() {
        when(dataScopeService.isSalesDataScoped()).thenReturn(false);
        authenticateAs(1L, "管理者");
        // bpCompanyMapper.selectById(999L) は未スタブのため null（不存在）
        com.ses.entity.BpTerms terms = new com.ses.entity.BpTerms();
        terms.setEffectiveFrom(java.time.LocalDate.of(2026, 1, 1));
        assertEquals(404, assertThrows(BusinessException.class,
                () -> service.addTerms(999L, terms)).getCode());
        verify(termsMapper, never()).insert(any(com.ses.entity.BpTerms.class));
    }

    @Test
    @DisplayName("取引条件の値域外は400で保存しない（#1658）")
    void addTermsRejectsInvalidValues() {
        when(dataScopeService.isSalesDataScoped()).thenReturn(false);
        authenticateAs(1L, "管理者");

        com.ses.entity.BpTerms badDay = new com.ses.entity.BpTerms();
        badDay.setEffectiveFrom(java.time.LocalDate.of(2026, 1, 1));
        badDay.setClosingDay(32);
        assertEquals("error.bpTerms.validation.closingDayInvalid", assertThrows(BusinessException.class,
                () -> service.addTerms(100L, badDay)).getMessageKey());

        com.ses.entity.BpTerms badBearer = new com.ses.entity.BpTerms();
        badBearer.setEffectiveFrom(java.time.LocalDate.of(2026, 1, 1));
        badBearer.setFeeBearer("UNKNOWN");
        assertEquals("error.bpTerms.validation.feeBearerInvalid", assertThrows(BusinessException.class,
                () -> service.addTerms(100L, badBearer)).getMessageKey());

        com.ses.entity.BpTerms badOffset = new com.ses.entity.BpTerms();
        badOffset.setEffectiveFrom(java.time.LocalDate.of(2026, 1, 1));
        badOffset.setPaymentMonthOffset(-1);
        assertEquals("error.bpTerms.validation.paymentMonthOffsetInvalid", assertThrows(BusinessException.class,
                () -> service.addTerms(100L, badOffset)).getMessageKey());
        verify(termsMapper, never()).insert(any(com.ses.entity.BpTerms.class));
    }

    @Test
    @DisplayName("無期限の現行条件は新条件の開始日の前日で終わり、変更できる（#1658）")
    void addTermsSupersedesOpenEndedCurrentTerms() {
        when(dataScopeService.isSalesDataScoped()).thenReturn(false);
        authenticateAs(1L, "管理者");
        com.ses.entity.BpTerms current = com.ses.entity.BpTerms.builder()
                .bpCompanyId(100L)
                .effectiveFrom(java.time.LocalDate.of(2025, 4, 1))
                .effectiveTo(null)
                .closingDay(31).paymentMonthOffset(1).paymentDay(31).feeBearer("PAYER")
                .build();
        current.setId(7L);
        when(termsMapper.selectList(any())).thenReturn(List.of(current));
        when(termsMapper.update(any(), any())).thenReturn(1);

        com.ses.entity.BpTerms next = com.ses.entity.BpTerms.builder()
                .effectiveFrom(java.time.LocalDate.of(2026, 4, 1))
                .closingDay(20).paymentMonthOffset(1).paymentDay(10).feeBearer("PAYEE")
                .build();
        service.addTerms(100L, next);

        assertEquals(java.time.LocalDate.of(2026, 3, 31), current.getEffectiveTo());
        verify(termsMapper).update(any(), any());
        verify(termsMapper, never()).updateById(any(com.ses.entity.BpTerms.class));
        verify(termsMapper).insert(next);
    }

    @Test
    @DisplayName("期間付き条件と重なる登録は409のまま（#1658）")
    void addTermsStillRejectsOverlapWithBoundedTerms() {
        when(dataScopeService.isSalesDataScoped()).thenReturn(false);
        authenticateAs(1L, "管理者");
        com.ses.entity.BpTerms bounded = com.ses.entity.BpTerms.builder()
                .bpCompanyId(100L)
                .effectiveFrom(java.time.LocalDate.of(2026, 1, 1))
                .effectiveTo(java.time.LocalDate.of(2026, 12, 31))
                .build();
        bounded.setId(8L);
        when(termsMapper.selectList(any())).thenReturn(List.of(bounded));

        com.ses.entity.BpTerms next = new com.ses.entity.BpTerms();
        next.setEffectiveFrom(java.time.LocalDate.of(2026, 6, 1));
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.addTerms(100L, next)).getCode());
        verify(termsMapper, never()).insert(any(com.ses.entity.BpTerms.class));
    }

    @Test
    @DisplayName("変更時に画面に無い項目（支払期限日数・例外理由と承認）は引き継ぐ（#1658）")
    void addTermsInheritsUnsetFieldsFromCurrentTerms() {
        when(dataScopeService.isSalesDataScoped()).thenReturn(false);
        authenticateAs(1L, "管理者");
        com.ses.entity.BpTerms current = com.ses.entity.BpTerms.builder()
                .bpCompanyId(100L)
                .effectiveFrom(java.time.LocalDate.of(2025, 4, 1))
                .closingDay(31).paymentMonthOffset(1).paymentDay(31).feeBearer("PAYEE")
                .feeBearerExceptionReason("書面合意あり").feeBearerApprovedBy(9L)
                .maxPaymentDays(45)
                .build();
        current.setId(7L);
        when(termsMapper.selectList(any())).thenReturn(List.of(current));
        when(termsMapper.update(any(), any())).thenReturn(1);

        // 画面は締め日だけ変えて送る想定（他は未指定）。
        com.ses.entity.BpTerms next = com.ses.entity.BpTerms.builder()
                .effectiveFrom(java.time.LocalDate.of(2026, 4, 1))
                .closingDay(20).feeBearer("PAYEE")
                .build();
        service.addTerms(100L, next);

        assertEquals(45, next.getMaxPaymentDays());
        assertEquals("書面合意あり", next.getFeeBearerExceptionReason());
        assertEquals(9L, next.getFeeBearerApprovedBy());
        assertEquals(31, next.getPaymentDay());
    }

    @Test
    @DisplayName("開始日が同じ無期限条件は同じ行を書き換えて修正できる（#1658）")
    void addTermsSameDayStartRewritesCurrentTerms() {
        when(dataScopeService.isSalesDataScoped()).thenReturn(false);
        authenticateAs(1L, "管理者");
        com.ses.entity.BpTerms current = com.ses.entity.BpTerms.builder()
                .bpCompanyId(100L)
                .effectiveFrom(java.time.LocalDate.of(2026, 4, 1))
                .closingDay(31).paymentMonthOffset(1).paymentDay(31).feeBearer("PAYER")
                .maxPaymentDays(45)
                .build();
        current.setId(7L);
        when(termsMapper.selectList(any())).thenReturn(List.of(current));
        when(termsMapper.update(any(), any())).thenReturn(1);

        com.ses.entity.BpTerms fixed = com.ses.entity.BpTerms.builder()
                .effectiveFrom(java.time.LocalDate.of(2026, 4, 1))
                .closingDay(20).paymentMonthOffset(2).paymentDay(10).feeBearer("PAYER")
                .build();
        com.ses.entity.BpTerms saved = service.addTerms(100L, fixed);

        assertEquals(7L, saved.getId());
        assertEquals(20, saved.getClosingDay());
        assertEquals(45, saved.getMaxPaymentDays());
        verify(termsMapper).update(any(), any());
        verify(termsMapper, never()).updateById(any(com.ses.entity.BpTerms.class));
        verify(termsMapper, never()).insert(any(com.ses.entity.BpTerms.class));
    }

    @Test
    @DisplayName("現行条件を閉じる更新が0件なら409で新条件を登録しない（#1658）")
    void addTermsSupersedeUpdateZeroRowsIs409() {
        when(dataScopeService.isSalesDataScoped()).thenReturn(false);
        authenticateAs(1L, "管理者");
        com.ses.entity.BpTerms current = com.ses.entity.BpTerms.builder()
                .bpCompanyId(100L)
                .effectiveFrom(java.time.LocalDate.of(2025, 4, 1))
                .closingDay(31).paymentMonthOffset(1).paymentDay(31).feeBearer("PAYER")
                .version(2)
                .build();
        current.setId(7L);
        when(termsMapper.selectList(any())).thenReturn(List.of(current));
        when(termsMapper.update(any(), any())).thenReturn(0);

        com.ses.entity.BpTerms next = com.ses.entity.BpTerms.builder()
                .effectiveFrom(java.time.LocalDate.of(2026, 4, 1))
                .closingDay(20).paymentMonthOffset(1).paymentDay(10).feeBearer("PAYER")
                .build();
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.addTerms(100L, next)).getCode());
        verify(termsMapper, never()).insert(any(com.ses.entity.BpTerms.class));
    }

    @Test
    @DisplayName("同日修正の更新が0件なら409になる（#1658）")
    void addTermsSameDayUpdateZeroRowsIs409() {
        when(dataScopeService.isSalesDataScoped()).thenReturn(false);
        authenticateAs(1L, "管理者");
        com.ses.entity.BpTerms current = com.ses.entity.BpTerms.builder()
                .bpCompanyId(100L)
                .effectiveFrom(java.time.LocalDate.of(2026, 4, 1))
                .closingDay(31).paymentMonthOffset(1).paymentDay(31).feeBearer("PAYEE")
                .feeBearerExceptionReason("書面合意あり").feeBearerApprovedBy(9L)
                .version(2)
                .build();
        current.setId(7L);
        when(termsMapper.selectList(any())).thenReturn(List.of(current));
        when(termsMapper.update(any(), any())).thenReturn(0);

        com.ses.entity.BpTerms fixed = com.ses.entity.BpTerms.builder()
                .effectiveFrom(java.time.LocalDate.of(2026, 4, 1))
                .closingDay(20).paymentMonthOffset(1).paymentDay(10).feeBearer("PAYER")
                .build();
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.addTerms(100L, fixed)).getCode());
        verify(termsMapper, never()).insert(any(com.ses.entity.BpTerms.class));
    }
}
