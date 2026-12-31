package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.bp.BpPaymentTreeDto;
import com.ses.entity.BpPayment;
import com.ses.mapper.BpPaymentMapper;
import com.ses.test.EnableDefaultTenantTestContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@EnableDefaultTenantTestContext
class BpPaymentServiceImplTest {

    @Mock
    private BpPaymentMapper bpPaymentMapper;

    @Mock
    private com.ses.mapper.WorkRecordMapper workRecordMapper;

    @Mock
    private com.ses.service.MonthlyClosingService monthlyClosingService;

    @Mock
    private com.ses.mapper.BpCompanyMapper bpCompanyMapper;

    @Mock
    private com.ses.service.WorkRecordService workRecordService;

    @Mock
    private com.ses.service.gl.GlAutoPostingService glAutoPostingService;

    @InjectMocks
    private BpPaymentServiceImpl bpPaymentService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(bpPaymentService, "workRecordService", workRecordService);
        ReflectionTestUtils.setField(bpPaymentService, "glAutoPostingService", glAutoPostingService);
    }

    @Test
    void testAddLayer_Success() {
        BpPayment payment = new BpPayment();
        payment.setWorkRecordId(1L);
        payment.setLayerOrder(1);
        payment.setBpCompanyId(10L);
        payment.setAmount(new BigDecimal("100000"));

        com.ses.entity.BpCompany company = new com.ses.entity.BpCompany();
        company.setId(10L);
        company.setLegalName("テストBP");
        when(bpCompanyMapper.selectById(10L)).thenReturn(company);
        when(bpPaymentMapper.selectCount(any())).thenReturn(0L);
        when(bpPaymentMapper.insert(payment)).thenReturn(1);

        BpPayment result = bpPaymentService.addLayer(payment);
        assertNotNull(result);
        assertEquals("テストBP", result.getBpCompanyNameSnapshot());
        verify(bpPaymentMapper, times(1)).insert(payment);
    }

    @Test
    void testAddLayer_DuplicateLayerRejected() {
        BpPayment payment = new BpPayment();
        payment.setWorkRecordId(1L);
        payment.setLayerOrder(1);
        payment.setBpCompanyId(10L);
        payment.setAmount(new BigDecimal("100000"));

        com.ses.entity.BpCompany company = new com.ses.entity.BpCompany();
        company.setId(10L);
        company.setLegalName("テストBP");
        when(bpCompanyMapper.selectById(10L)).thenReturn(company);
        when(bpPaymentMapper.selectCount(any())).thenReturn(1L);

        Exception exception = assertThrows(BusinessException.class, () -> {
            bpPaymentService.addLayer(payment);
        });
        assertEquals("error.bpPayment.duplicateLayer", exception.getMessage());
    }

    @Test
    void testAddLayer_ParentMismatchRejected() {
        BpPayment payment = new BpPayment();
        payment.setWorkRecordId(1L);
        payment.setLayerOrder(2);
        payment.setParentPaymentId(100L);
        payment.setBpCompanyId(10L);
        payment.setAmount(new BigDecimal("100000"));

        com.ses.entity.BpCompany company = new com.ses.entity.BpCompany();
        company.setId(10L);
        company.setLegalName("テストBP");
        when(bpCompanyMapper.selectById(10L)).thenReturn(company);
        when(bpPaymentMapper.selectCount(any())).thenReturn(0L);

        BpPayment parent = new BpPayment();
        parent.setId(100L);
        parent.setWorkRecordId(2L); // Different work record

        when(bpPaymentMapper.selectById(100L)).thenReturn(parent);

        Exception exception = assertThrows(BusinessException.class, () -> {
            bpPaymentService.addLayer(payment);
        });
        assertEquals("error.bpPayment.parentInvalid", exception.getMessage());
    }

    @Test
    void addLayer_金額未入力負値上限超過小数は400で拒否する() {
        for (BigDecimal invalid : new BigDecimal[]{null, new BigDecimal("-500"), BigDecimal.ZERO,
                new BigDecimal("999999999999999"), new BigDecimal("100.5")}) {
            BpPayment payment = new BpPayment();
            payment.setWorkRecordId(1L);
            payment.setLayerOrder(2);
            payment.setBpCompanyId(10L);
            payment.setAmount(invalid);
            BusinessException ex = assertThrows(BusinessException.class,
                    () -> bpPaymentService.addLayer(payment));
            assertEquals(400, ex.getCode());
        }
        verify(bpPaymentMapper, never()).insert(any(BpPayment.class));
    }

    @Test
    void addLayer_備考501文字と階層番号不正と支払済作成は400で拒否する() {
        BpPayment longRemarks = new BpPayment();
        longRemarks.setLayerOrder(2);
        longRemarks.setBpCompanyId(10L);
        longRemarks.setAmount(new BigDecimal("100000"));
        longRemarks.setRemarks("あ".repeat(501));
        assertEquals("error.bpPayment.remarksTooLong", assertThrows(BusinessException.class,
                () -> bpPaymentService.addLayer(longRemarks)).getMessage());

        BpPayment badLayer = new BpPayment();
        badLayer.setLayerOrder(0);
        badLayer.setBpCompanyId(10L);
        badLayer.setAmount(new BigDecimal("100000"));
        assertEquals("error.bpPayment.layerOrderInvalid", assertThrows(BusinessException.class,
                () -> bpPaymentService.addLayer(badLayer)).getMessage());

        BpPayment paid = new BpPayment();
        paid.setLayerOrder(2);
        paid.setBpCompanyId(10L);
        paid.setAmount(new BigDecimal("100000"));
        paid.setStatus("支払済");
        assertEquals("error.bpPayment.statusInvalid", assertThrows(BusinessException.class,
                () -> bpPaymentService.addLayer(paid)).getMessage());
        verify(bpPaymentMapper, never()).insert(any(BpPayment.class));
    }

    @Test
    void updateLayer_負の金額と備考501文字は400で拒否する() {
        BpPayment existing = new BpPayment();
        existing.setId(1L);
        existing.setStatus("未払");
        existing.setAmount(new BigDecimal("500000"));
        existing.setVersion(0);
        when(bpPaymentMapper.selectById(1L)).thenReturn(existing);

        BpPayment negative = new BpPayment();
        negative.setVersion(0);
        negative.setAmount(new BigDecimal("-1"));
        assertEquals(400, assertThrows(BusinessException.class,
                () -> bpPaymentService.updateLayer(1L, negative)).getCode());

        BpPayment longRemarks = new BpPayment();
        longRemarks.setVersion(0);
        longRemarks.setRemarks("あ".repeat(501));
        assertEquals("error.bpPayment.remarksTooLong", assertThrows(BusinessException.class,
                () -> bpPaymentService.updateLayer(1L, longRemarks)).getMessage());
        verify(bpPaymentMapper, never()).update(any(), any());
    }

    @Test
    void testGetTreeByWorkRecordId_MarginCalculation() {
        BpPayment p1 = new BpPayment();
        p1.setId(1L);
        p1.setWorkRecordId(1L);
        p1.setLayerOrder(1);
        p1.setAmount(new BigDecimal("1000000"));

        BpPayment p2 = new BpPayment();
        p2.setId(2L);
        p2.setWorkRecordId(1L);
        p2.setLayerOrder(2);
        p2.setAmount(new BigDecimal("800000"));
        p2.setParentPaymentId(1L);

        BpPayment p3 = new BpPayment();
        p3.setId(3L);
        p3.setWorkRecordId(1L);
        p3.setLayerOrder(3);
        p3.setAmount(new BigDecimal("700000"));
        p3.setParentPaymentId(2L);

        when(bpPaymentMapper.selectByWorkRecordIdOrderByLayer(1L)).thenReturn(Arrays.asList(p1, p2, p3));

        List<BpPaymentTreeDto> tree = bpPaymentService.getTreeByWorkRecordId(1L);

        assertEquals(1, tree.size());
        BpPaymentTreeDto root = tree.get(0);
        assertEquals(1L, root.getId());
        assertEquals(new BigDecimal("200000"), root.getMargin()); // 1000000 - 800000

        assertEquals(1, root.getChildren().size());
        BpPaymentTreeDto child = root.getChildren().get(0);
        assertEquals(2L, child.getId());
        assertEquals(new BigDecimal("100000"), child.getMargin()); // 800000 - 700000

        assertEquals(1, child.getChildren().size());
        BpPaymentTreeDto grandchild = child.getChildren().get(0);
        assertEquals(3L, grandchild.getId());
        assertEquals(new BigDecimal("700000"), grandchild.getMargin()); // 700000 - 0
    }

    @Test
    void testGetTreeByWorkRecordId_BackwardCompatibility() {
        // 既存の単層データ
        BpPayment p1 = new BpPayment();
        p1.setId(1L);
        p1.setWorkRecordId(1L);
        p1.setLayerOrder(1);
        p1.setAmount(new BigDecimal("500000"));

        when(bpPaymentMapper.selectByWorkRecordIdOrderByLayer(1L)).thenReturn(Collections.singletonList(p1));

        List<BpPaymentTreeDto> tree = bpPaymentService.getTreeByWorkRecordId(1L);
        assertEquals(1, tree.size());
        assertEquals(new BigDecimal("500000"), tree.get(0).getMargin());
        assertTrue(tree.get(0).getChildren().isEmpty());
    }

    @Test
    void updateLayer_支払済の金額変更は拒否する() {
        BpPayment existing = new BpPayment();
        existing.setId(1L);
        existing.setStatus("支払済");
        existing.setAmount(new BigDecimal("500000"));
        existing.setVersion(0);
        when(bpPaymentMapper.selectById(1L)).thenReturn(existing);

        BpPayment request = new BpPayment();
        request.setVersion(0);
        request.setAmount(new BigDecimal("400000"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> bpPaymentService.updateLayer(1L, request));

        assertEquals("error.bpPayment.paidAmountEdit", ex.getMessage());
        verify(bpPaymentMapper, never()).update(any(), any());
    }

    @Test
    void updateLayer_状態変更は専用API以外では拒否する() {
        BpPayment existing = new BpPayment();
        existing.setId(1L);
        existing.setStatus("未払");
        existing.setVersion(0);
        when(bpPaymentMapper.selectById(1L)).thenReturn(existing);

        BpPayment request = new BpPayment();
        request.setVersion(0);
        request.setStatus("支払済");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> bpPaymentService.updateLayer(1L, request));

        assertEquals("error.bpPayment.statusDedicatedApi", ex.getMessage());
    }

    @Test
    void updateLayer_自社負担行の金額変更は計上差替を依頼する() {
        // #1565低5: 未確認に戻すだけでは計上済みの原価が古いまま残るため、
        // syncRootBpAmount と同じく差替を依頼して止まった一覧に残す
        BpPayment existing = new BpPayment();
        existing.setId(1L);
        existing.setWorkRecordId(7L);
        existing.setStatus("未払");
        existing.setAmount(new BigDecimal("500000"));
        existing.setCompanyBearsPaymentFlag(1);
        existing.setTaxConfirmedFlag(1);
        existing.setVersion(0);
        com.ses.entity.WorkRecord workRecord = new com.ses.entity.WorkRecord();
        workRecord.setId(7L);
        workRecord.setWorkMonth("2026-08");
        when(bpPaymentMapper.selectById(1L)).thenReturn(existing);
        when(workRecordMapper.selectByIdForTenant(eq(7L), anyString())).thenReturn(workRecord);
        when(bpPaymentMapper.update(isNull(), any())).thenReturn(1);

        BpPayment request = new BpPayment();
        request.setVersion(0);
        request.setAmount(new BigDecimal("400000"));
        BpPayment result = bpPaymentService.updateLayer(1L, request);

        assertEquals(0, result.getTaxConfirmedFlag());
        verify(glAutoPostingService).enqueue(anyString(), isNull(),
                eq(com.ses.service.gl.GlAutoPostingService.SRC_BP_PAYMENT), eq(1L),
                eq(com.ses.service.gl.GlAutoPostingService.EVT_BP_ACCRUAL_REPLACE),
                eq(java.time.LocalDate.of(2026, 8, 31)), isNull(), any());
    }

    @Test
    void updateLayer_自社負担でない行と金額不変では計上差替を依頼しない() {
        BpPayment child = new BpPayment();
        child.setId(2L);
        child.setStatus("未払");
        child.setAmount(new BigDecimal("300000"));
        child.setCompanyBearsPaymentFlag(0);
        child.setVersion(0);
        when(bpPaymentMapper.selectById(2L)).thenReturn(child);
        when(bpPaymentMapper.update(isNull(), any())).thenReturn(1);

        BpPayment changed = new BpPayment();
        changed.setVersion(0);
        changed.setAmount(new BigDecimal("250000"));
        bpPaymentService.updateLayer(2L, changed);

        BpPayment same = new BpPayment();
        same.setVersion(0);
        same.setAmount(new BigDecimal("250000"));
        bpPaymentService.updateLayer(2L, same);

        verify(glAutoPostingService, never()).enqueue(anyString(), any(), anyString(), any(),
                anyString(), any(), any(), any());
    }

    /** #1696: 版なしは400、古い版は409で金額を上書きしない。 */
    @Test
    void updateLayer_版なし400古い版409() {
        BpPayment existing = new BpPayment();
        existing.setId(1L);
        existing.setStatus("未払");
        existing.setAmount(new BigDecimal("500000"));
        existing.setVersion(3);
        when(bpPaymentMapper.selectById(1L)).thenReturn(existing);

        BpPayment noVersion = new BpPayment();
        noVersion.setAmount(new BigDecimal("400000"));
        assertEquals(400, assertThrows(BusinessException.class,
                () -> bpPaymentService.updateLayer(1L, noVersion)).getCode());

        BpPayment stale = new BpPayment();
        stale.setVersion(2);
        stale.setAmount(new BigDecimal("400000"));
        assertEquals(409, assertThrows(BusinessException.class,
                () -> bpPaymentService.updateLayer(1L, stale)).getCode());
        verify(bpPaymentMapper, never()).update(any(), any());
    }

    @Test
    void deleteLayer_支払済は拒否する() {
        BpPayment existing = new BpPayment();
        existing.setId(1L);
        existing.setStatus("支払済");
        when(bpPaymentMapper.selectById(1L)).thenReturn(existing);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> bpPaymentService.deleteLayer(1L));

        assertEquals("error.bpPayment.paidDelete", ex.getMessage());
        verify(bpPaymentMapper, never()).deleteById(1L);
    }

    @Test
    void BPの読取更新削除はいずれも同じ勤怠scope守衛を通る() {
        BpPayment existing = new BpPayment();
        existing.setId(1L);
        existing.setWorkRecordId(7L);
        existing.setStatus("未払");
        existing.setAmount(new BigDecimal("500000"));
        existing.setVersion(0);
        com.ses.entity.WorkRecord workRecord = new com.ses.entity.WorkRecord();
        workRecord.setId(7L);
        workRecord.setWorkMonth("2026-07");

        when(bpPaymentMapper.selectById(1L)).thenReturn(existing);
        when(workRecordMapper.selectByIdForTenant(eq(7L), anyString())).thenReturn(workRecord);
        when(bpPaymentMapper.selectByWorkRecordIdOrderByLayer(7L)).thenReturn(Collections.emptyList());
        when(bpPaymentMapper.selectCount(any())).thenReturn(0L);
        when(bpPaymentMapper.update(isNull(), any())).thenReturn(1);

        bpPaymentService.getTreeByWorkRecordId(7L);
        BpPayment layerEdit = new BpPayment();
        layerEdit.setVersion(0);
        bpPaymentService.updateLayer(1L, layerEdit);
        bpPaymentService.deleteLayer(1L);

        verify(workRecordService, times(3)).assertAllowed(7L);
    }
}
