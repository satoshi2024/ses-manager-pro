package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.fasterxml.jackson.databind.JsonNode;
import com.ses.common.exception.BusinessException;
import com.ses.dto.freee.FreeeTokenGrant;
import com.ses.dto.freee.hr.FreeeBonusStatement;
import com.ses.dto.freee.hr.FreeeHrEmployee;
import com.ses.dto.freee.hr.FreeePayrollItem;
import com.ses.dto.freee.hr.FreeeSalaryStatement;
import com.ses.dto.freee.hr.FreeeStatementPage;
import com.ses.dto.payroll.FreeeConnectionStatusDto;
import com.ses.dto.payroll.FreeeEmployeeDto;
import com.ses.dto.payroll.PayrollDryRunResultDto;
import com.ses.dto.payroll.PayrollEngineerCandidateDto;
import com.ses.dto.payroll.PayrollItemDto;
import com.ses.dto.payroll.PayrollStatementDto;
import com.ses.entity.Engineer;
import com.ses.entity.FreeeConnection;
import com.ses.entity.FreeeEmployeeLink;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.FreeeConnectionMapper;
import com.ses.mapper.FreeeEmployeeLinkMapper;
import com.ses.service.FreeeIntegrationService;
import com.ses.service.freee.FreeeHrContractAdapter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import jakarta.annotation.PostConstruct;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * freee連携のOAuth/token/接続管理。
 *
 * <p>HFP-01-003で公式契約へ修正した主な点:</p>
 * <ul>
 *   <li>認可URLはaccounts host＋{@code prompt=select_company}、独自scopeなし（R02-2）</li>
 *   <li>token responseのcompany_idを保存し、{@code /api/v1/users/me}で事業所名と
 *       {@code company_admin}を検証してから接続を確定（R02-4）</li>
 *   <li>接続状態はDISCONNECTED/CONNECTED/REAUTH_REQUIRED/MISCONFIGUREDを区別（R03-1/2）</li>
 *   <li>refreshは短TXでlock取得→HTTPはTX外→短TXでCAS書戻し、refresh token必須rotation・invalid_grant→REAUTH_REQUIRED（R03-3/4 / S15-P1-01）</li>
 *   <li>解除は公式revoke endpointの成功/既失効を確認してからlocal削除（R03-5）</li>
 * </ul>
 */
@Slf4j
@Service
public class FreeeIntegrationServiceImpl extends ServiceImpl<FreeeConnectionMapper, FreeeConnection> implements FreeeIntegrationService {

    private static final String STATUS_CONNECTED = "CONNECTED";
    private static final String STATUS_REAUTH_REQUIRED = "REAUTH_REQUIRED";
    private static final String OAUTH_AUTHORIZE = "/authorize";
    private static final String OAUTH_TOKEN = "/token";
    private static final String OAUTH_REVOKE = "/revoke";
    private static final String USERS_ME_PATH = "/api/v1/users/me";
    /** paginationの最大page数（design §8）。上限到達は空データとして扱わない。 */
    private static final int MAX_PAGES = 1000;
    /** freee APIの1page上限。 */
    private static final int PAGE_SIZE = 100;
    /** ドライラン（#1762）の対象者上限。テスト要員等の限定確認用で、全員一括の代替にしない。 */
    static final int DRY_RUN_MAX_TARGETS = 50;
    /** 外部待機の総上限（ms）。 */
    private static final long MAX_BACKOFF_MS = 30_000L;
    /** 利用制限の可能性がある403で送信を止める秒数（#1711。公式仕様: 約10分で再び使える）。 */
    private static final int FORBIDDEN_SUSPEND_SECONDS = 600;
    /** 403の印を付けてからこの秒数を超えたら、次の403は初回として扱い直す（#1711）。 */
    private static final int FORBIDDEN_SUSPECT_STALE_SECONDS = 3600;

    /** pagination上限（testで縮小可能なseam。上限到達は空データとして扱わない）。 */
    private int maxPages = MAX_PAGES;

    private final FreeeConnectionMapper connectionMapper;
    private final FreeeEmployeeLinkMapper linkMapper;
    private final EngineerMapper engineerMapper;
    private final RestTemplate restTemplate;
    private final org.springframework.context.ApplicationContext applicationContext;

    /** HR responseのtyped parse adapter（productionはSpring bean、unit testは既定インスタンス）。 */
    private FreeeHrContractAdapter hrAdapter = new FreeeHrContractAdapter();

    @Autowired(required = false)
    public void setHrAdapter(FreeeHrContractAdapter hrAdapter) {
        if (hrAdapter != null) {
            this.hrAdapter = hrAdapter;
        }
    }

    /**
     * REAUTH_REQUIREDを独立REQUIRES_NEW txで永続化するbean（REV-002 / S15-P1-01）。
     * unit test（proxy無し）ではnullのまま、mapperのtargeted UPDATEへフォールバックする。
     */
    private FreeeReauthMarker reauthMarker;

    @Autowired(required = false)
    public void setReauthMarker(FreeeReauthMarker reauthMarker) {
        if (reauthMarker != null) {
            this.reauthMarker = reauthMarker;
        }
    }

    /**
     * 外部HTTP呼出しをDB transaction外で行い、保存だけをtxで囲むためのseam（REV-005 / S15-P1-01）。
     * unit test（bean無し）ではnullのまま、txなしで実行する。
     */
    private TransactionTemplate transactionTemplate;

    /** 同一JVM内の並行refreshを直列化する（会計側 connectionLocks と同趣旨）。 */
    private final ReentrantLock refreshLock = new ReentrantLock();

    @Autowired(required = false)
    public void setTransactionTemplate(
            org.springframework.transaction.PlatformTransactionManager transactionManager) {
        if (transactionManager != null) {
            this.transactionTemplate = new TransactionTemplate(transactionManager);
        }
    }

    /** DB更新だけをtransactionで囲む（外部HTTPはtx外。REV-005）。 */
    private <T> T inTransaction(java.util.function.Supplier<T> action) {
        if (transactionTemplate == null) {
            return action.get();
        }
        return transactionTemplate.execute(status -> action.get());
    }

    /** refresh開始時に確定するスナップショット（HTTPはTX外。#1717で版とリースを持つ）。 */
    private record RefreshClaim(FreeeConnection connection, int observedTokenVersion, String leaseToken,
                                String plainRefreshToken) {
        Long connectionId() {
            return connection.getId();
        }
    }

    private static int tokenVersionOf(FreeeConnection c) {
        return c == null || c.getTokenVersion() == null ? 1 : c.getTokenVersion();
    }

    /** testで実sleepさせないためのseam（design §11）。 */
    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private Sleeper sleeper = millis -> Thread.sleep(millis);

    @Value("${freee.client-id:}")
    private String clientId;

    @Value("${freee.client-secret:}")
    private String clientSecret;

    @Value("${freee.redirect-uri:http://localhost:8080/integrations/freee/callback}")
    private String redirectUri;

    @Value("${freee.api-base-url:https://api.freee.co.jp}")
    private String apiBase;

    @Value("${freee.hr-api-base-url:https://api.freee.co.jp/hr}")
    private String hrApiBase;

    @Value("${freee.oauth-base-url:https://accounts.secure.freee.co.jp/public_api}")
    private String oauthBase;

    @Value("${freee.token-encryption-key:change-me-change-me-change-me-1234}")
    private String encryptionKey;

    /**
     * 会計接続の暗号鍵の実効値（{@code freee.accounting.token-encryption-key}。#1717）。
     * 専用鍵（FREEE_ACCOUNTING_TOKEN_ENCRYPTION_KEY）未指定時は共通鍵へ解決される。
     * 専用鍵が空文字の場合は空のままとなり、起動時検査と暗号化前の検査で止まる。
     */
    @Value("${freee.accounting.token-encryption-key:${FREEE_ACCOUNTING_TOKEN_ENCRYPTION_KEY:${freee.token-encryption-key:}}}")
    private String accountingEncryptionKey;

    @Value("${spring.profiles.active:dev}")
    private String activeProfile;

    /**
     * freee連携（給与・会計のOAuth接続）を使うか（{@code freee.enabled}、FINAL-FIX）。prodの既定はfalse。
     * falseの間は認可の開始・code交換を行わず（{@link #configured()} がfalse、状態はMISCONFIGURED）、prodの起動時に
     * client設定一式を要求しない。trueのprodでは client-id・client-secret・redirect-uri（HTTPS）・token-encryption-key の
     * 一式が無いと起動しない。初期値trueは、Springの外でnewした場合（単体試験）に従来の挙動を保つため。
     */
    @Value("${freee.enabled:true}")
    private boolean enabled = true;

    public FreeeIntegrationServiceImpl(
            FreeeConnectionMapper connectionMapper,
            FreeeEmployeeLinkMapper linkMapper,
            EngineerMapper engineerMapper,
            @Qualifier("saasRestTemplate") RestTemplate restTemplate,
            org.springframework.context.ApplicationContext applicationContext) {
        this.connectionMapper = connectionMapper;
        this.linkMapper = linkMapper;
        this.engineerMapper = engineerMapper;
        this.restTemplate = restTemplate;
        this.applicationContext = applicationContext;
    }

    @PostConstruct
    void validateConfig() {
        if (!isProdProfile()) {
            return;
        }
        // 公式host・HTTPSの検証は連携のON/OFFに関係なく行う（既定値は公式hostで、上書きした場合だけ止まる）
        validateOfficialBase("oauth", oauthBase, "accounts.secure.freee.co.jp");
        validateOfficialBase("hr-api", hrApiBase, "api.freee.co.jp");
        validateOfficialBase("api", apiBase, "api.freee.co.jp");
        // #1717: 会計接続の実効鍵が共通鍵と違う（専用鍵を設定した）場合は、その空・長さ・
        // 開発用値も検査する。共通鍵だけ検査していると、専用鍵が空／短い／開発用値のまま
        // 会計トークンを暗号化してしまう。専用鍵未指定時は実効鍵＝共通鍵のため二重に止めない
        // （連携無効時に共通鍵の開発用値だけで起動を止めない）。
        boolean accountingKeyDiffers = accountingEncryptionKey == null
                || !accountingEncryptionKey.equals(encryptionKey);
        if (accountingKeyDiffers && isWeakEncryptionKey(accountingEncryptionKey)) {
            throw new IllegalStateException("freee.accounting.token-encryption-key（会計接続専用の暗号鍵）は"
                    + "32文字以上の非開発用値を設定してください（空文字も不可）");
        }
        if (!enabled) {
            log.info("freee連携は無効です（freee.enabled=false）。client設定の起動時検査を行わず、認可も開始しません");
            return;
        }
        if (isBlank(clientId) || isBlank(clientSecret) || isBlank(redirectUri)
                || isWeakEncryptionKey() || isWeakEncryptionKey(accountingEncryptionKey)) {
            throw new IllegalStateException("freee連携を有効にする場合（freee.enabled=true）は client-id, client-secret, "
                    + "redirect-uri(HTTPS), token-encryption-key, accounting.token-encryption-key"
                    + "（いずれも32文字以上の非開発用値）を一式設定してください");
        }
        URI redirect = URI.create(redirectUri);
        if (!"https".equalsIgnoreCase(redirect.getScheme())) {
            throw new IllegalStateException("freee.redirect-uri は本番ではHTTPS固定です");
        }
    }

