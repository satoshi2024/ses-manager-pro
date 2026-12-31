package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.payroll.FreeeConnectionStatusDto;
import com.ses.entity.FreeeConnection;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.FreeeConnectionMapper;
import com.ses.mapper.FreeeEmployeeLinkMapper;
import com.ses.service.FreeeIntegrationService;
import com.ses.test.ProductionHttpMessageConverters;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * HFP-01-003: OAuth/company検証/refresh/revoke/接続状態の公式契約test。
 *
 * <ul>
 *   <li>認可URLは公式host＋prompt=select_company、scopeなし（AC01）</li>
 *   <li>callback成功でtoken POST 1回・users/me 1回・company_id保存（AC02/AC03）</li>
 *   <li>認可失敗・company不一致・self_onlyは接続を保存せず既存接続を守る（AC03）</li>
 *   <li>refresh: lock後再確認で外部呼出し0回、rotation保存、invalid_grant→REAUTH_REQUIRED、refresh_token欠落→REAUTH（AC04 / S15-P1-02）</li>
 *   <li>revoke: 成功/既失効/片方timeoutでlocal保持（AC05）</li>
 *   <li>状態機械: DISCONNECTED/CONNECTED/REAUTH_REQUIRED/MISCONFIGURED（R03）</li>
 * </ul>
 */
@DisplayName("HFP-01-003 OAuth/接続lifecycle")
class FreeeOAuthContractTest {

    private static final String OAUTH_BASE = "https://accounts.secure.freee.co.jp/public_api";
    private static final String HR_BASE = "https://api.freee.co.jp/hr";

    private FreeeConnectionMapper connectionMapper;
    private FreeeEmployeeLinkMapper linkMapper;
    private EngineerMapper engineerMapper;
    private RestTemplate restTemplate;
    private MockRestServiceServer server;
    private FreeeIntegrationServiceImpl service;

