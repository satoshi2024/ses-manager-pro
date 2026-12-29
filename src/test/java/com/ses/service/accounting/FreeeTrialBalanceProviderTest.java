package com.ses.service.accounting;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.accounting.TokenSnapshot;
import com.ses.dto.accounting.canonical.CanonicalTrialBalance;
import com.ses.entity.IntegrationConnection;
import com.ses.service.accounting.provider.FreeeAccountingProvider;
import com.ses.service.integration.IntegrationConnectionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * freee 試算表取得（#1574）の fixture 試験。実 freee へは接続しない（架空の数字）。
 */
class FreeeTrialBalanceProviderTest {

    private RestTemplate restTemplate;
    private MockRestServiceServer mockServer;
    private FreeeAccountingProvider provider;
    private IntegrationConnection connection;

    @BeforeEach
    void setUp() {
        restTemplate = new RestTemplate();
        mockServer = MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();
        IntegrationConnectionService connectionService = mock(IntegrationConnectionService.class);
        connection = IntegrationConnection.builder()
                .id(11L).tenantId("default").provider("freee").product("accounting")
                .externalCompanyId(99001L).status("CONNECTED").build();
        when(connectionService.getById(11L)).thenReturn(connection);
        when(connectionService.getTokenSnapshot(11L)).thenReturn(TokenSnapshot.builder()
                .accessToken("fixture-token").refreshToken("fixture-refresh")
                .tokenVersion(1).connectionId(11L).build());
        provider = new FreeeAccountingProvider(restTemplate, connectionService, new ObjectMapper());
        ReflectionTestUtils.setField(provider, "apiBaseUrl", "https://api.freee.co.jp");
    }

    private static String fixture(String name) throws IOException {
        return new ClassPathResource("fixtures/accounting/freee/" + name)
                .getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void trialBsとtrialPlを日付範囲で取り科目行だけを返す() throws IOException {
        // breakdown_display_type は account_item_display_type=group の時だけ指定でき、
        // 既定（account_item）との組み合わせは validation error になる（PR #1586 review）。
        // 科目単位は account_item_display_type=account_item で指定する。
        mockServer.expect(requestTo(org.hamcrest.Matchers.containsString("/api/1/reports/trial_bs")))
                .andExpect(requestTo(org.hamcrest.Matchers.containsString("company_id=99001")))
                .andExpect(requestTo(org.hamcrest.Matchers.containsString("start_date=2026-08-01")))
                .andExpect(requestTo(org.hamcrest.Matchers.containsString("end_date=2026-08-31")))
                .andExpect(requestTo(org.hamcrest.Matchers.containsString("account_item_display_type=account_item")))
                .andExpect(requestTo(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("breakdown_display_type"))))
                .andRespond(withSuccess(fixture("trial_bs_200.json"), MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo(org.hamcrest.Matchers.containsString("/api/1/reports/trial_pl")))
                .andExpect(requestTo(org.hamcrest.Matchers.containsString("account_item_display_type=account_item")))
                .andExpect(requestTo(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("breakdown_display_type"))))
                .andRespond(withSuccess(fixture("trial_pl_200.json"), MediaType.APPLICATION_JSON));

        CanonicalTrialBalance result = provider.fetchTrialBalance(
                connection, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31));

        // 分類合計行（account_item_id 無し）は除かれ、BS 3科目 + PL 1科目
        assertThat(result.getRows()).hasSize(4);
        assertThat(result.getRows()).extracting(CanonicalTrialBalance.Row::getAccountItemName)
                .containsExactly("普通預金", "資本金", "仮受消費税等", "売上高");
        assertThat(result.getRows().get(0).getOpeningBalance()).isEqualByComparingTo("1000000");
        assertThat(result.getRows().get(0).getDebitAmount()).isEqualByComparingTo("110000");
        assertThat(result.getRows().get(0).getClosingBalance()).isEqualByComparingTo("1110000");
        // PL 側が up_to_date=false なら全体も最新ではない（理由つき）
        assertThat(result.isUpToDate()).isFalse();
        assertThat(result.getUpToDateReasons()).contains("depreciation_creating");
        mockServer.verify();
    }

    @Test
    void 通信失敗は例外になり応答本文を含まない() {
        mockServer.expect(requestTo(org.hamcrest.Matchers.containsString("/api/1/reports/trial_bs")))
                .andRespond(withServerError().body("{\"message\":\"internal detail\"}"));

        assertThatThrownBy(() -> provider.fetchTrialBalance(
                connection, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31)))
                .isInstanceOf(RuntimeException.class)
                .hasMessageNotContaining("internal detail");
    }
}
