package com.ses.featureenablement.service;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.config.OidcLoginTestSupport;
import com.ses.config.OidcLoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.ProductionBootstrapMode;
import com.ses.entity.SysUser;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import com.ses.mapper.SysUserMapper;
import com.ses.service.security.BreakGlassService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * FE-A05（design §11.2、FE-AC-003-03）: 機能の開放の行為者は、prod では IdP が MFA を保証した OIDC の session の有効な管理者だけ。
 * break-glass の incident の属性・bootstrap の session・break-glass の username・lock 中・無効・削除済み・管理者以外は 403。
 * prod 以外は local の form login も許す。
 *
 * <p>OIDC の主体は {@link OidcLoginTestSupport#login}（実際の {@code OidcLoginUserService} の経路）で作る。IdP の MFA の保証は
 * ID token の amr／acr で決まり、試験が直接は決めない。session に local の MFA の印（{@code SES_MFA_VERIFIED}）を手で立てて通す形は
 * 使わない: その印を立てられるのは break-glass の username と bootstrap の最中の session だけで、OIDC の管理者には立たないため、
 * 印を要求していた以前の判定は prod で誰も通さなかった（独立再確認 A-P1-1）。印は「立てても通らない」ことの確認にだけ使う。
 */
class FeatureEnablementActorPolicyTest {

    private static final Instant NOW = Instant.parse("2026-11-23T01:00:00Z");
    private static final String TENANT = "default";
    private static final Map<String, Object> AMR_MFA = Map.of("amr", List.of("pwd", "mfa"));

    private final SysUserMapper mapper = mock(SysUserMapper.class);
    private final MockEnvironment environment = new MockEnvironment();
    private final OidcSecurityProperties oidc = oidcProperties();

    @Test
    void IdPがMFAを保証したOIDCの有効な管理者は可でlocalのMFAの印は要らない() {
        environment.setActiveProfiles("prod");
        SysUser admin = user(1L, "管理者");
        when(mapper.selectByIdAndTenant(1L, TENANT)).thenReturn(admin);

        // amr が許可値に一致する login（session に MFA の印は無い）
        Authentication byAmr = oidcAuthentication(admin, AMR_MFA);
        assertThat(((OidcLoginUser) byAmr.getPrincipal()).isMfaAssured()).isTrue();
        MockHttpSession session = new MockHttpSession();
        assertThat(policy().resolve(byAmr, session).userId()).isEqualTo(1L);
        assertThat(session.getAttribute(com.ses.service.security.MfaSessionEvidence.SESSION_ATTRIBUTE)).isNull();

        // acr が許可値に一致する login
        oidc.setAcceptedMfaAcr(new java.util.LinkedHashSet<>(List.of("urn:example:acr:mfa")));
        Authentication byAcr = oidcAuthentication(admin, Map.of("acr", "urn:example:acr:mfa"));
        assertThat(policy().resolve(byAcr, new MockHttpSession()).userId()).isEqualTo(1L);

        // session が無ければ不可
        assertDenied(() -> policy().resolve(byAmr, null));
    }

    @Test
    void IdPのMFAの保証が無いOIDCの主体はlocalのMFAの印を立てても不可() {
        environment.setActiveProfiles("prod");
        SysUser admin = user(1L, "管理者");
        when(mapper.selectByIdAndTenant(1L, TENANT)).thenReturn(admin);

        // prod の設定（保証を要求する）では、保証の無い login 自体が成立しない
        OAuth2AuthenticationException refused = catchThrowableOfType(
                () -> oidcAuthentication(admin, Map.of("amr", List.of("pwd"))), OAuth2AuthenticationException.class);
        assertThat(refused).isNotNull();
        assertThat(refused.getError().getErrorCode()).isEqualTo("oidc_mfa_assurance_missing");

        // 保証を要求しない設定で成立した login は「保証なし」の主体になり、行為者になれない
        oidc.setRequireMfaAssurance(false);
        Authentication unassured = oidcAuthentication(admin, Map.of("amr", List.of("pwd")));
        assertThat(((OidcLoginUser) unassured.getPrincipal()).isMfaAssured()).isFalse();
        assertDenied(() -> policy().resolve(unassured, new MockHttpSession()));
        // local の TOTP の印は IdP の保証の代わりにならない
        assertDenied(() -> policy().resolve(unassured, localTotpVerified(1L)));

        // prod 以外でも OIDC の主体は IdP の保証が要る
        environment.setActiveProfiles("dev");
        assertDenied(() -> policy().resolve(unassured, new MockHttpSession()));
        assertDenied(() -> policy().resolve(unassured, localTotpVerified(1L)));
        // 保証を要求しない設定でも、amr が許可値に一致した login は保証ありになる
        assertThat(policy().resolve(oidcAuthentication(admin, AMR_MFA), new MockHttpSession()).userId()).isEqualTo(1L);
    }

    @Test
    void break_glassの属性とbootstrapのsessionとbreak_glassのusernameはIdPの保証があっても不可() {
        environment.setActiveProfiles("prod");
        SysUser admin = user(1L, "管理者");
        when(mapper.selectByIdAndTenant(1L, TENANT)).thenReturn(admin);
        Authentication assured = oidcAuthentication(admin, AMR_MFA);
        assertThat(policy().resolve(assured, new MockHttpSession()).userId()).isEqualTo(1L);

        MockHttpSession breakGlass = new MockHttpSession();
        breakGlass.setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 99L);
        assertDenied(() -> policy().resolve(assured, breakGlass));

        MockHttpSession bootstrap = new MockHttpSession();
        bootstrap.setAttribute(ProductionBootstrapMode.SESSION_ATTRIBUTE, Boolean.TRUE);
        assertDenied(() -> policy().resolve(assured, bootstrap));

        // break-glass の username は、OIDC で IdP の保証を得ても、local で TOTP を検証しても不可
        oidc.setBreakGlassUsernames(new java.util.LinkedHashSet<>(List.of("bg-admin")));
        SysUser breakGlassUser = user(1L, "管理者");
        breakGlassUser.setUsername("bg-admin");
        assertDenied(() -> policy().resolve(oidcAuthentication(breakGlassUser, AMR_MFA), new MockHttpSession()));
        assertDenied(() -> policy().resolve(localAuthentication(breakGlassUser), localTotpVerified(1L)));
        environment.setActiveProfiles("dev");
        assertDenied(() -> policy().resolve(localAuthentication(breakGlassUser), localTotpVerified(1L)));
    }

    @Test
    void 無効と削除済みと管理者以外と別tenantは不可でログインの失敗による停止は見ない() {
        SysUser disabled = user(2L, "管理者");
        disabled.setStatus(0);
        SysUser deleted = user(3L, "管理者");
        deleted.setDeletedFlag(1);
        SysUser sales = user(4L, "営業");
        SysUser otherTenant = user(5L, "管理者");
        otherTenant.setTenantId("tenant-x");
        for (SysUser user : List.of(disabled, deleted, sales, otherTenant)) {
            when(mapper.selectByIdAndTenant(user.getId(), TENANT)).thenReturn(user);
            assertDenied(() -> policy().requireActiveAdministrator(user.getId()));
        }
        assertDenied(() -> policy().requireActiveAdministrator(9L));
        assertDenied(() -> policy().requireActiveAdministrator(null));

        // 他人がパスワードを誤り続けて起こせる停止は、ログイン済みの本人の授権を止めない（ENT-AUTH-E B1）
        SysUser locked = user(6L, "管理者");
        locked.setLockedUntil(LocalDateTime.ofInstant(NOW, ZoneId.systemDefault()).plusMinutes(5));
        when(mapper.selectByIdAndTenant(6L, TENANT)).thenReturn(locked);
        assertThat(policy().requireActiveAdministrator(6L).userId()).isEqualTo(6L);
    }

    @Test
    void prod以外はlocalのform_loginも可でprodではlocalのMFAの印があっても不可() {
        SysUser admin = user(1L, "管理者");
        when(mapper.selectByIdAndTenant(1L, TENANT)).thenReturn(admin);
        Authentication local = localAuthentication(admin);

        assertThat(policy().resolve(local, new MockHttpSession()).userId()).isEqualTo(1L);

        environment.setActiveProfiles("prod");
        assertDenied(() -> policy().resolve(local, new MockHttpSession()));
        // local の TOTP を検証した session（bootstrap の admin・break-glass だけが作れる）でも prod の行為者にはなれない
        assertDenied(() -> policy().resolve(local, localTotpVerified(1L)));
        // 未認証・principal の無い認証も不可
        assertDenied(() -> policy().resolve(null, new MockHttpSession()));
    }

    /**
     * ENT-AUTH-F1 裁定7: prod の LOCAL の方式では、認証アプリ（TOTP）で確かめた local の session の管理者が行為者になれる（IdP 無しで機能を
     * 開ける）。回復コードの session・第二要素の証拠の無い session・緊急の口座の session はなれない。方式を読めない生成は今までどおり不可。
     */
    @Test
    void prodのLOCALの方式は認証アプリで確かめたlocalのsessionの管理者だけが行為者になれる() {
        environment.setActiveProfiles("prod");
        environment.setProperty(com.ses.config.LoginMode.PROPERTY, "LOCAL");
        SysUser admin = user(1L, "管理者");
        when(mapper.selectByIdAndTenant(1L, TENANT)).thenReturn(admin);
        FeatureEnablementActorPolicy policy = policy();
        policy.setPrivilegedSessionPolicy(new com.ses.service.security.PrivilegedSessionPolicy(
                new com.ses.service.security.impl.SessionAuthenticationAssuranceResolver(), environment,
                provider(new com.ses.config.LoginModePolicy(environment, Map::of, java.util.Properties::new)), provider(oidc),
                provider(null), java.time.Clock.systemUTC()));
        Authentication local = localAuthentication(admin);

        assertThat(policy.resolve(local, localTotpVerified(1L)).userId()).isEqualTo(1L);
        MockHttpSession recovery = new MockHttpSession();
        recovery.setAttribute(com.ses.service.security.MfaSessionEvidence.SESSION_ATTRIBUTE,
                new com.ses.service.security.MfaSessionEvidence(1L, TENANT,
                        com.ses.service.security.MfaEvidenceMethod.RECOVERY_CODE, java.time.Instant.now()));
        assertDenied(() -> policy.resolve(local, recovery));
        assertDenied(() -> policy.resolve(local, new MockHttpSession()));
        MockHttpSession incident = localTotpVerified(1L);
        incident.setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
        assertDenied(() -> policy.resolve(local, incident));
        // 方式の判定を配線しない生成（単体の試験・slice）は、今までどおり prod の local の session を通さない
        assertDenied(() -> policy().resolve(local, localTotpVerified(1L)));
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    /** FE-C05（J-05・design §11.3）: NF07 の行為者は有効な privacy-admin の所属者だけ。NF07 以外は所属を問わない。 */
    @Test
    void NF07ではprivacy_admin以外は403で所属を読めなければ403() {
        assertThat(FeatureEnablementActorPolicy.PRIVACY_ADMIN_RULE_ENABLED).isTrue();
        com.ses.mapper.UserPermissionGroupMapper members = mock(com.ses.mapper.UserPermissionGroupMapper.class);
        when(members.selectActiveUserIdsByGroupKey(TENANT, FeatureEnablementActorPolicy.PRIVACY_ADMIN_GROUP_KEY))
                .thenReturn(List.of(1L));
        FeatureEnablementActor privacyAdmin = new FeatureEnablementActor(1L, "admin");
        FeatureEnablementActor otherAdmin = new FeatureEnablementActor(2L, "admin2");

        policy(members).requirePrivacyAdminIfRequired(true, privacyAdmin);
        assertDenied(() -> policy(members).requirePrivacyAdminIfRequired(true, otherAdmin));
        policy(members).requirePrivacyAdminIfRequired(false, otherAdmin);
        assertDenied(() -> policy(members).requirePrivacyAdminIfRequired(true, null));
        // 所属を読む部品が無い・照会の失敗は拒否（fail-closed）
        assertDenied(() -> policy().requirePrivacyAdminIfRequired(true, privacyAdmin));
        com.ses.mapper.UserPermissionGroupMapper broken = mock(com.ses.mapper.UserPermissionGroupMapper.class);
        when(broken.selectActiveUserIdsByGroupKey(TENANT, FeatureEnablementActorPolicy.PRIVACY_ADMIN_GROUP_KEY))
                .thenThrow(new IllegalStateException("io"));
        assertDenied(() -> policy(broken).requirePrivacyAdminIfRequired(true, privacyAdmin));
    }

    /**
     * review rb-fe-c P3-3: privacy-admin の所属者でも、{@code '*'}・{@code privacy.} の拒否行を持つ有効な group にも所属する者は NF07 の
     * 行為者にしない（開放の条件の privacy-admin の数え方と揃える）。
     */
    @Test
    void NF07ではprivacyの拒否groupにも所属するprivacy_adminは403() {
        com.ses.mapper.UserPermissionGroupMapper members = mock(com.ses.mapper.UserPermissionGroupMapper.class);
        when(members.selectActiveUserIdsByGroupKey(TENANT, FeatureEnablementActorPolicy.PRIVACY_ADMIN_GROUP_KEY))
                .thenReturn(List.of(1L, 3L));
        when(members.countPrivacyDenyMemberships(TENANT, 3L)).thenReturn(1);
        when(members.countPrivacyDenyMemberships(TENANT, 1L)).thenReturn(0);

        policy(members).requirePrivacyAdminIfRequired(true, new FeatureEnablementActor(1L, "admin"));
        assertDenied(() -> policy(members).requirePrivacyAdminIfRequired(true, new FeatureEnablementActor(3L, "admin3")));
        policy(members).requirePrivacyAdminIfRequired(false, new FeatureEnablementActor(3L, "admin3"));
    }

    @Test
    void 通知の宛先は有効な管理者だけ() {
        SysUser active = user(1L, "管理者");
        SysUser locked = user(2L, "管理者");
        locked.setLockedUntil(LocalDateTime.ofInstant(NOW, ZoneId.systemDefault()).plusHours(1));
        when(mapper.selectActiveByRoleAndTenant("管理者", TENANT)).thenReturn(List.of(active, locked));
        SysUser disabled = user(3L, "管理者");
        disabled.setStatus(0);
        when(mapper.selectActiveByRoleAndTenant("管理者", TENANT)).thenReturn(List.of(active, locked, disabled));
        assertThat(policy().activeAdministratorIds()).as("ログインの失敗による停止の間も届く").containsExactly(1L, 2L);
    }

    // ---------------------------------------------------------------- helper

    @SuppressWarnings("unchecked")
    private FeatureEnablementActorPolicy policy() {
        ObjectProvider<OidcSecurityProperties> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(oidc);
        return new FeatureEnablementActorPolicy(mapper, environment, provider, FeatureEnablementTenant.fixed(TENANT));
    }

    @SuppressWarnings("unchecked")
    private FeatureEnablementActorPolicy policy(com.ses.mapper.UserPermissionGroupMapper members) {
        ObjectProvider<OidcSecurityProperties> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(oidc);
        ObjectProvider<com.ses.mapper.UserPermissionGroupMapper> membersProvider = mock(ObjectProvider.class);
        when(membersProvider.getIfAvailable()).thenReturn(members);
        return new FeatureEnablementActorPolicy(mapper, environment, provider, FeatureEnablementTenant.fixed(TENANT),
                membersProvider);
    }

    private static SysUser user(Long id, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername("user" + id);
        user.setRole(role);
        user.setStatus(1);
        user.setDeletedFlag(0);
        user.setTenantId(TENANT);
        return user;
    }

    /** local の TOTP を検証した session（{@code SecondFactorLoginService} が置く証拠と同じ）。 */
    private static MockHttpSession localTotpVerified(Long userId) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(com.ses.service.security.MfaSessionEvidence.SESSION_ATTRIBUTE,
                new com.ses.service.security.MfaSessionEvidence(userId, TENANT,
                        com.ses.service.security.MfaEvidenceMethod.TOTP, java.time.Instant.now()));
        return session;
    }

    /** 実際の {@code OidcLoginUserService} の経路で login した OIDC の認証（拒否されれば {@code OAuth2AuthenticationException}）。 */
    private Authentication oidcAuthentication(SysUser user, Map<String, Object> idTokenClaims) {
        return OidcLoginTestSupport.authentication(OidcLoginTestSupport.login(user, oidc, idTokenClaims));
    }

    private static Authentication localAuthentication(SysUser user) {
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole()));
        return new UsernamePasswordAuthenticationToken(new LoginUser(user, authorities), null, authorities);
    }

    private static OidcSecurityProperties oidcProperties() {
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setEnabled(true);
        properties.setTenantId(TENANT);
        return properties;
    }

    private static void assertDenied(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        BusinessException denied = catchThrowableOfType(call, BusinessException.class);
        assertThat(denied).isNotNull();
        assertThat(denied.getCode()).isEqualTo(403);
        assertThat(denied.getMessageKey()).isEqualTo(FeatureEnablementActorPolicy.ACTOR_NOT_ALLOWED);
    }
}