    @BeforeEach
    void setUp() throws Exception {
        connectionMapper = mock(FreeeConnectionMapper.class);
        linkMapper = mock(FreeeEmployeeLinkMapper.class);
        engineerMapper = mock(EngineerMapper.class);
        restTemplate = ProductionHttpMessageConverters.restTemplate();
        server = MockRestServiceServer.bindTo(restTemplate).build();
        ApplicationContext applicationContext = mock(ApplicationContext.class);
        service = new FreeeIntegrationServiceImpl(connectionMapper, linkMapper, engineerMapper,
                restTemplate, applicationContext);
        ReflectionTestUtils.setField(service, "apiBase", "https://api.freee.co.jp");
        ReflectionTestUtils.setField(service, "oauthBase", OAUTH_BASE);
        ReflectionTestUtils.setField(service, "hrApiBase", HR_BASE);
        ReflectionTestUtils.setField(service, "clientId", "fixture-client-id");
        ReflectionTestUtils.setField(service, "clientSecret", "fixture-client-secret");
        ReflectionTestUtils.setField(service, "redirectUri", "http://localhost:8080/integrations/freee/callback");
        ReflectionTestUtils.setField(service, "encryptionKey", "change-me-change-me-change-me-1234");
        ReflectionTestUtils.setField(service, "accountingEncryptionKey", "change-me-change-me-change-me-1234");
        ReflectionTestUtils.setField(service, "activeProfile", "test");
        when(applicationContext.getBean(FreeeIntegrationService.class)).thenReturn(service);

        when(linkMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(engineerMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(engineerMapper.selectById(any())).thenReturn(new com.ses.entity.Engineer());
    }

    private String encrypt(String plain) throws Exception {
        Method m = FreeeIntegrationServiceImpl.class.getDeclaredMethod("encrypt", String.class);
        m.setAccessible(true);
        return (String) m.invoke(service, plain);
    }

    private String fixture(String name) throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/freee/" + name)) {
            if (in == null) {
                throw new IllegalStateException("fixture not found: /freee/" + name);
            }
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private FreeeConnection connectedRow() throws Exception {
        FreeeConnection c = new FreeeConnection();
        c.setId(1L);
        c.setCompanyId(123L);
        c.setCompanyName("テスト事業所");
        c.setAccessTokenEncrypted(encrypt("fixture-access-token"));
        c.setRefreshTokenEncrypted(encrypt("fixture-refresh-token"));
        c.setTokenExpiresAt(LocalDateTime.now().plusHours(1));
        c.setConnectionStatus("CONNECTED");
        return c;
    }

    private void stubLatestRow(FreeeConnection row) {
        when(connectionMapper.selectOne(any())).thenReturn(row);
        when(connectionMapper.selectLatestForUpdate()).thenReturn(row);
        // #1717: リース獲得・確定・再認証遷移・接続し直し保存のCASは既定で成功させる
        when(connectionMapper.claimRefreshLeaseCas(any(), anyInt(), any(), any(), any())).thenReturn(1);
        when(connectionMapper.commitRefreshTokenCas(any(), anyInt(), any(), any(), any(), any(), any()))
                .thenReturn(1);
        when(connectionMapper.markReauthRequiredCas(any(), anyInt(), any(), any())).thenReturn(1);
        when(connectionMapper.saveReconnectCas(any(), anyInt(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
    }

    private void stubSuccessCallback() throws Exception {
        server.expect(once(), requestTo(OAUTH_BASE + "/token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(fixture("token-success.json"), MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(HR_BASE + "/api/v1/users/me"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(fixture("users-me-company-admin.json"), MediaType.APPLICATION_JSON));
    }

    // ============ 認可URL / 設定 ============

    @Test
    @DisplayName("認可URLは公式host・prompt=select_company・scopeなし（AC01）")
    void authorizationUrlは公式契約どおりである() {
        String url = service.authorizationUrl("state-abc");
        assertTrue(url.startsWith(OAUTH_BASE + "/authorize?"));
        assertTrue(url.contains("response_type=code"));
        assertTrue(url.contains("client_id=fixture-client-id"));
        assertTrue(url.contains("redirect_uri="));
        assertTrue(url.contains("state=state-abc"));
        assertTrue(url.contains("prompt=select_company"));
        assertFalse(url.contains("scope"), "公式根拠のないscopeを送ってはならない: " + url);
    }

    @Test
    @DisplayName("設定不足時は認可開始を拒否し状態はMISCONFIGURED（R03）")
    void config未設定はMISCONFIGUREDになる() {
        ReflectionTestUtils.setField(service, "clientId", "");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.authorizationUrl("state-abc"));
        assertEquals("error.payroll.configIncomplete", ex.getMessage());
        FreeeConnectionStatusDto dto = service.connectionStatus();
        assertEquals("MISCONFIGURED", dto.getStatus());
        assertFalse(dto.isConnected());
    }

    @Test
    @DisplayName("prodでclient-id設定時は一式検証、URLはHTTPS公式host必須（design §3）")
    void prod設定検証が効く() throws Exception {
        Method m = FreeeIntegrationServiceImpl.class.getDeclaredMethod("validateConfig");
        m.setAccessible(true);
        ReflectionTestUtils.setField(service, "activeProfile", "prod");

        // client-id設定＋URL不正（非公式host）→ 失敗
        ReflectionTestUtils.setField(service, "oauthBase", "https://evil.example.com/public_api");
        ReflectionTestUtils.setField(service, "redirectUri", "https://ses.example.com/integrations/freee/callback");
        ReflectionTestUtils.setField(service, "encryptionKey", "prod-key-not-change-me-1234567890");
        ReflectionTestUtils.setField(service, "accountingEncryptionKey", "prod-key-not-change-me-1234567890");
        java.lang.reflect.InvocationTargetException ex1 =
                assertThrows(java.lang.reflect.InvocationTargetException.class, () -> m.invoke(service));
        assertTrue(ex1.getCause() instanceof IllegalStateException
                        && ex1.getCause().getMessage().contains("公式host"),
                "URL検証メッセージ: " + ex1.getCause().getMessage());

        // URLを公式へ戻してもsecret未設定 → 一式検証で失敗
        ReflectionTestUtils.setField(service, "oauthBase", "https://accounts.secure.freee.co.jp/public_api");
        ReflectionTestUtils.setField(service, "clientSecret", "");
        java.lang.reflect.InvocationTargetException ex2 =
                assertThrows(java.lang.reflect.InvocationTargetException.class, () -> m.invoke(service));
        assertTrue(ex2.getCause() instanceof IllegalStateException
                        && ex2.getCause().getMessage().contains("client-secret"),
                "一式検証メッセージ: " + ex2.getCause().getMessage());

        // 全部そろえば起動可能
        ReflectionTestUtils.setField(service, "clientSecret", "fixture-client-secret");
        m.invoke(service); // 例外なし
    }

    @Test
    @DisplayName("prodでfreee連携が無効ならclient設定が無くても起動可能（MISCONFIGURED運用。FINAL-FIX）")
    void prodでfreee無効ならclient設定未設定でも起動を妨げない() throws Exception {
        Method m = FreeeIntegrationServiceImpl.class.getDeclaredMethod("validateConfig");
        m.setAccessible(true);
        ReflectionTestUtils.setField(service, "activeProfile", "prod");
        ReflectionTestUtils.setField(service, "enabled", false);
        ReflectionTestUtils.setField(service, "clientId", "");
        ReflectionTestUtils.setField(service, "clientSecret", "");
        ReflectionTestUtils.setField(service, "redirectUri", "");
        ReflectionTestUtils.setField(service, "oauthBase", "https://accounts.secure.freee.co.jp/public_api");
        ReflectionTestUtils.setField(service, "hrApiBase", "https://api.freee.co.jp/hr");
        ReflectionTestUtils.setField(service, "apiBase", "https://api.freee.co.jp");
        m.invoke(service); // 例外なし
        assertEquals("MISCONFIGURED", service.connectionStatus().getStatus());
    }

    @Test
    @DisplayName("prodでfreee連携が有効ならclient-id未設定で起動を止める（FINAL-FIX）")
    void prodでfreee有効ならclientId未設定は起動を止める() throws Exception {
        Method m = FreeeIntegrationServiceImpl.class.getDeclaredMethod("validateConfig");
        m.setAccessible(true);
        ReflectionTestUtils.setField(service, "activeProfile", "prod");
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "clientId", "");
        ReflectionTestUtils.setField(service, "oauthBase", "https://accounts.secure.freee.co.jp/public_api");
        ReflectionTestUtils.setField(service, "hrApiBase", "https://api.freee.co.jp/hr");
        ReflectionTestUtils.setField(service, "apiBase", "https://api.freee.co.jp");
        java.lang.reflect.InvocationTargetException ex =
                assertThrows(java.lang.reflect.InvocationTargetException.class, () -> m.invoke(service));
        assertTrue(ex.getCause() instanceof IllegalStateException
                        && ex.getCause().getMessage().contains("freee.enabled=true"),
                "一式検証メッセージ: " + ex.getCause().getMessage());
    }

    @Test
    @DisplayName("freee連携が無効なら、client設定が揃っていても認可を開始せず状態はMISCONFIGURED（FINAL-FIX）")
    void freee無効ならclient設定が揃っていても認可を開始しない() {
        ReflectionTestUtils.setField(service, "enabled", false);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.authorizationUrl("state-abc"));
        assertEquals("error.payroll.configIncomplete", ex.getMessage());
        assertEquals("MISCONFIGURED", service.connectionStatus().getStatus());
    }

    // ============ callback / company検証 ============

    @Test
    @DisplayName("callback成功: token POST 1回 + users/me 1回 + company_id保存（AC02/AC03）")
    void callback成功で接続が確定する() throws Exception {
        stubSuccessCallback();

        service.handleCallback("fixture-code", "fixture-state", 7L);
        server.verify();

        ArgumentCaptor<FreeeConnection> captor = ArgumentCaptor.forClass(FreeeConnection.class);
        verify(connectionMapper).insert(captor.capture());
        FreeeConnection saved = captor.getValue();
        assertEquals(123L, saved.getCompanyId());
        assertEquals("テスト事業所", saved.getCompanyName());
        assertEquals("CONNECTED", saved.getConnectionStatus());
        assertEquals(7L, saved.getConnectedBy());
    }

    @Test
    @DisplayName("token交換が4xxなら接続を保存しない（既存接続も守る）（AC02）")
    void token交換失敗は接続を保存しない() throws Exception {
        FreeeConnection existing = connectedRow();
        stubLatestRow(existing);
        server.expect(once(), requestTo(OAUTH_BASE + "/token"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.BAD_REQUEST));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.handleCallback("fixture-code", "fixture-state", 7L));
        assertEquals("error.payroll.oauthFailed", ex.getMessage());
        verify(connectionMapper, never()).insert(any(com.ses.entity.FreeeConnection.class));
        verify(connectionMapper, never()).updateById(any(com.ses.entity.FreeeConnection.class));
    }

    @Test
    @DisplayName("token応答にcompany_idが無ければ（事業所未選択の認可）users/meを呼ばず接続しない")
    void company_id欠落は接続しない() throws Exception {
        server.expect(once(), requestTo(OAUTH_BASE + "/token"))
                .andRespond(withSuccess("{\"access_token\":\"fixture-access-token\","
                        + "\"refresh_token\":\"fixture-refresh-token\",\"expires_in\":21600}",
                        MediaType.APPLICATION_JSON));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.handleCallback("fixture-code", "fixture-state", 7L));
        assertEquals("error.payroll.oauthFailed", ex.getMessage());
        server.verify(); // users/meへ進まない
        verify(connectionMapper, never()).insert(any(com.ses.entity.FreeeConnection.class));
    }

    @Test
    @DisplayName("exchangeAuthorizationCode: 保存せずtoken・期限・company_idを返す（会計接続と共通）")
    void code交換は保存せず結果を返す() throws Exception {
        server.expect(once(), requestTo(OAUTH_BASE + "/token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(fixture("token-success.json"), MediaType.APPLICATION_JSON));

        com.ses.dto.freee.FreeeTokenGrant grant = service.exchangeAuthorizationCode("fixture-code");
        server.verify();
        assertEquals("fixture-access-token", grant.accessToken());
        assertEquals("fixture-refresh-token", grant.refreshToken());
        assertEquals(3600L, grant.expiresIn());
        assertEquals(123L, grant.companyId());
        assertFalse(grant.toString().contains("fixture-access-token"), "toStringへtokenを出さない");
        verify(connectionMapper, never()).insert(any(com.ses.entity.FreeeConnection.class));
        verify(connectionMapper, never()).updateById(any(com.ses.entity.FreeeConnection.class));
    }

    @Test
    @DisplayName("HR users/meが403（人事労務の権限なし）なら権限不足として接続しない")
    void hr_users_meの403は権限不足() throws Exception {
        server.expect(once(), requestTo(OAUTH_BASE + "/token"))
                .andRespond(withSuccess(fixture("token-success.json"), MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(HR_BASE + "/api/v1/users/me"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.FORBIDDEN));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.handleCallback("fixture-code", "fixture-state", 7L));
        assertEquals("error.payroll.permissionDenied", ex.getMessage());
        verify(connectionMapper, never()).insert(any(com.ses.entity.FreeeConnection.class));
    }

    @Test
    @DisplayName("users/meでcompany_adminでない事業所は接続不可（AC03）")
    void self_onlyはcompanyNotAdminで接続しない() throws Exception {
        server.expect(once(), requestTo(OAUTH_BASE + "/token"))
                .andRespond(withSuccess(fixture("token-success.json"), MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(HR_BASE + "/api/v1/users/me"))
                .andRespond(withSuccess(fixture("users-me-self-only.json"), MediaType.APPLICATION_JSON));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.handleCallback("fixture-code", "fixture-state", 7L));
        assertEquals("error.payroll.companyNotAdmin", ex.getMessage());
        verify(connectionMapper, never()).insert(any(com.ses.entity.FreeeConnection.class));
    }

    @Test
    @DisplayName("users/meに選択事業所が無ければcompanyMismatch（AC03）")
    void company不一致は接続しない() throws Exception {
        server.expect(once(), requestTo(OAUTH_BASE + "/token"))
                .andRespond(withSuccess("{\"access_token\":\"fixture-access-token\","
                        + "\"refresh_token\":\"fixture-refresh-token\",\"expires_in\":3600,\"company_id\":999}",
                        MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(HR_BASE + "/api/v1/users/me"))
                .andRespond(withSuccess(fixture("users-me-company-admin.json"), MediaType.APPLICATION_JSON));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.handleCallback("fixture-code", "fixture-state", 7L));
        assertEquals("error.payroll.companyMismatch", ex.getMessage());
        verify(connectionMapper, never()).insert(any(com.ses.entity.FreeeConnection.class));
    }

    // ============ 接続状態 ============

    @Test
    @DisplayName("接続状態はrow存在ではなく内容から判定する（R03-2）")
    void connectionStatusは内容から判定する() throws Exception {
        // rowなし → DISCONNECTED
        when(connectionMapper.selectOne(any())).thenReturn(null);
        assertEquals("DISCONNECTED", service.connectionStatus().getStatus());
        assertFalse(service.connected());

        // company_id欠落 → MISCONFIGURED
        FreeeConnection noCompany = connectedRow();
        noCompany.setCompanyId(null);
        stubLatestRow(noCompany);
        assertEquals("MISCONFIGURED", service.connectionStatus().getStatus());
        assertFalse(service.connected());

        // REAUTH_REQUIRED
        FreeeConnection reauth = connectedRow();
        reauth.setConnectionStatus("REAUTH_REQUIRED");
        stubLatestRow(reauth);
        FreeeConnectionStatusDto dto = service.connectionStatus();
        assertEquals("REAUTH_REQUIRED", dto.getStatus());
        assertFalse(dto.isConnected());
        assertEquals("テスト事業所", dto.getCompanyName());

        // 正常 → CONNECTED
        stubLatestRow(connectedRow());
        FreeeConnectionStatusDto ok = service.connectionStatus();
        assertEquals("CONNECTED", ok.getStatus());
        assertTrue(ok.isConnected());
        assertTrue(service.connected());
    }

    // ============ refresh ============

    @Test
    @DisplayName("refresh: lock後再確認で有効期限に余裕があれば外部refreshしない（AC04）")
    void refreshは有効期限内なら外部呼出ししない() throws Exception {
        stubLatestRow(connectedRow()); // 1時間後まで有効
        service.refresh();
        // 期待なしなので、外部呼び出しがあればMockRestServiceServerが失敗させる
    }

    @Test
    @DisplayName("freee連携が無効なら、期限切れの接続行が残っていてもtoken endpointへ空のclient設定を送らず状態も変えない（FINAL-FIX P3-1）")
    void freee無効ならrefreshと失効はtoken_endpointを呼ばず行と状態を変えない() throws Exception {
        ReflectionTestUtils.setField(service, "enabled", false);
        ReflectionTestUtils.setField(service, "clientId", "");
        ReflectionTestUtils.setField(service, "clientSecret", "");
        FreeeConnection expired = connectedRow();
        expired.setTokenExpiresAt(LocalDateTime.now().minusMinutes(1));
        stubLatestRow(expired);

        BusinessException refresh = assertThrows(BusinessException.class, () -> service.refresh());
        assertEquals("error.payroll.configIncomplete", refresh.getMessage());
        BusinessException forced = assertThrows(BusinessException.class, () -> service.refreshForced());
        assertEquals("error.payroll.configIncomplete", forced.getMessage());
        assertThrows(BusinessException.class, () -> service.disconnect());

        // 期待を置いていないため、token endpoint への要求があれば MockRestServiceServer が失敗させる
        server.verify();
        verify(connectionMapper, never()).updateById(any(FreeeConnection.class));
        verify(connectionMapper, never()).deleteById(any(Long.class));
    }

    @Test
    @DisplayName("refresh: 新refresh tokenへrotation保存され外部使用は1回（AC04）")
    void refreshはrotation保存する() throws Exception {
        FreeeConnection expired = connectedRow();
        expired.setTokenExpiresAt(LocalDateTime.now().minusMinutes(1));
        stubLatestRow(expired);

        server.expect(once(), requestTo(OAUTH_BASE + "/token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"access_token\":\"fixture-access-token-2\","
                        + "\"refresh_token\":\"fixture-refresh-token-2\",\"expires_in\":3600}",
                        MediaType.APPLICATION_JSON));

        service.refresh();
        server.verify();

        // #1717: 確定Fencing CASで新トークンが暗号化保存される（復号して確認）
        ArgumentCaptor<String> accessCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> refreshCaptor = ArgumentCaptor.forClass(String.class);
        verify(connectionMapper).commitRefreshTokenCas(any(), anyInt(), any(),
                accessCaptor.capture(), refreshCaptor.capture(), any(), any());
        Method decrypt = FreeeIntegrationServiceImpl.class.getDeclaredMethod("decrypt", String.class);
        decrypt.setAccessible(true);
        assertEquals("fixture-access-token-2", decrypt.invoke(service, accessCaptor.getValue()));
        assertEquals("fixture-refresh-token-2", decrypt.invoke(service, refreshCaptor.getValue()));
    }

    @Test
    @DisplayName("refresh: invalid_grantはREAUTH_REQUIREDへ遷移し失敗する（AC04）")
    void refreshのinvalid_grantはREAUTH_REQUIREDになる() throws Exception {
        FreeeConnection expired = connectedRow();
        expired.setTokenExpiresAt(LocalDateTime.now().minusMinutes(1));
        stubLatestRow(expired);

        server.expect(once(), requestTo(OAUTH_BASE + "/token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(org.springframework.http.HttpStatus.BAD_REQUEST)
                        .body(fixture("token-invalid-grant.json")).contentType(MediaType.APPLICATION_JSON));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.refresh());
        assertEquals("error.payroll.reauthRequired", ex.getMessage());

        // #1717: 版・リース照合付きCASでREAUTH_REQUIREDへ遷移する
        verify(connectionMapper).markReauthRequiredCas(any(), anyInt(), any(), any());
    }

    @Test
    @DisplayName("refresh: 応答にrefresh_tokenが無い場合は旧tokenへフォールバックせずREAUTH（S15-P1-02）")
    void refreshのrefresh_token欠落はREAUTHになる() throws Exception {
        FreeeConnection expired = connectedRow();
        expired.setTokenExpiresAt(LocalDateTime.now().minusMinutes(1));
        stubLatestRow(expired);

        server.expect(once(), requestTo(OAUTH_BASE + "/token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"access_token\":\"fixture-access-token-2\",\"expires_in\":3600}",
                        MediaType.APPLICATION_JSON));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.refresh());
        assertEquals("error.payroll.reauthRequired", ex.getMessage());

        verify(connectionMapper).markReauthRequiredCas(any(), anyInt(), any(), any());
        // access/refresh の token 書戻しは行われない（欠落時 fail-closed）
        verify(connectionMapper, never()).commitRefreshTokenCas(any(), anyInt(), any(), any(), any(), any(), any());
    }

    // ============ revoke / disconnect ============

    @Test
    @DisplayName("revoke: access/refresh双方へ失効要求し成功後に削除（AC05）")
    void revoke成功で接続を削除する() throws Exception {
        stubLatestRow(connectedRow());
        server.expect(once(), requestTo(OAUTH_BASE + "/revoke"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(OAUTH_BASE + "/revoke"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        service.disconnect();
        server.verify();
        verify(connectionMapper).deleteById(1L);
    }

    @Test
    @DisplayName("revoke: 既に無効(invalid_grant)なら成功扱いで削除（AC05）")
    void revokeの既失効は成功扱い() throws Exception {
        stubLatestRow(connectedRow());
        server.expect(once(), requestTo(OAUTH_BASE + "/revoke"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.BAD_REQUEST)
                        .body(fixture("token-invalid-grant.json")).contentType(MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(OAUTH_BASE + "/revoke"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        service.disconnect();
        server.verify();
        verify(connectionMapper).deleteById(1L);
    }

    @Test
    @DisplayName("revoke: 片方timeoutなら削除せず再実行可能な状態を保つ（AC05）")
    void revokeの一時障害はlocalRowを残す() throws Exception {
        stubLatestRow(connectedRow());
        server.expect(once(), requestTo(OAUTH_BASE + "/revoke"))
                .andRespond(request -> {
                    throw new org.springframework.web.client.ResourceAccessException("Connect timed out");
                });

        BusinessException ex = assertThrows(BusinessException.class, () -> service.disconnect());
        assertEquals("error.payroll.revokeFailed", ex.getMessage());
        verify(connectionMapper, never()).deleteById(any(Long.class));
    }

    @Test
    @DisplayName("revoke: 5xxは削除せずBusinessException（AC05）")
    void revokeの5xxは削除しない() throws Exception {
        stubLatestRow(connectedRow());
        server.expect(once(), requestTo(OAUTH_BASE + "/revoke"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.BAD_GATEWAY));

        assertThrows(BusinessException.class, () -> service.disconnect());
        verify(connectionMapper, never()).deleteById(any(Long.class));
    }

    // ============ 秘密非出力 ============

    @Test
    @DisplayName("refresh失敗ログにtoken/秘密が出力されない")
    void refresh失敗のログに秘密を含まない() throws Exception {
        FreeeConnection expired = connectedRow();
        expired.setTokenExpiresAt(LocalDateTime.now().minusMinutes(1));
        stubLatestRow(expired);
        server.expect(once(), requestTo(OAUTH_BASE + "/token"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR));

        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(FreeeIntegrationServiceImpl.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThrows(BusinessException.class, () -> service.refresh());
        } finally {
            logger.detachAppender(appender);
        }
        boolean leaked = appender.list.stream()
                .flatMap(e -> java.util.Arrays.stream(e.getFormattedMessage().split("\\s+")))
                .anyMatch(w -> w.contains("fixture-access-token") || w.contains("fixture-refresh-token")
                        || w.contains("fixture-client-secret"));
        assertFalse(leaked, "秘密がログへ出力されました: " + appender.list);
    }

    // ============ #1717 複数台トークン更新 ============

    @Test
    @DisplayName("#1717: 401の観測版よりDBが新しければ強制refreshで外部呼出ししない")
    void refreshForcedは観測版より新しければ外部呼出ししない() throws Exception {
        FreeeConnection row = connectedRow();
        row.setTokenVersion(5);
        stubLatestRow(row);
        service.refreshForced(4);
        server.verify(); // token endpointへの要求なし
        verify(connectionMapper, never()).claimRefreshLeaseCas(any(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("#1717: 遅れた台がinvalid_grantを受けてもDBが新しければREAUTHにせず続ける")
    void invalidGrantでもDBが新しければ再認証必要にしない() throws Exception {
        FreeeConnection expired = connectedRow();
        expired.setTokenExpiresAt(LocalDateTime.now().minusMinutes(1));
        stubLatestRow(expired);
        // 版・リースが変わっていた（他台の更新／接続し直しが先に確定）ためCASは0件
        when(connectionMapper.markReauthRequiredCas(any(), anyInt(), any(), any())).thenReturn(0);
        server.expect(once(), requestTo(OAUTH_BASE + "/token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(org.springframework.http.HttpStatus.BAD_REQUEST)
                        .body(fixture("token-invalid-grant.json")).contentType(MediaType.APPLICATION_JSON));
        service.refresh(); // 例外なしで処理が続く
        server.verify();
    }

    @Test
    @DisplayName("#1717: リース敗者は勝者の完了（版の進行）を見て外部refreshしない")
    void リース敗者は版の進行を見て外部呼出ししない() throws Exception {
        FreeeConnection expired = connectedRow();
        expired.setTokenExpiresAt(LocalDateTime.now().minusMinutes(1));
        expired.setTokenVersion(3);
        FreeeConnection updated = connectedRow();
        updated.setTokenVersion(4);
        when(connectionMapper.selectOne(any())).thenReturn(expired, updated);
        when(connectionMapper.claimRefreshLeaseCas(any(), anyInt(), any(), any(), any())).thenReturn(0);
        ReflectionTestUtils.setField(service, "sleeper",
                (FreeeIntegrationServiceImpl.Sleeper) millis -> { });
        service.refresh();
        server.verify(); // token endpointは勝者だけが呼ぶ（この台は呼ばない）
    }

    @Test
    @DisplayName("#1717: 会計専用の鍵が短い・開発用値だとprodで起動しない")
    void 会計専用鍵が弱いとprodで起動しない() throws Exception {
        Method m = FreeeIntegrationServiceImpl.class.getDeclaredMethod("validateConfig");
        m.setAccessible(true);
        ReflectionTestUtils.setField(service, "activeProfile", "prod");
        ReflectionTestUtils.setField(service, "oauthBase", "https://accounts.secure.freee.co.jp/public_api");
        ReflectionTestUtils.setField(service, "hrApiBase", "https://api.freee.co.jp/hr");
        ReflectionTestUtils.setField(service, "apiBase", "https://api.freee.co.jp");
        ReflectionTestUtils.setField(service, "redirectUri", "https://ses.example.com/integrations/freee/callback");
        ReflectionTestUtils.setField(service, "encryptionKey", "prod-key-not-change-me-1234567890");
        ReflectionTestUtils.setField(service, "accountingEncryptionKey", "prod-key-not-change-me-1234567890");
        ReflectionTestUtils.setField(service, "accountingEncryptionKey", "short-key");
        java.lang.reflect.InvocationTargetException ex =
                assertThrows(java.lang.reflect.InvocationTargetException.class, () -> m.invoke(service));
        assertTrue(ex.getCause() instanceof IllegalStateException
                        && ex.getCause().getMessage().contains("freee.accounting.token-encryption-key"),
                "専用鍵検証メッセージ: " + ex.getCause().getMessage());
        // 空文字の専用鍵も共通鍵へ戻らず起動を止める
        ReflectionTestUtils.setField(service, "accountingEncryptionKey", "");
        java.lang.reflect.InvocationTargetException emptyEx =
                assertThrows(java.lang.reflect.InvocationTargetException.class, () -> m.invoke(service));
        assertTrue(emptyEx.getCause() instanceof IllegalStateException
                        && emptyEx.getCause().getMessage().contains("freee.accounting.token-encryption-key"),
                "空の専用鍵検証メッセージ: " + emptyEx.getCause().getMessage());
        // 十分な長さの非開発用値なら起動可能
        ReflectionTestUtils.setField(service, "accountingEncryptionKey", "accounting-prod-key-0123456789abcdef");
        m.invoke(service);
    }
}
