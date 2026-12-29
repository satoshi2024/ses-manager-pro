package com.ses.service.accounting.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.accounting.canonical.CanonicalPurchaseDeal;
import com.ses.entity.BpPayment;
import com.ses.entity.IntegrationConnection;
import com.ses.service.SystemConfigService;
import com.ses.service.accounting.BpPurchaseAmountResolver;
import com.ses.service.accounting.provider.FreeeAccountingProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #1565 BP仕入の送信内容の契約試験。fixture（10%・非課税・端数）にある
 * 税抜額・税率・端数設定から金額を解決し、freeeへ送る明細（税込amount・
 * tax_code・vat）が fixture の期待値と一致することを確かめる。
 * fixture の期待値を書き換えるとこの試験は失敗する。
 *
 * <p>税区分コードは #1565 の実測に基づく（課対仕入10%=136、非課仕入=37、
 * 課対売上10%=129。旧fixtureの21は5%・108は8%の区分だった）。
 * 非課税は現在のBP送信ガード（税率10%のみ）が止めるため、ここでは
 * 税額0・vat指定なしという金額契約だけを固定し、送信可能とは扱わない。</p>
 */
class FreeePurchaseDealContractFixtureTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private JsonNode fixture(String name) throws Exception {
        try (InputStream in = getClass().getResourceAsStream(
                "/fixtures/accounting/freee/" + name)) {
            assertThat(in).as("fixture %s が存在する", name).isNotNull();
            return objectMapper.readTree(in);
        }
    }

    private static BigDecimal decimalOrNull(JsonNode node) {
        return node == null || node.isNull() ? null : node.decimalValue();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "purchase_deal_taxable_10.json",
            "purchase_deal_non_taxable.json",
            "purchase_deal_fraction.json"})
    void bp仕入の送信明細がfixtureの期待値と一致する(String fixtureName) throws Exception {
        JsonNode fixture = fixture(fixtureName);
        JsonNode input = fixture.get("bp_payment");
        JsonNode mapping = fixture.get("mapping");
        JsonNode expected = fixture.get("expected_request_detail");

        BpPayment bp = new BpPayment();
        bp.setAmount(decimalOrNull(input.get("amount_tax_exclusive")));
        bp.setTaxRate(new BigDecimal(input.get("tax_rate").asText()));
        bp.setTaxAmount(decimalOrNull(input.get("tax_amount")));
        bp.setTaxInclusiveAmount(decimalOrNull(input.get("tax_inclusive_amount")));
        bp.setTaxAmountFromInvoice(input.get("tax_amount_from_invoice").asBoolean() ? 1 : 0);

        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getDecimal(eq("billing.tax-rate"), any())).thenReturn(new BigDecimal("0.10"));
        when(config.getString(eq("billing.tax-rounding-mode"), any()))
                .thenReturn(input.get("rounding_mode").asText());
        var amounts = new BpPurchaseAmountResolver(config).resolve(bp);

        assertThat(amounts.taxAmount())
                .isEqualByComparingTo(fixture.get("expected_tax_amount").decimalValue());
        assertThat(amounts.taxInclusiveAmount())
                .isEqualByComparingTo(expected.get("amount").decimalValue());

        String taxCode = mapping.get("tax_code").asText();
        CanonicalPurchaseDeal purchase = CanonicalPurchaseDeal.builder()
                .bpPaymentId(9001L)
                .bpCompanyCode("BP-FIXTURE")
                .partnerExternalId(String.valueOf(mapping.get("partner_id").asLong()))
                .bpCompanyName("虚構BP会社")
                .issueDate(LocalDate.of(2026, 8, 31))
                .dueDate(LocalDate.of(2026, 9, 30))
                .amount(amounts.taxInclusiveAmount())
                .taxExclusiveAmount(amounts.taxExclusiveAmount())
                .taxAmount(amounts.taxAmount())
                .vat(PurchaseExpensePaymentIntegrationServiceImpl.vatToSend(taxCode, amounts.taxAmount()))
                .taxRate(amounts.taxRate())
                .accountItemCode(String.valueOf(mapping.get("account_item_id").asLong()))
                .taxCode(taxCode)
                .remarks("BP外注費: fixture")
                .build();

        IntegrationConnection connection = new IntegrationConnection();
        connection.setExternalCompanyId(99999L);
        FreeeAccountingProvider provider = new FreeeAccountingProvider(null, null, objectMapper);
        Object request = ReflectionTestUtils.invokeMethod(provider,
                "buildPurchaseDealRequest", connection, purchase);
        JsonNode detail = objectMapper.valueToTree(request).get("details").get(0);

        assertThat(detail.get("account_item_id").asLong())
                .isEqualTo(expected.get("account_item_id").asLong());
        assertThat(detail.get("tax_code").asInt()).isEqualTo(expected.get("tax_code").asInt());
        assertThat(detail.get("amount").asLong()).isEqualTo(expected.get("amount").asLong());
        if (expected.get("vat").isNull()) {
            // 税の無い区分でvatを指定するとfreeeが400を返すため、項目自体を送らない
            assertThat(detail.has("vat")).isFalse();
        } else {
            assertThat(detail.get("vat").asLong()).isEqualTo(expected.get("vat").asLong());
        }
    }

    @Test
    void 売上と税区分の既存fixtureは実測した10パーセントのコードを使う() throws Exception {
        for (String name : new String[]{"deals_post_200.json", "deals_get_200.json"}) {
            JsonNode detail = fixture(name).get("deal").get("details").get(0);
            // 課対売上10%=129（21は5%の区分）。税込1,100,000円・税額100,000円と整合する
            assertThat(detail.get("tax_code").asInt()).as(name).isEqualTo(129);
            assertThat(detail.get("amount").asLong() - detail.get("vat").asLong())
                    .as(name).isEqualTo(1_000_000L);
        }

        JsonNode taxes = fixture("taxes_companies_200.json").get("taxes");
        assertThat(taxes).hasSize(2);
        assertThat(taxes.get(0).get("code").asInt()).isEqualTo(129);
        assertThat(taxes.get(0).get("name_ja").asText()).isEqualTo("課対売上10%");
        assertThat(taxes.get(1).get("code").asInt()).isEqualTo(136);
        assertThat(taxes.get(1).get("name_ja").asText()).isEqualTo("課対仕入10%");

        JsonNode accountItems = fixture("account_items_200.json").get("account_items");
        assertThat(accountItems.get(0).get("default_tax_code").asInt()).isEqualTo(129);
        assertThat(accountItems.get(1).get("default_tax_code").asInt()).isEqualTo(136);
        assertThat(accountItems.get(2).get("default_tax_code").asInt()).isEqualTo(136);
    }
}