    /**
     * prodか。{@code spring.profiles.active} の値だけでは、試験の {@code @ActiveProfiles("prod")}（この値を設定しない）で
     * prodの検査が走らないため、Environmentの有効profileも見る（FINAL-FIX: CIで検出できるようにする）。
     */
    private boolean isProdProfile() {
        if (activeProfile != null && activeProfile.contains("prod")) {
            return true;
        }
        org.springframework.core.env.Environment environment =
                applicationContext == null ? null : applicationContext.getEnvironment();
        return environment != null
                && environment.acceptsProfiles(org.springframework.core.env.Profiles.of("prod"));
    }

    private void validateOfficialBase(String name, String base, String officialHost) {
        URI uri = URI.create(base);
        if (!"https".equalsIgnoreCase(uri.getScheme())
                || !officialHost.equalsIgnoreCase(uri.getHost())) {
            throw new IllegalStateException(
                    "freee." + name + "-base-url は本番ではHTTPSかつ公式host(" + officialHost + ")でなければなりません: " + base);
        }
    }

    private boolean configured() {
        if (!enabled) {
            return false;
        }
        if (isBlank(clientId) || isBlank(clientSecret) || isBlank(redirectUri)) {
            return false;
        }
        return !(isProdProfile() && isWeakEncryptionKey());
    }

    /** #1481と同種: 短い鍵・開発用既定値のままprodで接続させない（カレンダー側のフォールバック先でもある）。 */
    private boolean isWeakEncryptionKey() {
        return isWeakEncryptionKey(encryptionKey);
    }

    private static boolean isWeakEncryptionKey(String key) {
        return key == null || key.length() < 32
                || key.startsWith("change-me") || key.startsWith("dev-only")
                || key.startsWith("ses-manager-pro-default");
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    @Override
    public String authorizationUrl(String state) {
        if (!configured()) {
            throw BusinessException.of("error.payroll.configIncomplete");
        }
        // 公式契約: accounts host + prompt=select_company。公式根拠のないscopeは送らない。
        return UriComponentsBuilder.fromUriString(oauthBase + OAUTH_AUTHORIZE)
                .queryParam("response_type", "code")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", redirectUri)
                .queryParam("state", state)
                .queryParam("prompt", "select_company")
                .build().toUriString();
    }

    @Override
    public void handleCallback(String code, String state, Long userId) {
        // 外部HTTP（token POST・users/me）はDB transaction外で実行する（REV-005）。
        FreeeTokenGrant grant = exchangeAuthorizationCode(code);

        // DB保存前にusers/meで選択事業所の存在・名称・company_adminを検証する。
        UsersMeCompany company = verifyCompanyAdmin(grant.accessToken(), grant.companyId());

        FreeeConnection existing = latestActiveRow();
        String accessEnc = encrypt(grant.accessToken());
        String refreshEnc = encrypt(grant.refreshToken());
        LocalDateTime expiresAt = LocalDateTime.now().plusSeconds(grant.expiresIn());
        inTransaction(() -> {
            if (existing == null) {
                FreeeConnection c = new FreeeConnection();
                c.setCompanyId(grant.companyId());
                c.setCompanyName(company.name());
                c.setAccessTokenEncrypted(accessEnc);
                c.setRefreshTokenEncrypted(refreshEnc);
                c.setTokenExpiresAt(expiresAt);
                c.setConnectedBy(userId);
                c.setConnectionStatus(STATUS_CONNECTED);
                c.setTokenVersion(1);
                connectionMapper.insert(c);
            } else {
                // #1717: 接続し直しは版を進めて更新中リースを消す。途中だった更新の
                // 確定CASを失敗させ、古い結果で新しいトークンを上書きさせない。
                // 保存が0件（直前に別の更新が確定）なら成功とせず409にする。
                int updated = connectionMapper.saveReconnectCas(existing.getId(),
                        tokenVersionOf(existing), grant.companyId(), company.name(),
                        accessEnc, refreshEnc, expiresAt, userId, LocalDateTime.now());
                if (updated == 0) {
                    throw new BusinessException(409, "接続情報が更新されています。もう一度接続してください。");
                }
            }
            return null;
        });
    }

    /**
     * 認可code→token交換と応答必須項目の検証（給与・会計の共通部分）。
     * 失敗時は段階・HTTP status・freeeのerror code（列挙値）だけをWARNで残す。token・code・client secretは出さない。
     */
    @Override
    public FreeeTokenGrant exchangeAuthorizationCode(String code) {
        if (!configured()) {
            log.warn("freee OAuth callback rejected: stage=config reason=client_settings_incomplete");
            throw BusinessException.of("error.payroll.configIncomplete");
        }
        if (isBlank(code)) {
            log.warn("freee OAuth callback rejected: stage=callback reason=code_missing");
            throw BusinessException.of("error.payroll.oauthFailed");
        }
        JsonNode n;
        try {
            n = tokenEndpointPost(OAUTH_TOKEN, grantForm("authorization_code", code), null);
        } catch (HttpClientErrorException ex) {
            // 認可拒否・code不正・redirect_uri不一致はtoken交換失敗として扱う。provider error詳細は画面へ出さない。
            log.warn("freee OAuth callback failed: stage=token_exchange status={} error={} requestId={}",
                    ex.getStatusCode().value(), safeCode(errorCode(ex.getResponseBodyAsByteArray())), requestId(ex));
            throw BusinessException.of("error.payroll.oauthFailed");
        } catch (BusinessException ex) {
            log.warn("freee OAuth callback failed: stage=token_exchange reason={}", ex.getMessage());
            throw ex;
        }
        if (n == null) {
            log.warn("freee OAuth callback failed: stage=token_response reason=empty_body");
            throw BusinessException.of("error.payroll.oauthFailed");
        }
        List<String> missing = new ArrayList<>();
        for (String field : List.of("access_token", "refresh_token")) {
            if (n.path(field).asText("").isBlank()) {
                missing.add(field);
            }
        }
        long expiresIn = n.path("expires_in").asLong(0);
        long companyId = n.path("company_id").asLong(0);
        if (expiresIn <= 0) {
            missing.add("expires_in");
        }
        if (companyId <= 0) {
            // company_idはprompt=select_companyで事業所を選択した認可でのみ返る
            missing.add("company_id");
        }
        if (!missing.isEmpty()) {
            log.warn("freee OAuth callback failed: stage=token_response missing_or_invalid={} present_fields={}",
                    missing, fieldNames(n));
            throw BusinessException.of("error.payroll.oauthFailed");
        }
        return new FreeeTokenGrant(n.path("access_token").asText(), n.path("refresh_token").asText(),
                expiresIn, companyId);
    }

    /** JSON objectのfield名一覧（値は出さない）。応答形の差異調査用。 */
    private static List<String> fieldNames(JsonNode n) {
        List<String> names = new ArrayList<>();
        if (n != null && n.isObject()) {
            n.fieldNames().forEachRemaining(names::add);
        }
        return names;
    }

    /** provider error codeは英数・記号の列挙値だけをログへ出す（自由文・秘密の混入防止）。 */
    private static String safeCode(String code) {
        if (code == null || code.isBlank()) {
            return "-";
        }
        return code.matches("[A-Za-z0-9_.\\-]{1,64}") ? code : "unrecognized";
    }

    private MultiValueMap<String, String> grantForm(String grantType, String credential) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", grantType);
        if ("authorization_code".equals(grantType)) {
            form.add("code", credential);
        } else {
            form.add("refresh_token", credential);
        }
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        form.add("redirect_uri", redirectUri);
        return form;
    }

    private record UsersMeCompany(long id, String name, String role) {
    }

    /**
     * access tokenで{@code /api/v1/users/me}を呼び、選択事業所がcompany_adminであることを確認する。
     * 401/403等のtoken/権限異常や会社不一致はBusinessException（既存接続を上書きしない）。
     */
    private UsersMeCompany verifyCompanyAdmin(String accessToken, long expectedCompanyId) {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(accessToken);
        h.setAccept(List.of(MediaType.APPLICATION_JSON));
        JsonNode me;
        try {
            me = restTemplate.exchange(hrApiBase + USERS_ME_PATH, HttpMethod.GET,
                    new HttpEntity<>(h), JsonNode.class).getBody();
        } catch (HttpClientErrorException e) {
            // token error詳細は画面/例外messageへ出さない。調査用にstatusと列挙codeだけ残す。
            log.warn("freee OAuth callback failed: stage=hr_users_me status={} code={} requestId={}",
                    e.getStatusCode().value(), safeCode(errorCode(e.getResponseBodyAsByteArray())), requestId(e));
            if (e.getStatusCode().value() == 403) {
                // アプリ権限に[人事労務]参照が無い、またはfreee人事労務が未利用の事業所
                throw BusinessException.of("error.payroll.permissionDenied");
            }
            throw BusinessException.of("error.payroll.oauthFailed");
        } catch (Exception e) {
            log.warn("freee OAuth callback failed: stage=hr_users_me type={}", e.getClass().getSimpleName());
            throw BusinessException.of("error.payroll.oauthFailed");
        }
        if (me == null || !me.path("companies").isArray()) {
            log.warn("freee OAuth callback failed: stage=hr_users_me reason=companies_missing present_fields={}",
                    fieldNames(me));
            throw BusinessException.of("error.payroll.oauthFailed");
        }
        UsersMeCompany found = null;
        for (JsonNode company : me.path("companies")) {
            if (company.path("id").asLong(0) == expectedCompanyId) {
                found = new UsersMeCompany(expectedCompanyId,
                        company.path("name").asText(null), company.path("role").asText(""));
                break;
            }
        }
        if (found == null || found.name() == null) {
            log.warn("freee OAuth callback failed: stage=hr_users_me reason=company_not_listed listed_count={}",
                    me.path("companies").size());
            throw BusinessException.of("error.payroll.companyMismatch");
        }
        if (!"company_admin".equals(found.role())) {
            // 給与・賞与一覧は会社管理者権限が必要（R02-4）
            log.warn("freee OAuth callback failed: stage=hr_users_me reason=not_company_admin role={}",
                    safeCode(found.role()));
            throw BusinessException.of("error.payroll.companyNotAdmin");
        }
        return found;
    }

    private String requiredToken(JsonNode n, String field) {
        if (n == null || n.path(field).asText("").isBlank()) {
            throw BusinessException.of("error.payroll.oauthFailed");
        }
        return n.path(field).asText();
    }

