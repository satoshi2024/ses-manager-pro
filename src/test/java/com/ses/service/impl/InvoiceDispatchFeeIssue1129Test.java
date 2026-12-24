package com.ses.service.impl;

import com.ses.dto.InvoiceDetailDto;
import com.ses.entity.InvoiceItem;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #1129 派遣料金の品目・件名を4言語で言い分ける（PDF内容モデル）。 */
class InvoiceDispatchFeeIssue1129Test {

    private InvoiceItem item(int lineNo, String lineType, String itemName) {
        InvoiceItem item = new InvoiceItem();
        item.setLineNo(lineNo);
        item.setLineType(lineType);
        item.setItemName(itemName);
        item.setQuantity(BigDecimal.ONE);
        item.setUnit("式");
        item.setUnitPrice(new BigDecimal("900000"));
        item.setAmount(new BigDecimal("900000"));
        item.setTaxCategory("10");
        item.setEngineerDisplayName("Y.T");
        return item;
    }

    private InvoiceDetailDto mixedDetail() {
        InvoiceDetailDto detail = new InvoiceDetailDto();
        detail.setInvoiceNo("INV-202610-0003");
        detail.setBillingMonth("2026-10");
        detail.setSubject("2026年10月分 業務委託料・派遣料金");
        detail.setTotal(new BigDecimal("1980000"));
        detail.setItems(List.of(
                item(1, "BASE", "派遣料金（基本）"),
                item(2, "BASE", "SES業務委託料（基本）")));
        return detail;
    }

    @Test
    void 日本語は派遣料金と混在件名のまま() {
        var model = InvoicePdfServiceImpl.buildModel(mixedDetail(), null, null, null,
                InvoicePdfServiceImpl.Labels.defaults(Locale.JAPANESE), Locale.JAPANESE);
        assertEquals("2026年10月分 業務委託料・派遣料金", model.header().subject());
        assertTrue(model.rows().get(0).content().contains("派遣料金（基本）"));
        assertTrue(model.rows().get(1).content().contains("SES業務委託料（基本）"));
    }

    @Test
    void 英語は派遣料金と業務委託料を言い分ける() {
        var model = InvoicePdfServiceImpl.buildModel(mixedDetail(), null, null, null,
                InvoicePdfServiceImpl.Labels.defaults(Locale.ENGLISH), Locale.ENGLISH);
        assertEquals("2026-10 Service Fee / Staff Dispatch Fee", model.header().subject());
        assertTrue(model.rows().get(0).content().contains("Staff Dispatch Fee (Base)"),
                model.rows().get(0).content());
        assertTrue(model.rows().get(1).content().contains("SES Service Fee (Base)"),
                model.rows().get(1).content());
    }

    @Test
    void 中国語と韓国語も派遣料金を言い分ける() {
        var zh = InvoicePdfServiceImpl.buildModel(mixedDetail(), null, null, null,
                InvoicePdfServiceImpl.Labels.defaults(Locale.SIMPLIFIED_CHINESE),
                Locale.SIMPLIFIED_CHINESE);
        assertEquals("2026年10月 业务委托费、派遣费", zh.header().subject());
        assertTrue(zh.rows().get(0).content().contains("派遣费（基本）"), zh.rows().get(0).content());

        var ko = InvoicePdfServiceImpl.buildModel(mixedDetail(), null, null, null,
                InvoicePdfServiceImpl.Labels.defaults(Locale.KOREAN), Locale.KOREAN);
        assertEquals("2026년 10월 업무위탁료·인력공급료", ko.header().subject());
        assertTrue(ko.rows().get(0).content().contains("인력공급료(기본)"), ko.rows().get(0).content());
    }

    @Test
    void 派遣だけの件名は業務委託料にならない() {
        assertEquals("2026-10 Staff Dispatch Fee",
                InvoicePdfServiceImpl.localizeSubject("2026年10月分 派遣料金", Locale.ENGLISH));
        assertFalse(InvoicePdfServiceImpl.localizeSubject("2026年10月分 派遣料金", Locale.ENGLISH)
                .contains("Service Fee /"));
        // 手編集・顧客既定の件名は原文のまま
        assertEquals("2026年10月分 システム開発費",
                InvoicePdfServiceImpl.localizeSubject("2026年10月分 システム開発費", Locale.ENGLISH));
    }
}