    @Override
    public FreeeConnectionStatusDto connectionStatus() {
        if (!configured()) {
            return statusDto("MISCONFIGURED", null, "payroll.action.misconfigured");
        }
        FreeeConnection c = latestActiveRow();
        if (c == null) {
            return statusDto("DISCONNECTED", null, "payroll.action.connect");
        }
        if (c.getCompanyId() == null || isBlank(c.getAccessTokenEncrypted())
                || isBlank(c.getRefreshTokenEncrypted()) || c.getTokenExpiresAt() == null) {
            return statusDto("MISCONFIGURED", null, "payroll.action.misconfigured");
        }
        if (STATUS_REAUTH_REQUIRED.equals(c.getConnectionStatus())) {
            return statusDto(STATUS_REAUTH_REQUIRED, c.getCompanyName(), "payroll.action.reauth");
        }
        return statusDto(STATUS_CONNECTED, c.getCompanyName(), "payroll.action.connected");
    }

    private FreeeConnectionStatusDto statusDto(String status, String companyName, String actionKey) {
        return FreeeConnectionStatusDto.builder()
                .status(status)
                .connected(STATUS_CONNECTED.equals(status))
                .companyName(companyName)
                .action(actionKey)
                .build();
    }

    @Override
    public boolean connected() {
        return connectionStatus().isConnected();
    }

    private FreeeConnection latestActiveRow() {
        return connectionMapper.selectOne(new LambdaQueryWrapper<FreeeConnection>()
                .orderByDesc(FreeeConnection::getId).last("LIMIT 1"));
    }

    @Override
    public void disconnect() {
        FreeeConnection c = latestActiveRow();
        if (c == null) {
            return;
        }
        // 両方のrevokeが成功/既失効になるまでlocal rowを削除しない（R03-5）。
        revokeTokens(decrypt(c.getAccessTokenEncrypted()), decrypt(c.getRefreshTokenEncrypted()));
        connectionMapper.deleteById(c.getId());
    }

    @Override
    public void revokeTokens(String accessToken, String refreshToken) {
        revokeToken(accessToken, "access_token");
        revokeToken(refreshToken, "refresh_token");
    }

    /**
     * 公式revoke endpointへ失効要求する。2xxまたは「既に無効」（invalid_grant/invalid_token等）は成功扱い。
     * timeout/5xx/応答不明はBusinessException（local rowは保持され、再実行可能な状態を保つ）。
     */
    private void revokeToken(String token, String tokenType) {
        if (isBlank(token)) {
            throw BusinessException.of("error.payroll.revokeFailed");
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("token", token);
        form.add("token_type_hint", tokenType);
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        try {
            tokenEndpointPost(OAUTH_REVOKE, form, null);
        } catch (HttpClientErrorException ex) {
            if (isAlreadyInvalid(ex)) {
                return;
            }
            throw BusinessException.of("error.payroll.revokeFailed");
        } catch (BusinessException ex) {
            // timeout/5xx/応答不明は「解除済み」と表示せず、再実行可能な状態を保つ（R03-5）。
            throw BusinessException.of("error.payroll.revokeFailed");
        }
    }

    /** 400系応答が「既に無効」を意味するerror codeのときtrue。 */
    private boolean isAlreadyInvalid(HttpClientErrorException ex) {
        String error = errorCode(ex.getResponseBodyAsByteArray());
        return "invalid_grant".equals(error)
                || "invalid_token".equals(error)
                || "token_expired".equals(error);
    }

    private String errorCode(byte[] body) {
        if (body == null || body.length == 0) {
            return null;
        }
        try {
            JsonNode n = new com.fasterxml.jackson.databind.ObjectMapper().readTree(body);
            if (n == null) {
                return null;
            }
            // 人事労務API系401の識別子は code フィールド（error は常に access_denied）。
            // token endpointは error フィールド（invalid_grant 等）を使う。code優先で両対応する。
            String code = n.path("code").asText(null);
            if (code != null && !code.isBlank()) {
                return code;
            }
            String error = n.path("error").asText(null);
            return error != null && !error.isBlank() ? error : null;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public List<FreeeEmployeeDto> employees() {
        FreeeConnection c = latestActiveRow();
        if (c == null || c.getCompanyId() == null) {
            throw BusinessException.of("error.payroll.notConnected");
        }
        long companyId = c.getCompanyId();
        List<FreeeHrEmployee> all = fetchAllEmployees(companyId);

        // linkは現在companyのものだけを有効とし、NULL/別companyは要再確認（R04-5/6）
        List<FreeeEmployeeLink> links = linkMapper.selectList(new LambdaQueryWrapper<>());
        Map<String, FreeeEmployeeLink> currentLinks = new HashMap<>();
        Map<String, FreeeEmployeeLink> staleLinks = new HashMap<>();
        for (FreeeEmployeeLink l : links) {
            String key = l.getFreeeEmployeeId();
            if (l.getFreeeCompanyId() != null && l.getFreeeCompanyId() == companyId) {
                currentLinks.put(key, l);
            } else {
                staleLinks.putIfAbsent(key, l);
            }
        }

        List<Engineer> engineers = engineerMapper.selectList(new LambdaQueryWrapper<>());
        Map<Long, Engineer> engineerById = engineers.stream()
                .collect(Collectors.toMap(Engineer::getId, eng -> eng, (a, b) -> a));

        List<FreeeEmployeeDto> out = new ArrayList<>();
        for (FreeeHrEmployee e : all) {
            FreeeEmployeeDto d = new FreeeEmployeeDto();
            d.setId(String.valueOf(e.getId()));
            d.setNum(e.getNum());
            d.setDisplayName(e.getDisplayName());
            d.setEntryDate(e.getEntryDate());
            d.setRetireDate(e.getRetireDate());
            d.setPayrollCalculation(e.getPayrollCalculation());
            // freeeのemployment_typeにはBPは存在しない。BP判定は本システム側（t_engineer）で行う。
            FreeeEmployeeLink link = currentLinks.get(d.getId());
            if (link != null) {
                Engineer eng = engineerById.get(link.getEngineerId());
                // 論理削除済み（selectListに出ない）またはBPへ変更済みはLINKEDにしない。
                // unique(company,employee)は残るためRECONFIRM_REQUIREDとして画面から明示解除できるようにする。
                boolean inactive = eng == null
                        || (eng.getDeletedFlag() != null && eng.getDeletedFlag() != 0)
                        || "BP".equalsIgnoreCase(eng.getEmploymentType());
                if (inactive) {
                    d.setLinkState("RECONFIRM_REQUIRED");
                    d.setLinkedEngineerId(link.getEngineerId());
                    if (eng != null) {
                        d.setLinkedEngineerName(eng.getFullName());
                    }
                } else {
                    d.setLinkState("LINKED");
                    d.setLinkedEngineerId(link.getEngineerId());
                    d.setLinkedEngineerName(eng.getFullName());
                }
            } else if (staleLinks.containsKey(d.getId())) {
                d.setLinkState("RECONFIRM_REQUIRED");
            } else {
                d.setLinkState("UNLINKED");
            }
            out.add(d);
        }
        return out;
    }

    @Override
    public List<PayrollEngineerCandidateDto> engineerCandidates() {
        // 給与対応付けの候補は非BP・未削除の内部要員だけ（/api/engineers?size=1000依存を廃止）。
        // DB queryの絞り込みに加えてJava側でも防御的に除外する（BP判定は本システム側）。
        List<Engineer> engineers = engineerMapper.selectList(new LambdaQueryWrapper<Engineer>()
                .eq(Engineer::getDeletedFlag, 0)
                .ne(Engineer::getEmploymentType, "BP")
                .orderByAsc(Engineer::getFullName));
        return engineers.stream()
                .filter(e -> e.getDeletedFlag() == null || e.getDeletedFlag() == 0)
                .filter(e -> !"BP".equalsIgnoreCase(e.getEmploymentType()))
                .map(e -> {
                    PayrollEngineerCandidateDto d = new PayrollEngineerCandidateDto();
                    d.setId(e.getId());
                    d.setFullName(e.getFullName());
                    d.setEmploymentType(e.getEmploymentType());
                    return d;
                }).collect(Collectors.toList());
    }

    /**
     * 全期間従業員を公式pagination契約（raw配列、limit 100、件数<100で終了）で取得する（design §8.1）。
     */
    private List<FreeeHrEmployee> fetchAllEmployees(long companyId) {
        List<FreeeHrEmployee> all = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int offset = 0;
        for (int pageNo = 0; pageNo < maxPages; pageNo++) {
            JsonNode raw = hrGet("/api/v1/companies/" + companyId + "/employees",
                    Map.of("with_no_payroll_calculation", "true",
                            "limit", String.valueOf(PAGE_SIZE),
                            "offset", String.valueOf(offset)));
            List<FreeeHrEmployee> page = hrAdapter.companyEmployees(raw);
            for (FreeeHrEmployee e : page) {
                if (!seen.add(String.valueOf(e.getId()))) {
                    throw contractError("従業員IDの反復");
                }
            }
            all.addAll(page);
            if (page.size() < PAGE_SIZE) {
                return all;
            }
            offset += page.size();
        }
        throw contractError("従業員pagination上限到達");
    }

    @Override
    public List<PayrollStatementDto> statements(int year, int month, String type) {
        if (year < 2000 || month < 1 || month > 12) {
            throw BusinessException.of("error.payroll.invalidPeriod");
        }
        // A7-18: type の検証を追加
        if (!"salary".equals(type) && !"bonus".equals(type)) {
            throw BusinessException.of(400, "error.payroll.invalidType");
        }
        FreeeConnection c = latestActiveRow();
        if (c == null || c.getCompanyId() == null) {
            throw BusinessException.of("error.payroll.notConnected");
        }
        return "salary".equals(type)
                ? fetchSalaryStatements(c.getCompanyId(), year, month, null)
                : fetchBonusStatements(c.getCompanyId(), year, month, null);
    }

    @Override
    public PayrollDryRunResultDto dryRunStatements(List<Long> engineerIds, int year, int month, String type) {
        // #1762: 対象者限定ドライラン。給与計算・確定はfreee側であり、本メソッドは
        // 指定要員分の現在の計算結果を読むだけ。保存・freeeへの送信・確定は行わない
        // （外部通信は明細取得のGETのみ。token期限切れ時のOAuth refreshは既存の読み取り経路と同じ）。
        if (engineerIds == null || engineerIds.isEmpty() || engineerIds.stream().anyMatch(Objects::isNull)) {
            throw BusinessException.of(400, "error.payroll.dryRun.noTarget");
        }
        List<Long> targets = new ArrayList<>(new LinkedHashSet<>(engineerIds));
        if (targets.size() > DRY_RUN_MAX_TARGETS) {
            throw BusinessException.of(400, "error.payroll.dryRun.tooManyTargets");
        }
        if (year < 2000 || month < 1 || month > 12) {
            throw BusinessException.of("error.payroll.invalidPeriod");
        }
        if (!"salary".equals(type) && !"bonus".equals(type)) {
            throw BusinessException.of(400, "error.payroll.invalidType");
        }
        FreeeConnection c = latestActiveRow();
        if (c == null || c.getCompanyId() == null) {
            throw BusinessException.of("error.payroll.notConnected");
        }
        Set<Long> targetSet = new HashSet<>(targets);
        List<PayrollStatementDto> statements = "salary".equals(type)
                ? fetchSalaryStatements(c.getCompanyId(), year, month, targetSet)
                : fetchBonusStatements(c.getCompanyId(), year, month, targetSet);
        Set<Long> found = statements.stream().map(PayrollStatementDto::getEngineerId)
                .collect(Collectors.toSet());
        PayrollDryRunResultDto result = new PayrollDryRunResultDto();
        result.setDryRun(true);
        result.setYear(year);
        result.setMonth(month);
        result.setType(type);
        result.setRequestedCount(targets.size());
        result.setStatements(statements);
        result.setMissingEngineerIds(targets.stream()
                .filter(id -> !found.contains(id)).collect(Collectors.toList()));
        return result;
    }

    @Override
    public PayrollStatementDto statementForEngineer(Long engineerId, int year, int month, String type) {
        if (engineerId == null) {
            throw BusinessException.of(400, "error.common.invalidParameter");
        }
        if (year < 2000 || month < 1 || month > 12) {
            throw BusinessException.of("error.payroll.invalidPeriod");
        }
        if (!"salary".equals(type) && !"bonus".equals(type)) {
            throw BusinessException.of(400, "error.payroll.invalidType");
        }
        FreeeConnection c = latestActiveRow();
        if (c == null || c.getCompanyId() == null) {
            throw BusinessException.of("error.payroll.notConnected");
        }
        FreeeEmployeeLink link = linkMapper.selectOne(new LambdaQueryWrapper<FreeeEmployeeLink>()
                .eq(FreeeEmployeeLink::getEngineerId, engineerId));
        if (link == null || link.getFreeeCompanyId() == null || !link.getFreeeCompanyId().equals(c.getCompanyId())) {
            return null;
        }
        Engineer engineer = engineerMapper.selectById(engineerId);
        if (engineer == null || (engineer.getDeletedFlag() != null && engineer.getDeletedFlag() != 0)
                || "BP".equalsIgnoreCase(engineer.getEmploymentType())) {
            return null;
        }
        return "salary".equals(type)
                ? fetchSingleSalaryStatement(c.getCompanyId(), link.getFreeeEmployeeId(), engineer, year, month)
                : fetchSingleBonusStatement(c.getCompanyId(), link.getFreeeEmployeeId(), engineer, year, month);
    }

    private PayrollStatementDto fetchSingleSalaryStatement(long companyId, String employeeId, Engineer engineer,
                                                           int year, int month) {
        for (int pageNo = 0; pageNo < maxPages; pageNo++) {
            JsonNode rawJson = hrGet("/api/v1/salaries/employee_payroll_statements",
                    statementQuery(companyId, year, month, pageNo * PAGE_SIZE));
            FreeeStatementPage<FreeeSalaryStatement> page = hrAdapter.salaryPage(rawJson);
            for (FreeeSalaryStatement s : page.getItems()) {
                if (employeeId.equals(String.valueOf(s.getEmployeeId()))) {
                    return mapSingleSalaryStatement(s, engineer, year, month);
                }
            }
            if (page.getItems().size() < PAGE_SIZE) {
                break;
            }
        }
        return null;
    }

    private PayrollStatementDto mapSingleSalaryStatement(FreeeSalaryStatement s, Engineer engineer,
                                                         int year, int month) {
        PayrollStatementDto d = new PayrollStatementDto();
        d.setEngineerId(engineer.getId());
        d.setEngineerName(engineer.getFullName());
        d.setEmployeeId(String.valueOf(s.getEmployeeId()));
        d.setEmployeeNumber(s.getEmployeeNum());
        d.setYear(year);
        d.setMonth(month);
        d.setType("salary");
        d.setPayDate(s.getPayDate());
        d.setFixed(s.getFixed());
        d.setCalculationStatus(s.getCalcStatus());
        d.setGrossAmount(amountOrNull(s.getGrossPaymentAmount()));
        d.setDeductionAmount(amountOrNull(s.getTotalDeductionAmount()));
        d.setNetAmount(amountOrNull(s.getNetPaymentAmount()));
        d.setEmployerShareAmount(amountOrNull(s.getTotalDeductionEmployerShare()));
        List<PayrollItemDto> items = new ArrayList<>();
        if (s.getPayments() != null) {
            for (FreeePayrollItem p : s.getPayments()) {
                items.add(item("PAYMENT", p));
            }
        }
        if (s.getDeductions() != null) {
            for (FreeePayrollItem p : s.getDeductions()) {
                items.add(item("DEDUCTION", p));
            }
        }
        if (s.getDeductionsEmployerShare() != null) {
            for (FreeePayrollItem p : s.getDeductionsEmployerShare()) {
                items.add(item("EMPLOYER_SHARE", p));
            }
        }
        d.setItems(items);
        return d;
    }

    private PayrollStatementDto fetchSingleBonusStatement(long companyId, String employeeId, Engineer engineer,
                                                          int year, int month) {
        for (int pageNo = 0; pageNo < maxPages; pageNo++) {
            JsonNode rawJson = bonusPageOrNull(companyId, year, month, pageNo * PAGE_SIZE, pageNo == 0);
            if (rawJson == null) {
                return null; // 賞与支給の無い月
            }
            FreeeStatementPage<FreeeBonusStatement> page = hrAdapter.bonusPage(rawJson);
            for (FreeeBonusStatement s : page.getItems()) {
                if (employeeId.equals(String.valueOf(s.getEmployeeId()))) {
                    return mapSingleBonusStatement(s, engineer, year, month);
                }
            }
            if (page.getItems().size() < PAGE_SIZE) {
                break;
            }
        }
        return null;
    }

    private PayrollStatementDto mapSingleBonusStatement(FreeeBonusStatement s, Engineer engineer,
                                                        int year, int month) {
        PayrollStatementDto d = new PayrollStatementDto();
        d.setEngineerId(engineer.getId());
        d.setEngineerName(engineer.getFullName());
        d.setEmployeeId(String.valueOf(s.getEmployeeId()));
        d.setEmployeeNumber(s.getEmployeeNum());
        d.setYear(year);
        d.setMonth(month);
        d.setType("bonus");
        d.setPayDate(s.getPayDate());
        d.setFixed(s.getFixed());
        d.setCalculationStatus(s.getCalcStatus());
        d.setGrossAmount(amountOrNull(s.getGrossPaymentAmount()));
        d.setDeductionAmount(amountOrNull(s.getTotalDeductionAmount()));
        d.setNetAmount(amountOrNull(s.getNetPaymentAmount()));
        List<PayrollItemDto> items = new ArrayList<>();
        if (s.getAllowances() != null) {
            for (FreeePayrollItem p : s.getAllowances()) {
                items.add(item("ALLOWANCE", p));
            }
        }
        if (s.getDeductions() != null) {
            for (FreeePayrollItem p : s.getDeductions()) {
                items.add(item("DEDUCTION", p));
            }
        }
        d.setItems(items);
        return d;
    }

    /**
     * 給与一覧を公式root/field・total_count paginationで取得し（design §8.2）、
     * 現在companyの有効link＋非BP・未削除engineerでinner joinする（design §10.2）。
     */
    private List<PayrollStatementDto> fetchSalaryStatements(long companyId, int year, int month,
                                                          Set<Long> targetEngineerIds) {
        List<FreeeSalaryStatement> raw = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Integer expectedTotal = null;
        int offset = 0;
        for (int pageNo = 0; pageNo < maxPages; pageNo++) {
            JsonNode rawJson = hrGet("/api/v1/salaries/employee_payroll_statements",
                    statementQuery(companyId, year, month, offset));
            FreeeStatementPage<FreeeSalaryStatement> page = hrAdapter.salaryPage(rawJson);
            expectedTotal = validatePageTotal(expectedTotal, page.getTotalCount(), page.getItems().size(),
                    "給与");
            for (FreeeSalaryStatement s : page.getItems()) {
                if (!seen.add(String.valueOf(s.getId()))) {
                    throw contractError("給与明細IDの反復");
                }
                raw.add(s);
                if (raw.size() == expectedTotal) {
                    return mapSalaryStatements(raw, companyId, year, month, targetEngineerIds);
                }
                if (raw.size() > expectedTotal) {
                    throw contractError("給与total_count超過");
                }
            }
            if (raw.size() == expectedTotal) {
                // 0件（total_count=0かつ空配列）が正常な唯一の空ケース
                return mapSalaryStatements(raw, companyId, year, month, targetEngineerIds);
            }
            if (page.getItems().isEmpty()) {
                throw contractError("給与page途中の空配列");
            }
            offset += page.getItems().size();
        }
        throw contractError("給与pagination上限到達");
    }

    /**
     * 賞与一覧を公式root/field・total_count paginationで取得し（design §8.2）、
     * 現在companyの有効link＋非BP・未削除engineerでinner joinする（design §10.2）。
     */
    private List<PayrollStatementDto> fetchBonusStatements(long companyId, int year, int month,
                                                         Set<Long> targetEngineerIds) {
        List<FreeeBonusStatement> raw = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Integer expectedTotal = null;
        int offset = 0;
        for (int pageNo = 0; pageNo < maxPages; pageNo++) {
            JsonNode rawJson = bonusPageOrNull(companyId, year, month, offset, pageNo == 0);
            if (rawJson == null) {
                return new ArrayList<>(); // 賞与支給の無い月は正常な0件
            }
            FreeeStatementPage<FreeeBonusStatement> page = hrAdapter.bonusPage(rawJson);
            expectedTotal = validatePageTotal(expectedTotal, page.getTotalCount(), page.getItems().size(),
                    "賞与");
            for (FreeeBonusStatement s : page.getItems()) {
                if (!seen.add(String.valueOf(s.getId()))) {
                    throw contractError("賞与明細IDの反復");
                }
                raw.add(s);
                if (raw.size() == expectedTotal) {
                    return mapBonusStatements(raw, companyId, year, month, targetEngineerIds);
                }
                if (raw.size() > expectedTotal) {
                    throw contractError("賞与total_count超過");
                }
            }
            if (raw.size() == expectedTotal) {
                // 0件（total_count=0かつ空配列）が正常な唯一の空ケース
                return mapBonusStatements(raw, companyId, year, month, targetEngineerIds);
            }
            if (page.getItems().isEmpty()) {
                throw contractError("賞与page途中の空配列");
            }
            offset += page.getItems().size();
        }
        throw contractError("賞与pagination上限到達");
    }

    /**
     * 賞与明細一覧の1page取得。freee人事労務は賞与明細が1件も無い月を
     * 404（「この月の賞与明細はありません」）で返す（給与は200＋total_count=0）。
     * 先頭pageの404だけを「その月は賞与なし」としてnullで返し、途中pageの404は従来どおり異常として扱う。
     */
    private JsonNode bonusPageOrNull(long companyId, int year, int month, int offset, boolean firstPage) {
        try {
            return hrGet("/api/v1/bonuses/employee_payroll_statements",
                    statementQuery(companyId, year, month, offset));
        } catch (BusinessException ex) {
            if (firstPage && ex.getCode() == 404) {
                return null;
            }
            throw ex;
        }
    }

    private int validatePageTotal(Integer expectedTotal, int pageTotal, int pageSize, String what) {
        if (expectedTotal == null) {
            if (pageSize > pageTotal) {
                throw contractError(what + "total_count不整合");
            }
            return pageTotal;
        }
        if (pageTotal != expectedTotal) {
            throw contractError(what + "total_count変化");
        }
        return expectedTotal;
    }

    private Map<String, String> statementQuery(long companyId, int year, int month, int offset) {
        return Map.of("company_id", String.valueOf(companyId),
                "year", String.valueOf(year),
                "month", String.valueOf(month),
                "limit", String.valueOf(PAGE_SIZE),
                "offset", String.valueOf(offset));
    }

    /**
     * 現在companyの有効link（freee_company_id=現在company）だけを使い、
     * 非BP・未削除engineerとinner joinする。employee ID→{link, engineer}のmapを返す。
     */
    private Map<String, JoinedEngineer> buildLinkedEngineers(long companyId) {
        List<Engineer> engineers = engineerMapper.selectList(new LambdaQueryWrapper<>());
        Map<Long, Engineer> engineerMap = engineers.stream()
                .filter(e -> e.getDeletedFlag() == null || e.getDeletedFlag() == 0)
                .collect(Collectors.toMap(Engineer::getId, e -> e, (a, b) -> a));

        List<FreeeEmployeeLink> links = linkMapper.selectList(new LambdaQueryWrapper<>());
        Map<String, JoinedEngineer> out = new HashMap<>();
        for (FreeeEmployeeLink l : links) {
            if (l.getFreeeCompanyId() == null || l.getFreeeCompanyId() != companyId) {
                continue; // NULL/別companyのlegacy linkは給与に使わない（R04-6）
            }
            Engineer e = engineerMap.get(l.getEngineerId());
            if (e == null) {
                continue; // 削除済みengineerは除外
            }
            if ("BP".equalsIgnoreCase(e.getEmploymentType())) {
                continue; // BPへ変更済みは除外（R04-5）
            }
            out.put(l.getFreeeEmployeeId(), new JoinedEngineer(e, l));
        }
        return out;
    }

    private record JoinedEngineer(Engineer engineer, FreeeEmployeeLink link) {
    }

    private List<PayrollStatementDto> mapSalaryStatements(List<FreeeSalaryStatement> raw, long companyId,
                                                          int year, int month, Set<Long> targetEngineerIds) {
        Map<String, JoinedEngineer> joined = buildLinkedEngineers(companyId);
        List<PayrollStatementDto> out = new ArrayList<>();
        for (FreeeSalaryStatement s : raw) {
            JoinedEngineer je = joined.get(String.valueOf(s.getEmployeeId()));
            if (je == null) {
                continue; // 未対応freee従業員の金額は返さない（AC08）
            }
            if (targetEngineerIds != null && !targetEngineerIds.contains(je.engineer().getId())) {
                continue; // ドライラン対象外はDTO化も返却もしない（#1762）
            }
            PayrollStatementDto d = new PayrollStatementDto();
            d.setEngineerId(je.engineer().getId());
            d.setEngineerName(je.engineer().getFullName());
            d.setEmployeeId(String.valueOf(s.getEmployeeId()));
            d.setEmployeeNumber(s.getEmployeeNum());
            d.setYear(year);
            d.setMonth(month);
            d.setType("salary");
            d.setPayDate(s.getPayDate());
            d.setFixed(s.getFixed());
            d.setCalculationStatus(s.getCalcStatus());
            d.setGrossAmount(amountOrNull(s.getGrossPaymentAmount()));
            d.setDeductionAmount(amountOrNull(s.getTotalDeductionAmount()));
            d.setNetAmount(amountOrNull(s.getNetPaymentAmount()));
            d.setEmployerShareAmount(amountOrNull(s.getTotalDeductionEmployerShare()));
            List<PayrollItemDto> items = new ArrayList<>();
            for (FreeePayrollItem p : s.getPayments()) {
                items.add(item("PAYMENT", p));
            }
            for (FreeePayrollItem p : s.getDeductions()) {
                items.add(item("DEDUCTION", p));
            }
            for (FreeePayrollItem p : s.getDeductionsEmployerShare()) {
                items.add(item("EMPLOYER_SHARE", p));
            }
            d.setItems(items);
            out.add(d);
        }
        sortStatements(out);
        return out;
    }

    private List<PayrollStatementDto> mapBonusStatements(List<FreeeBonusStatement> raw, long companyId,
                                                         int year, int month, Set<Long> targetEngineerIds) {
        Map<String, JoinedEngineer> joined = buildLinkedEngineers(companyId);
        List<PayrollStatementDto> out = new ArrayList<>();
        for (FreeeBonusStatement s : raw) {
            JoinedEngineer je = joined.get(String.valueOf(s.getEmployeeId()));
            if (je == null) {
                continue; // 未対応freee従業員の金額は返さない（AC08）
            }
            if (targetEngineerIds != null && !targetEngineerIds.contains(je.engineer().getId())) {
                continue; // ドライラン対象外はDTO化も返却もしない（#1762）
            }
            PayrollStatementDto d = new PayrollStatementDto();
            d.setEngineerId(je.engineer().getId());
            d.setEngineerName(je.engineer().getFullName());
            d.setEmployeeId(String.valueOf(s.getEmployeeId()));
            d.setEmployeeNumber(s.getEmployeeNum());
            d.setYear(year);
            d.setMonth(month);
            d.setType("bonus");
            d.setPayDate(s.getPayDate());
            d.setFixed(s.getFixed());
            d.setCalculationStatus(s.getCalcStatus());
            d.setGrossAmount(amountOrNull(s.getGrossPaymentAmount()));
            d.setDeductionAmount(amountOrNull(s.getTotalDeductionAmount()));
            d.setNetAmount(amountOrNull(s.getNetPaymentAmount()));
            List<PayrollItemDto> items = new ArrayList<>();
            for (FreeePayrollItem p : s.getAllowances()) {
                items.add(item("ALLOWANCE", p));
            }
            for (FreeePayrollItem p : s.getDeductions()) {
                items.add(item("DEDUCTION", p));
            }
            d.setItems(items);
            out.add(d);
        }
        sortStatements(out);
        return out;
    }

    private PayrollItemDto item(String category, FreeePayrollItem p) {
        PayrollItemDto d = new PayrollItemDto();
        d.setCategory(category);
        d.setName(p.getName());
        d.setAmount(amountOrNull(p.getAmount()));
        return d;
    }

    /** 返却順は内部要員氏名、employee IDの安定sort（design §10.2）。 */
    private void sortStatements(List<PayrollStatementDto> out) {
        out.sort(java.util.Comparator
                .comparing(PayrollStatementDto::getEngineerName, java.util.Comparator.nullsLast(String::compareTo))
                .thenComparing(PayrollStatementDto::getEmployeeId,
                        java.util.Comparator.nullsLast(String::compareTo)));
    }

    private BigDecimal amountOrNull(String value) {
        // adapterが厳密検証済みなので安全。nullは計算中を意味し0へ変換しない。
        return value == null ? null : new BigDecimal(value.trim());
    }

    private BusinessException contractError(String detail) {
        return BusinessException.of(502, "error.payroll.contractError", detail);
    }

    @Override
    public void link(Long engineerId, String employeeId, Long userId) {
        FreeeConnection c = latestActiveRow();
        if (c == null || c.getCompanyId() == null) {
            throw BusinessException.of("error.payroll.notConnected");
        }
        if (!STATUS_CONNECTED.equals(c.getConnectionStatus())) {
            throw BusinessException.of("error.payroll.reauthRequired");
        }
        if (employeeId == null || employeeId.isBlank()) {
            throw BusinessException.of(400, "error.payroll.invalidEmployeeId");
        }
        // 外部HTTP（従業員一覧の存在検証）はDB transaction外で実行する（REV-005）。
        boolean exists = fetchAllEmployees(c.getCompanyId()).stream()
                .anyMatch(e -> String.valueOf(e.getId()).equals(employeeId));
        if (!exists) {
            throw BusinessException.of(400, "error.payroll.invalidEmployeeId");
        }

        Engineer e = engineerMapper.selectById(engineerId);
        if (e == null) {
            throw BusinessException.of(400, "error.payroll.invalidEngineer");
        }
        if ("BP".equalsIgnoreCase(e.getEmploymentType())) {
            throw BusinessException.of("error.payroll.bpExcluded");
        }

        // 同一company×同一employeeの既存linkとの競合は409（unique constraintでも防御）
        FreeeEmployeeLink conflict = linkMapper.selectOne(new LambdaQueryWrapper<FreeeEmployeeLink>()
                .eq(FreeeEmployeeLink::getFreeeCompanyId, c.getCompanyId())
                .eq(FreeeEmployeeLink::getFreeeEmployeeId, employeeId));
        if (conflict != null && !conflict.getEngineerId().equals(engineerId)) {
            throw BusinessException.of(409, "error.payroll.duplicateEmployeeLink");
        }

        // engineerの既存row（他company含む）は明示的な再対応付けで現在companyへ更新する（R04-6）
        FreeeEmployeeLink old = linkMapper.selectOne(new LambdaQueryWrapper<FreeeEmployeeLink>()
                .eq(FreeeEmployeeLink::getEngineerId, engineerId));
        FreeeEmployeeLink x = old == null ? new FreeeEmployeeLink() : old;
        x.setEngineerId(engineerId);
        x.setFreeeEmployeeId(employeeId);
        x.setFreeeCompanyId(c.getCompanyId());
        x.setConfirmedAt(LocalDateTime.now());
        // 認証主体はcontrollerから一貫して渡す（SecurityUtilsをservice内で二重取得しない）
        x.setConfirmedBy(userId);

        try {
            inTransaction(() -> {
                linkMapper.deleteSoftDeletedConflicts(engineerId, employeeId, c.getCompanyId());
                if (old == null) {
                    linkMapper.insert(x);
                } else {
                    linkMapper.updateById(x);
                }
                return null;
            });
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw BusinessException.of(409, "error.payroll.duplicateEmployeeLink");
        }
    }

    @Override
    public void unlink(Long engineerId) {
        FreeeConnection c = latestActiveRow();
        if (c == null || c.getCompanyId() == null) {
            throw BusinessException.of("error.payroll.notConnected");
        }
        FreeeEmployeeLink x = linkMapper.selectOne(new LambdaQueryWrapper<FreeeEmployeeLink>()
                .eq(FreeeEmployeeLink::getEngineerId, engineerId));
        if (x == null) {
            return;
        }
        // 他companyのlinkは解除対象にしない（IDOR防止）。NULL legacy linkは解除可。
        if (x.getFreeeCompanyId() != null && !x.getFreeeCompanyId().equals(c.getCompanyId())) {
            throw BusinessException.of(400, "error.payroll.companyMismatchLink");
        }
        linkMapper.deleteByEngineerIdHard(engineerId);
    }

    /**
     * HR API（HFP-01）用の認証付きGET。base URLはhrApiBase。
     * queryはUriComponentsBuilderで組み立て、company/year/month/limit/offsetを文字列連結しない。
     */
    private JsonNode hrGet(String path, Map<String, String> queryParams) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(path);
        if (queryParams != null) {
            queryParams.forEach(builder::queryParam);
        }
        String uri = builder.build().toUriString();
        return executeWithRetry(hrApiBase, uri, HttpMethod.GET, null, null, null, true);
    }

    /**
     * S11 T072共通基盤: 認証付きGET。401はrefresh 1回＋再試行、429はbackoff、
     * timeout/5xxは503へ変換する。tokenはログへ出力しない。
     */
    @Override
    public JsonNode apiGet(String path) {
        return executeWithRetry(apiBase, path, HttpMethod.GET, null, null, null, false);
    }

    /**
     * S11 T072共通基盤: 認証付きPOST。冪等キーと相関IDをヘッダーへ付与し、
     * 401はrefresh 1回＋再試行、429はbackoff、timeout/5xxは503へ変換する。
     */
    @Override
    public JsonNode apiPost(String path, Object body, String idempotencyKey, String correlationId) {
        return executeWithRetry(apiBase, path, HttpMethod.POST, body, idempotencyKey, correlationId, false);
    }

    @Override
    public Long connectedCompanyId() {
        if (!connected()) {
            return null;
        }
        FreeeConnection c = latestActiveRow();
        return c == null ? null : c.getCompanyId();
    }

    @Override
    public JsonNode hrApiGet(String path, Map<String, String> query) {
        return hrGet(path, query);
    }

    @Override
    public JsonNode hrApiPut(String path, Object body, String correlationId) {
        return executeWithRetry(hrApiBase, path, HttpMethod.PUT, body, null, correlationId, false);
    }

    private JsonNode executeWithRetry(String baseUrl, String path, HttpMethod method, Object body,
                                      String idempotencyKey, String correlationId) {
        return executeWithRetry(baseUrl, path, method, body, idempotencyKey, correlationId, false);
    }

    /**
     * 認証付きHTTPの共通実行（design §11 error matrix）。
     * <ul>
     *   <li>401はerror codeを分類: expired_access_token等→refresh 1回＋元GET 1回、
     *       re_authorization_required→REAUTH_REQUIRED、user_do_not_have_permission→403（retryなし）、
     *       未知codeはrefresh 1回の後に失敗（無限refreshしない）</li>
     *   <li>429はRetry-After/backoffで最大3回。Retry-Afterが内部待機の上限より
     *       長い場合と再試行を使い切った場合は、接続の送信を止めたうえで待つ秒数を
     *       例外に載せて呼び出し側に残りを止めさせる</li>
     *   <li>GETの5xx/timeoutはretryServerErrors時のみ最大2回（S11のapiGet/apiPostは従来どおり即503）</li>
     *   <li>403/404/400等はretryしない</li>
     * </ul>
     */
    private JsonNode executeWithRetry(String baseUrl, String path, HttpMethod method, Object body,
                                      String idempotencyKey, String correlationId,
                                      boolean retryServerErrors) {
        if (!enabled) {
            // #1183: 無効化後は残っているaccess tokenの期限内でもfreee（給与・人事労務）へ通信しない。
            throw BusinessException.of(400, "error.payroll.freeeDisabled");
        }
        if (path == null || path.isBlank()) {
            throw BusinessException.of(400, "error.payroll.invalidPath");
        }
        // 内部相関ID: 呼出側が指定しなければ生成し、障害時logとX-Correlation-IDヘッダーに使う（REV-007 / R07-5）
        String correlation = (correlationId == null || correlationId.isBlank())
                ? UUID.randomUUID().toString() : correlationId;
        FreeeConnection c = latestActiveRow();
        if (c == null) {
            throw BusinessException.of("error.payroll.notConnected");
        }
        if (c.getTokenExpiresAt() != null && c.getTokenExpiresAt().isBefore(LocalDateTime.now().plusMinutes(1))) {
            applicationContext.getBean(FreeeIntegrationService.class).refresh();
            c = latestActiveRow();
        }
        // #1711: 接続が送信抑制中（利用制限・レート制限）はfreeeへ送らずに待たせる。
        // 抑制が解けるまでの残り秒数を例外に載せ、呼び出し側がその時刻まで
        // 一度で待てるようにする（短い間隔で空振りさせない）。
        if (c.getSendSuspendedUntil() != null && c.getSendSuspendedUntil().isAfter(LocalDateTime.now())) {
            throw BusinessException.rateLimited("RATE_LIMITED".equals(c.getSendSuspensionKind())
                    ? "error.payroll.rateLimited" : "error.payroll.rateLimitSuspected",
                    remainingSeconds(c.getSendSuspendedUntil()));
        }
        HttpHeaders h = headers(method, decrypt(c.getAccessTokenEncrypted()), idempotencyKey, correlation);
        // 401はrefresh 1回に限定する（platform-invariants §7: 無限refreshしない）。
        boolean refreshed = false;
        int rateLimitAttempts = 0;
        int serverErrorAttempts = 0;
        while (true) {
            try {
                HttpEntity<?> entity = body == null ? new HttpEntity<>(h) : new HttpEntity<>(body, h);
                JsonNode result = restTemplate.exchange(baseUrl + path, method, entity, JsonNode.class).getBody();
                // #1711: 成功したら送信抑制（利用制限の疑い等）を解く。ただし書き込みの403の印
                // （FORBIDDEN_SUSPECT_WRITE / FORBIDDEN_CONFIRMED_WRITE）は、読み取りの成功では
                // 消さない。読み取り権限だけある接続では、送信前のGET成功で印が消えると送信403が
                // 毎回「初めての403」になり、権限不足と確定しないまま待機を繰り返すため。
                // 読み取りの権限確定（FORBIDDEN_CONFIRMED）は、GET成功で権限が直ったと言える
                // ため消す（残すと後日の一時的な403まで権限不足として即時失敗させる）。
                if (c.getSendSuspensionKind() != null) {
                    if (isWriteMethod(method)) {
                        connectionMapper.clearSendSuspension(c.getId(), LocalDateTime.now());
                        c.setSendSuspensionKind(null);
                        c.setSendSuspendedUntil(null);
                    } else if ("FORBIDDEN_SUSPECT".equals(c.getSendSuspensionKind())
                            || "FORBIDDEN_CONFIRMED".equals(c.getSendSuspensionKind())
                            || "RATE_LIMITED".equals(c.getSendSuspensionKind())) {
                        connectionMapper.clearReadSendSuspension(c.getId(), LocalDateTime.now());
                        c.setSendSuspensionKind(null);
                        c.setSendSuspendedUntil(null);
                    }
                }
                return result;
            } catch (org.springframework.web.client.HttpClientErrorException.Unauthorized ex) {
                String code = errorCode(ex.getResponseBodyAsByteArray());
                if ("re_authorization_required".equals(code)) {
                    // REV-009: entity全体ではなくconnection_statusだけをtargeted UPDATEする。
                    // #1717: 401になったトークンの版のままのときだけ遷移し、接続し直し後の
                    // 新しい接続を古い401で再認証必要にしない。
                    connectionMapper.updateConnectionStatusCas(c.getId(), tokenVersionOf(c),
                            STATUS_REAUTH_REQUIRED);
                    throw BusinessException.of("error.payroll.reauthRequired");
                }
                if ("user_do_not_have_permission".equals(code)) {
                    throw BusinessException.of(403, "error.payroll.permissionDenied");
                }
                if (refreshed) {
                    log.warn("freee API unauthorized after refresh: status=401 code={} requestId={} correlationId={}",
                            code == null ? "-" : code, requestId(ex), correlation);
                    // HTTP 401にしない（SES.apiがセッション期限切れと誤認して /login へ飛ばすため）。
                    // reauthRequired と同様に業務エラーとして 400 を返す。
                    throw BusinessException.of(400, "error.payroll.tokenError");
                }
                // #1717: 401になったトークンの版を渡し、既に更新済みなら外部refreshしない
                applicationContext.getBean(FreeeIntegrationService.class).refreshForced(tokenVersionOf(c));
                c = latestActiveRow();
                h = headers(method, decrypt(c.getAccessTokenEncrypted()), idempotencyKey, correlation);
                refreshed = true;
            } catch (org.springframework.web.client.HttpClientErrorException.TooManyRequests ex) {
                rateLimitAttempts++;
                Integer retryAfterSeconds = retryAfterSeconds(ex);
                // Retry-Afterが内部待機の上限より長い場合は、指示に反して早く
                // 再試行しない。再試行を使い切った場合も含め、接続の送信を
                // Retry-Afterの間止めたうえで（#1716）、待つ秒数を例外に載せて
                // 呼び出し側（裏ジョブ）に残りを止めて待たせる（#1715）。
                if (rateLimitAttempts >= 3
                        || (retryAfterSeconds != null && retryAfterSeconds * 1000L > MAX_BACKOFF_MS)) {
                    long waitMs = retryAfterMillis(ex);
                    int waitSeconds = (int) Math.max(1, waitMs / 1000);
                    // 書き込み403の印・権限確定の印は429で上書きしない（#1711）。
                    // RATE_LIMITEDに変わると読み取りの成功で消え、送信403が再び
                    // 「初めての403」になって権限確定が遅れるため、期限だけ延ばす。
                    String suspensionKind = "FORBIDDEN_SUSPECT_WRITE".equals(c.getSendSuspensionKind())
                            || "FORBIDDEN_CONFIRMED".equals(c.getSendSuspensionKind())
                            || "FORBIDDEN_CONFIRMED_WRITE".equals(c.getSendSuspensionKind())
                            ? c.getSendSuspensionKind() : "RATE_LIMITED";
                    connectionMapper.suspendSending(c.getId(), suspensionKind,
                            LocalDateTime.now().plusSeconds(waitSeconds),
                            LocalDateTime.now());
                    log.warn("freee API rate limit exceeded: status=429 retryAfterSeconds={} requestId={} correlationId={}",
                            retryAfterSeconds, requestId(ex), correlation);
                    throw BusinessException.rateLimited("error.payroll.rateLimited", waitSeconds);
                }
                sleepBackoff(rateLimitAttempts, ex, correlation);
            } catch (HttpServerErrorException ex) {
                // 5xx
                if (!retryServerErrors || serverErrorAttempts >= 2) {
                    log.warn("freee API server error: status={} requestId={} correlationId={}",
                            ex.getStatusCode().value(), requestId(ex), correlation);
                    throw BusinessException.of(503, "error.payroll.providerUnavailable");
                }
                serverErrorAttempts++;
                sleepRetry(ex, correlation);
            } catch (ResourceAccessException ex) {
                // timeout（saasRestTemplate 5s/15s）
                if (!retryServerErrors || serverErrorAttempts >= 2) {
                    log.warn("freee API timeout: type={} correlationId={}",
                            ex.getClass().getSimpleName(), correlation);
                    throw BusinessException.of(503, "error.payroll.providerUnavailable");
                }
                serverErrorAttempts++;
                sleepRetry(ex, correlation);
            } catch (HttpClientErrorException ex) {
                // 4xxはretryしない（人手修正待ち）
                if (ex.getStatusCode().value() == 403) {
                    // #1711: freeeの利用制限は403で返り約10分で回復する。初めての403は
                    // 利用制限の可能性として接続の送信を止め、待った後も403なら権限誤りとする。
                    // エラーの種別だけを秘密を除いてログに残す。
                    String code = errorCode(ex.getResponseBodyAsByteArray());
                    Integer suspectWaitSeconds = registerForbidden(c, code, method);
                    log.warn("freee API forbidden: status=403 error_type={} confirmed={} requestId={} correlationId={}",
                            safeCode(code), suspectWaitSeconds == null, requestId(ex), correlation);
                    if (suspectWaitSeconds == null) {
                        throw BusinessException.of(403, "error.payroll.permissionDenied");
                    }
                    // 抑制が解けるまでの残り秒数を載せ、呼び出し側が約10分を
                    // 一度で待てるようにする（60秒刻みの空振りをしない）。
                    throw BusinessException.rateLimited(
                            "error.payroll.rateLimitSuspected", suspectWaitSeconds);
                }
                if (ex.getStatusCode().value() == 404) {
                    log.warn("freee API not found: status=404 requestId={} correlationId={}",
                            requestId(ex), correlation);
                    throw BusinessException.of(404, "error.payroll.notFound");
                }
                log.warn("freee API rejected: status={} requestId={} correlationId={}",
                        ex.getStatusCode().value(), requestId(ex), correlation);
                throw BusinessException.of(400, "error.payroll.providerRejected");
            } catch (Exception ex) {
                log.warn("freee API failure: type={} correlationId={}",
                        ex.getClass().getSimpleName(), correlation);
                throw BusinessException.of(503, "error.payroll.providerUnavailable");
            }
        }
    }

    /** 書き込み系のHTTPメソッドか（403の印の付け方・消し方を読み取りと分ける。#1711）。 */
    private static boolean isWriteMethod(HttpMethod method) {
        return method != null && !HttpMethod.GET.equals(method) && !HttpMethod.HEAD.equals(method);
    }

    /**
     * 403の記録（#1711）。権限誤りと確定したら null、利用制限の可能性として
     * 接続の送信を約10分止めたら、抑制が解けるまでの残り秒数を返す。
     *
     * <p>印は読み取りの403（FORBIDDEN_SUSPECT / FORBIDDEN_CONFIRMED）と書き込みの403
     * （FORBIDDEN_SUSPECT_WRITE / FORBIDDEN_CONFIRMED_WRITE）を分ける。書き込みの印は
     * 書き込みの成功でだけ消えるため、送信前のGETが成功しても残り、待機明けの送信403で
     * 権限不足と確定する。書き込みの疑いの印がある接続で読み取りの403が確定しても、
     * 読み取り確定へ落とさず書き込み確定へ寄せる（読み取り確定にするとGET成功で消え、
     * 書き込みの印まで失われるため。会計側 IntegrationConnectionServiceImpl と同じ）。
     * 読み取りの確定印はGET成功で消えるため、権限を直した後の
     * 一時的な403は初回として待つ。印を付けてから1時間を超えた後の403は、待機直後の
     * 試行ではないため初回として扱い直す（会計側 IntegrationConnectionServiceImpl と
     * 同じ考え方）。</p>
     */
    private Integer registerForbidden(FreeeConnection c, String code, HttpMethod method) {
        LocalDateTime now = LocalDateTime.now();
        boolean write = isWriteMethod(method);
        // 確定の印は、今回の403が読み取りでも、書き込みの疑いの印が既にあれば
        // 書き込み確定へ寄せて印を落とさない（下の待機明け確定と
        // user_do_not_have_permission の即時確定の両方に効く）。
        String confirmedKind = write || "FORBIDDEN_SUSPECT_WRITE".equals(c.getSendSuspensionKind())
                ? "FORBIDDEN_CONFIRMED_WRITE" : "FORBIDDEN_CONFIRMED";
        if ("FORBIDDEN_CONFIRMED".equals(c.getSendSuspensionKind())
                || "FORBIDDEN_CONFIRMED_WRITE".equals(c.getSendSuspensionKind())) {
            // 既に権限不足と確定している。反対側の403で印を上書きしない
            // （書き込み確定を読み取り確定へ落とすとGET成功で消え、送信403が
            // 再び初回扱いになって確定が遅れるため）。期限だけ確定状態に戻す。
            connectionMapper.suspendSending(c.getId(), c.getSendSuspensionKind(), null, now);
            return null;
        }
        if ("user_do_not_have_permission".equals(code)) {
            connectionMapper.suspendSending(c.getId(), confirmedKind, null, now);
            return null;
        }
        String suspectKind = write ? "FORBIDDEN_SUSPECT_WRITE" : "FORBIDDEN_SUSPECT";
        if ("FORBIDDEN_SUSPECT".equals(c.getSendSuspensionKind())
                || "FORBIDDEN_SUSPECT_WRITE".equals(c.getSendSuspensionKind())) {
            if (c.getSendSuspendedUntil() != null && c.getSendSuspendedUntil().isAfter(now)) {
                // 抑制中にもう一度403が返った場合（競合等）は残り時間だけ待たせる
                return remainingSeconds(c.getSendSuspendedUntil());
            }
            if (c.getSendSuspendedUntil() != null
                    && c.getSendSuspendedUntil()
                            .plusSeconds(FORBIDDEN_SUSPECT_STALE_SECONDS - FORBIDDEN_SUSPEND_SECONDS)
                            .isBefore(now)) {
                // 印を付けてから1時間を超えている。前回の403と結び付けて権限誤りと
                // 確定せず、今回の403を初回として扱い直す。
                connectionMapper.suspendSending(c.getId(), suspectKind,
                        now.plusSeconds(FORBIDDEN_SUSPEND_SECONDS), now);
                return FORBIDDEN_SUSPEND_SECONDS;
            }
            // 約10分待った後の試行でも403。権限誤りと確定する
            connectionMapper.suspendSending(c.getId(), confirmedKind, null, now);
            return null;
        }
        connectionMapper.suspendSending(c.getId(), suspectKind,
                now.plusSeconds(FORBIDDEN_SUSPEND_SECONDS), now);
        return FORBIDDEN_SUSPEND_SECONDS;
    }

    /** 抑制解除までの残り秒数（切り上げ、最低1秒）。 */
    private int remainingSeconds(LocalDateTime suspendedUntil) {
        long millis = java.time.Duration.between(LocalDateTime.now(), suspendedUntil).toMillis();
        return (int) Math.max(1, (millis + 999) / 1000);
    }

    /** 公式X-Request-Id（障害調査用の非秘密識別子）。無ければ「-」。 */
    private String requestId(org.springframework.web.client.HttpStatusCodeException ex) {
        if (ex.getResponseHeaders() == null) {
            return "-";
        }
        String rid = ex.getResponseHeaders().getFirst("X-Request-Id");
        return rid == null || rid.isBlank() ? "-" : rid;
    }

    /** Retry-After（秒）をミリ秒へ。無ければ既定の待機30秒、上限1時間（送信抑制用）。 */
    private long retryAfterMillis(HttpClientErrorException ex) {
        String retryAfter = ex.getResponseHeaders() == null ? null
                : ex.getResponseHeaders().getFirst("Retry-After");
        if (retryAfter != null) {
            try {
                long seconds = Long.parseLong(retryAfter.trim());
                return Math.min(3600L, Math.max(1L, seconds)) * 1000L;
            } catch (NumberFormatException ignored) {
                // headerがRFC準拠でない場合は既定の待機
            }
        }
        return MAX_BACKOFF_MS;
    }

    /** 429応答のRetry-After（秒）。読めなければnull。 */
    private Integer retryAfterSeconds(HttpClientErrorException ex) {
        String retryAfter = ex.getResponseHeaders() == null ? null
                : ex.getResponseHeaders().getFirst("Retry-After");
        if (retryAfter == null) {
            return null;
        }
        try {
            long seconds = Long.parseLong(retryAfter.trim());
            return seconds < 0 ? null : (int) Math.min(seconds, Integer.MAX_VALUE);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    /** 429時のexponential backoff + jitter。Retry-After（秒）があればそれを上限内で尊重する。 */
    private void sleepBackoff(int attempt, HttpClientErrorException ex, String correlationId) {
        long base = 500L * (1L << (attempt - 1));
        long jitter = new SecureRandom().nextLong(0, base);
        long wait = Math.min(MAX_BACKOFF_MS, base + jitter);
        String retryAfter = ex.getResponseHeaders() == null ? null
                : ex.getResponseHeaders().getFirst("Retry-After");
        if (retryAfter != null) {
            try {
                long seconds = Long.parseLong(retryAfter.trim());
                wait = Math.min(MAX_BACKOFF_MS, Math.max(0, seconds * 1000L));
            } catch (NumberFormatException ignored) {
                // headerがRFC準拠でない場合はbackoffのまま
            }
        }
        log.warn("freee API rate limited (429), retrying in {}ms: status={} requestId={} correlationId={}",
                wait, ex.getStatusCode().value(), requestId(ex), correlationId);
        sleepInterruptibly(wait);
    }

    /** 5xx/timeout retryの待機。上限付き。 */
    private void sleepRetry(Exception ex, String correlationId) {
        long wait = Math.min(MAX_BACKOFF_MS, 1000L);
        log.warn("freee API server error, retrying in {}ms: correlationId={}", wait, correlationId);
        sleepInterruptibly(wait);
    }

    private void sleepInterruptibly(long wait) {
        try {
            sleeper.sleep(wait);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw BusinessException.of(503, "error.payroll.providerUnavailable");
        }
    }

    private HttpHeaders headers(HttpMethod method, String accessToken,
                                 String idempotencyKey, String correlationId) {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(accessToken);
        h.setAccept(List.of(MediaType.APPLICATION_JSON));
        if (HttpMethod.POST.equals(method) || HttpMethod.PUT.equals(method) || HttpMethod.PATCH.equals(method)) {
            h.setContentType(MediaType.APPLICATION_JSON);
        }
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            h.set("Idempotency-Key", idempotencyKey);
        }
        if (correlationId != null && !correlationId.isBlank()) {
            h.set("X-Correlation-ID", correlationId);
        }
        return h;
    }

    /**
     * OAuth token/revoke endpointへのform POST。自動retryしない。
     * 2xxはresponse、4xxはHttpClientErrorExceptionをそのまま再throw（呼出側がcodeを判定する）、
     * timeout/5xx/応答不明は503 BusinessException。秘密は例外message/ログへ出さない。
     */
    private JsonNode tokenEndpointPost(String path, MultiValueMap<String, String> form, String correlationId) {
        if (!enabled) {
            // freee連携が無効の間はclient設定が無いことがあり、token endpoint（code交換・更新・失効）へ空のclient設定を
            // 送らない（FINAL-FIX P3-1）。接続行が残っていても使えない扱いにし、行と状態は変えない
            throw BusinessException.of("error.payroll.configIncomplete");
        }
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        if (correlationId != null && !correlationId.isBlank()) {
            h.set("X-Correlation-ID", correlationId);
        }
        try {
            return restTemplate.postForObject(oauthBase + path, new HttpEntity<>(form, h), JsonNode.class);
        } catch (HttpClientErrorException ex) {
            throw ex;
        } catch (ResourceAccessException ex) {
            throw BusinessException.of(503, "error.payroll.providerUnavailable");
        } catch (Exception ex) {
            // 障害調査用に例外型だけを記録する（form/tokenは出さない。REV-007）
            log.warn("freee OAuth token endpoint POST failed: type={} correlationId={}",
                    ex.getClass().getSimpleName(),
                    correlationId == null || correlationId.isBlank() ? "-" : correlationId);
            throw BusinessException.of("error.payroll.oauthFailed");
        }
    }

    @Override
    public void refresh() {
        refreshInternal(false, null);
    }

    @Override
    public void refreshForced() {
        refreshInternal(true, null);
    }

    @Override
    public void refreshForced(Integer observedTokenVersion) {
        refreshInternal(true, observedTokenVersion);
    }

    /**
     * トークン更新（#1717: 会計接続と同じリース＋token_version方式。複数台でも守られる）。
     * <ol>
     *   <li>リース獲得CAS: token_version が観測版と一致しリースが空いている台だけが進む。
     *       敗者は待って版の進行を見れば、外部refreshせずに新しいトークンで続ける</li>
     *   <li>TX外: tokenEndpointPost（ロックをHTTP中に保持しない）</li>
     *   <li>確定Fencing CAS: 版とリースが開始時のままのときだけ保存する。
     *       接続し直しが先に確定していたら結果を捨てる</li>
     * </ol>
     * invalid_grant でも、DBの版が進んでいれば（他台が更新済み／接続し直し済み）
     * REAUTH_REQUIREDにせず処理を続ける。本当に失効しているときだけ遷移する。
     * S15-P1-02: 応答に refresh_token が無い場合は旧tokenへフォールバックせず REAUTH。
     */
    private void refreshInternal(boolean force, Integer observedTokenVersionArg) {
        refreshLock.lock();
        try {
            RefreshClaim claim = claimRefreshLease(force, observedTokenVersionArg);
            if (claim == null) {
                return;
            }

            JsonNode n;
            try {
                MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
                form.add("grant_type", "refresh_token");
                form.add("refresh_token", claim.plainRefreshToken());
                form.add("client_id", clientId);
                form.add("client_secret", clientSecret);
                n = tokenEndpointPost(OAUTH_TOKEN, form, null);
            } catch (HttpClientErrorException ex) {
                String code = errorCode(ex.getResponseBodyAsByteArray());
                if ("invalid_grant".equals(code) || "re_authorization_required".equals(code)) {
                    // 失効はREAUTH_REQUIREDへ記録し、無限refreshしない（R03-4）。
                    // ただし版・リースが変わっていたら（他台の更新／接続し直しが先に確定）
                    // 遷移せず、新しいトークンで処理を続ける（#1717）。
                    if (persistReauthRequiredCas(claim) == 0) {
                        log.info("freeeトークン更新: DBのトークンが既に新しいため再認証必要にしません");
                        return;
                    }
                    throw BusinessException.of("error.payroll.reauthRequired");
                }
                connectionMapper.releaseRefreshLeaseCas(claim.connectionId(), claim.leaseToken(),
                        LocalDateTime.now());
                throw BusinessException.of("error.payroll.oauthFailed");
            } catch (BusinessException ex) {
                connectionMapper.releaseRefreshLeaseCas(claim.connectionId(), claim.leaseToken(),
                        LocalDateTime.now());
                throw ex;
            } catch (Exception e) {
                connectionMapper.releaseRefreshLeaseCas(claim.connectionId(), claim.leaseToken(),
                        LocalDateTime.now());
                throw BusinessException.of("error.payroll.tokenError");
            }

            String accessToken = requiredToken(n, "access_token");
            // refresh tokenの新値は必須。欠落時に旧tokenを再利用しない（R03-3 / S15-P1-02）。
            String newRefreshToken = n == null ? "" : n.path("refresh_token").asText("");
            if (newRefreshToken.isBlank()) {
                if (persistReauthRequiredCas(claim) == 0) {
                    return;
                }
                throw BusinessException.of("error.payroll.reauthRequired");
            }
            long expiresIn = n.path("expires_in").asLong(0);
            if (expiresIn <= 0) {
                connectionMapper.releaseRefreshLeaseCas(claim.connectionId(), claim.leaseToken(),
                        LocalDateTime.now());
                throw BusinessException.of("error.payroll.oauthFailed");
            }

            String accessEnc = encrypt(accessToken);
            String refreshEnc = encrypt(newRefreshToken);
            LocalDateTime expiresAt = LocalDateTime.now().plusSeconds(expiresIn);

            int committed = inTransaction(() -> connectionMapper.commitRefreshTokenCas(
                    claim.connectionId(), claim.observedTokenVersion(), claim.leaseToken(),
                    accessEnc, refreshEnc, expiresAt, LocalDateTime.now()));
            if (committed == 0) {
                // 接続し直し／他台の更新が先に確定した。自分の結果は捨て、DBの新しいトークンで続ける
                log.info("freeeトークン更新: 確定CASが競合したため結果を捨てます");
                return;
            }
            // 同一オブジェクトを再読込する呼出側（unit testのmock等）にも新しい値を反映する
            claim.connection().setAccessTokenEncrypted(accessEnc);
            claim.connection().setRefreshTokenEncrypted(refreshEnc);
            claim.connection().setTokenExpiresAt(expiresAt);
            claim.connection().setConnectionStatus(STATUS_CONNECTED);
            claim.connection().setTokenVersion(claim.observedTokenVersion() + 1);
            claim.connection().setRefreshLeaseToken(null);
            claim.connection().setRefreshLeaseExpiresAt(null);
        } finally {
            refreshLock.unlock();
        }
    }

    /**
     * リース獲得（#1717）。更新が不要（期限に余裕／観測版よりDBが新しい／敗者が勝者の
     * 完了を見た）なら null を返し、呼出側は外部refreshせずに続ける。
     */
    private RefreshClaim claimRefreshLease(boolean force, Integer observedTokenVersionArg) {
        FreeeConnection c = latestActiveRow();
        if (c == null) {
            throw BusinessException.of("error.payroll.notConnected");
        }
        int observedVersion = tokenVersionOf(c);
        // 401になった版よりDBが新しければ、既に更新済みなので外部refreshしない（#1717）
        if (observedTokenVersionArg != null && observedVersion > observedTokenVersionArg) {
            return null;
        }
        // 別thread／別台が更新済みで有効期限に余裕があれば外部refreshしない。
        // 401経路（force）はローカル期限に依らず必ず行う。
        if (!force && c.getTokenExpiresAt() != null
                && c.getTokenExpiresAt().isAfter(LocalDateTime.now().plusMinutes(1))) {
            return null;
        }
        if (isBlank(c.getRefreshTokenEncrypted())) {
            throw BusinessException.of("error.payroll.notConnected");
        }
        String leaseToken = UUID.randomUUID().toString();
        LocalDateTime now = LocalDateTime.now();
        int claimed = connectionMapper.claimRefreshLeaseCas(
                c.getId(), observedVersion, leaseToken, now.plusSeconds(45), now);
        if (claimed == 1) {
            return new RefreshClaim(c, observedVersion, leaseToken, decrypt(c.getRefreshTokenEncrypted()));
        }
        // 敗者: 他台がリース保有中か、既に更新完了している。待って版の進行を見る
        long[] backoffs = {500, 1000, 2000};
        for (long sleepMs : backoffs) {
            sleepInterruptibly(sleepMs);
            FreeeConnection state = latestActiveRow();
            if (state == null) {
                throw BusinessException.of("error.payroll.notConnected");
            }
            int currentVersion = tokenVersionOf(state);
            if (currentVersion > observedVersion) {
                // 他台が更新完了（または接続し直し済み）。新しいトークンで続ける
                return null;
            }
            if (state.getRefreshLeaseExpiresAt() == null
                    || state.getRefreshLeaseExpiresAt().isBefore(LocalDateTime.now())) {
                // リース失効。自分で獲得し直す
                if (isBlank(state.getRefreshTokenEncrypted())) {
                    throw BusinessException.of("error.payroll.notConnected");
                }
                now = LocalDateTime.now();
                claimed = connectionMapper.claimRefreshLeaseCas(
                        state.getId(), currentVersion, leaseToken, now.plusSeconds(45), now);
                if (claimed == 1) {
                    return new RefreshClaim(state, currentVersion, leaseToken,
                            decrypt(state.getRefreshTokenEncrypted()));
                }
            }
        }
        throw new com.ses.common.exception.TokenRefreshInProgressException(c.getId());
    }

    /**
     * REAUTH_REQUIREDの永続化（REV-002 / S15-P1-01、#1717で版・リース照合付き）。
     * refresh HTTPはTX外のため、独立REQUIRES_NEW（{@link FreeeReauthMarker}）または
     * unit test用の直接UPDATEで即コミットする。遷移したら1、版・リースが変わって
     * いたら（他台の更新／接続し直しが先に確定）0を返す。
     */
    private int persistReauthRequiredCas(RefreshClaim claim) {
        if (reauthMarker != null) {
            return reauthMarker.markReauthRequiredCas(claim.connectionId(),
                    claim.observedTokenVersion(), claim.leaseToken());
        }
        // unit test（proxy無し・reauthMarker null）のフォールバック
        return connectionMapper.markReauthRequiredCas(claim.connectionId(),
                claim.observedTokenVersion(), claim.leaseToken(), LocalDateTime.now());
    }

    private HttpHeaders headersForm() {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        return h;
    }

    private String encrypt(String plain) {
        try {
            byte[] iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            return Base64.getEncoder().encodeToString(iv) + ":"
                    + Base64.getEncoder().encodeToString(c.doFinal(plain.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String decrypt(String val) {
        try {
            String[] p = val.split(":");
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.getDecoder().decode(p[0])));
            return new String(c.doFinal(Base64.getDecoder().decode(p[1])), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw BusinessException.of("error.payroll.tokenError");
        }
    }

    private SecretKeySpec key() {
        byte[] b = Arrays.copyOf(encryptionKey.getBytes(StandardCharsets.UTF_8), 32);
        return new SecretKeySpec(b, "AES");
    }
}
