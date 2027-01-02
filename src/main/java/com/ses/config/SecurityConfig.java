package com.ses.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.www.BasicAuthenticationEntryPoint;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.util.StringUtils;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;

/**
 * Spring Security 設定クラス
 * 認証・認可、ログイン、ログアウト、CSRF設定を管理する
 */
@Configuration
@EnableWebSecurity
@org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    /** Prometheus scrape endpoint。HTTP Basicを受け付ける唯一の内部経路。 */
    static final String METRICS_ENDPOINT = "/actuator/prometheus";

    /** Prometheus Basic challengeのrealm名（業務chain・metrics chainで共通）。 */
    private static final String METRICS_REALM = "SES Metrics";

    /**
     * 明示の request matcher の作り方。Spring Security 6.5 で AntPathRequestMatcher は削除予定の非推奨になったため、
     * context path を除いた path を PathPattern で照らす（大小文字を区別し、末尾の「/」の有無を同一視しない点は従来と同じ）。
     */
    private static final PathPatternRequestMatcher.Builder PATHS = PathPatternRequestMatcher.withDefaults();

    @Value("${app.security.require-https:false}")
    private boolean requireHttps;

    private final MenuPermissionFilter menuPermissionFilter;
    private final ApiAuditFilter apiAuditFilter;
    private final LoginSuccessHandler loginSuccessHandler;
    private final LoginFailureHandler loginFailureHandler;
    private final OidcSecurityProperties oidcSecurityProperties;
    private final OidcLoginUserService oidcLoginUserService;
    private final OidcAuthenticationFailureHandler oidcAuthenticationFailureHandler;
    private final ObjectProvider<ClientRegistrationRepository> clientRegistrationRepositoryProvider;
    private final MfaEnforcementFilter mfaEnforcementFilter;
    private final PasswordChangeEnforcementFilter passwordChangeEnforcementFilter;
    private final BootstrapSessionFilter bootstrapSessionFilter;
    private final PersistentSessionFilter persistentSessionFilter;
    private final LoginThrottleFilter loginThrottleFilter;
    private final InternalTenantContextFilter internalTenantContextFilter;
    private final com.ses.service.AuditLogService auditLogService;
    private final com.ses.service.security.PersistentSessionService persistentSessionService;
    private final ObjectProvider<org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient<
            org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest>>
            oidcTokenResponseClientProvider;
    private final MetricsScraperProperties metricsScraperProperties;
    private final PasswordEncoder passwordEncoder;
    /** backup の書込み静止の gate と metric（RB-QUIESCE U-8）。無い context（slice の試験等）では従来どおり直ちに書く。 */
    private final ObjectProvider<com.ses.backup.quiesce.BackupWriteGate> backupWriteGateProvider;
    private final ObjectProvider<com.ses.backup.quiesce.BackupQuiesceMetrics> backupQuiesceMetricsProvider;
    private final ObjectProvider<com.ses.config.gl.GeneralLedgerProperties> generalLedgerPropertiesProvider;

    /**
     * MenuPermissionFilterのServletコンテナへの自動登録を無効化する
     * （Spring Securityフィルタチェーン内で明示的に addFilterAfter するため、二重登録を防ぐ）
     */
    @Bean
    public FilterRegistrationBean<MenuPermissionFilter> disableAutoRegistration(MenuPermissionFilter filter) {
        FilterRegistrationBean<MenuPermissionFilter> registrationBean = new FilterRegistrationBean<>(filter);
        registrationBean.setEnabled(false);
        return registrationBean;
    }

    /**
     * ApiAuditFilterのServletコンテナへの自動登録を無効化する
     * （Spring Securityフィルタチェーン内で明示的に addFilterAfter するため、二重登録を防ぐ）
     */
    @Bean
    public FilterRegistrationBean<ApiAuditFilter> disableAuditAutoRegistration(ApiAuditFilter filter) {
        FilterRegistrationBean<ApiAuditFilter> registrationBean = new FilterRegistrationBean<>(filter);
        registrationBean.setEnabled(false);
        return registrationBean;
    }

    /**
     * MfaEnforcementFilterのServletコンテナへの自動登録を無効化する
     * （Spring Securityフィルタチェーン内で addFilterAfter するため、二重登録を防ぐ）
     */
    @Bean
    public FilterRegistrationBean<MfaEnforcementFilter> disableMfaAutoRegistration(MfaEnforcementFilter filter) {
        FilterRegistrationBean<MfaEnforcementFilter> registrationBean = new FilterRegistrationBean<>(filter);
        registrationBean.setEnabled(false);
        return registrationBean;
    }

    /**
     * PasswordChangeEnforcementFilterのServletコンテナへの自動登録を無効化する
     * （Spring Securityフィルタチェーン内で MfaEnforcementFilter の後に addFilterAfter するため、二重登録を防ぐ）
     */
    @Bean
    public FilterRegistrationBean<PasswordChangeEnforcementFilter> disablePasswordChangeAutoRegistration(
            PasswordChangeEnforcementFilter filter) {
        FilterRegistrationBean<PasswordChangeEnforcementFilter> registrationBean = new FilterRegistrationBean<>(filter);
        registrationBean.setEnabled(false);
        return registrationBean;
    }

    /**
     * BootstrapSessionFilterのServletコンテナへの自動登録を無効化する
     * （Spring Securityフィルタチェーン内で PasswordChangeEnforcementFilter の後に addFilterAfter するため、二重登録を防ぐ）
     */
    @Bean
    public FilterRegistrationBean<BootstrapSessionFilter> disableBootstrapSessionAutoRegistration(
            BootstrapSessionFilter filter) {
        FilterRegistrationBean<BootstrapSessionFilter> registrationBean = new FilterRegistrationBean<>(filter);
        registrationBean.setEnabled(false);
        return registrationBean;
    }

    /**
     * PersistentSessionFilterのServletコンテナへの自動登録を無効化する
     * （Spring Securityフィルタチェーン内で addFilterAfter するため、二重登録を防ぐ）
     */
    @Bean
    public FilterRegistrationBean<PersistentSessionFilter> disableSessionAutoRegistration(
            PersistentSessionFilter filter) {
        FilterRegistrationBean<PersistentSessionFilter> registrationBean = new FilterRegistrationBean<>(filter);
        registrationBean.setEnabled(false);
        return registrationBean;
    }

    /** 節流 filter のServletコンテナへの自動登録を無効化する（chain の中だけで動かす）。 */
    @Bean
    public FilterRegistrationBean<LoginThrottleFilter> disableLoginThrottleAutoRegistration(LoginThrottleFilter filter) {
        FilterRegistrationBean<LoginThrottleFilter> registrationBean = new FilterRegistrationBean<>(filter);
        registrationBean.setEnabled(false);
        return registrationBean;
    }

    /** 内部tenant context filterのServletコンテナへの自動登録を無効化する。 */
    @Bean
    public FilterRegistrationBean<InternalTenantContextFilter> disableInternalTenantAutoRegistration(
            InternalTenantContextFilter filter) {
        FilterRegistrationBean<InternalTenantContextFilter> registrationBean = new FilterRegistrationBean<>(filter);
        registrationBean.setEnabled(false);
        return registrationBean;
    }

    /**
     * セキュリティフィルタチェーンの設定
     * アクセス制御、フォームログイン、ログアウト、CSRF設定を定義する
     *
     * @param http HttpSecurityオブジェクト
     * @return SecurityFilterChain フィルタチェーン
     * @throws Exception セキュリティ設定エラー
     */
    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        // 不変条件: 以下の自前filter（PersistentSession / InternalTenantContext / MenuPermission /
        // ApiAudit / MfaEnforcement）は「認証済み主体がSecurityContextに居る」ことを前提に検証し、
        // 認証nullなら未認証として素通りさせる。そのため本chainでは、これらより後ろで認証を確定させて
        // chainを継続するfilter（BasicAuthenticationFilter / RememberMe / Bearer等）を有効にしてはならない。
        // Spring Securityの既定順ではBasicAuthenticationFilterがUsernamePasswordAuthenticationFilterより後ろに
        // 置かれるため、ここで httpBasic を有効にすると上記の検証をすべて迂回した主体が静的role規則だけで
        // 業務APIへ到達する。Basicは metricsSecurityFilterChain（Prometheus scrape専用）だけで受け付ける。
        // HttpBasicChainBoundaryTest がこの不変条件を固定する。
        http
            // パスワードの照合の前の節流（POST /login だけ。CSRF の検査の後）
            .addFilterBefore(loginThrottleFilter, UsernamePasswordAuthenticationFilter.class)
            // 認証済みLoginUserのtenantを以降の内部Security/業務チェーン全体へ固定する
            .addFilterAfter(internalTenantContextFilter, UsernamePasswordAuthenticationFilter.class)
            // break-glassを認証主体・incident tenantで再検証してから、業務tenantを固定する。
            // persistent session filterはThreadLocalに依存しないため、InternalTenantContextFilterより前に置く。
            .addFilterBefore(persistentSessionFilter, InternalTenantContextFilter.class)
            // 自社向け会計帳簿スイッチ（OFF時は404遮断）
            .addFilterBefore(new com.ses.config.gl.GeneralLedgerSwitchFilter(
                    generalLedgerPropertiesProvider.getIfAvailable(com.ses.config.gl.GeneralLedgerProperties::new)),
                    UsernamePasswordAuthenticationFilter.class)
            // ロール別メニューアクセス制御フィルター（認証フィルターの後、認可判定の前に実行）
            .addFilterAfter(menuPermissionFilter, InternalTenantContextFilter.class)
            // API操作ログフィルター（メニュー権限フィルターの後に実行）
            .addFilterAfter(apiAuditFilter, MenuPermissionFilter.class)
            // break-glassのMFA未完了中はMFA endpoint以外を遮断
            .addFilterAfter(mfaEnforcementFilter, ApiAuditFilter.class)
            // 初回ログイン時のパスワード変更が済むまで、変更画面・変更API以外を遮断（MFAの後に判定する）
            .addFilterAfter(passwordChangeEnforcementFilter, MfaEnforcementFilter.class)
            // 本番初回bootstrap sessionだけを、パスワード変更 → MFA登録の順とbootstrap用の入口へ限定する（他のsessionは素通り）
            .addFilterAfter(bootstrapSessionFilter, PasswordChangeEnforcementFilter.class)
            // アクセス制御の設定
                .authorizeHttpRequests(auth -> auth
                // 認証不要のパス（ログインページ、静的リソース、認証API）
                .requestMatchers(
                    "/login",
                    "/activate",
                    "/error",
                    "/css/**",
                    "/js/**",
                    "/lib/**",
                    "/img/**",
                    "/favicon.svg",
                    "/favicon.ico",
                    "/manifest.webmanifest",
                    "/service-worker.js",
                    "/offline.html",
                    "/api/auth/**",
                    "/oauth2/**",
                    "/login/oauth2/**",
                    "/api/webhooks/**",
                    // 購読用カレンダー（#1256）: 認証なしはこのpath1本だけ。token不一致/停止は同じ404。
                    "/calendar/feed/*.ics",
                    // ===== Actuator: 監視/K8sプローブの3パスのみ匿名許可（ACC-OPS-P0-001） =====
                    // health と liveness/readiness プローブに限定する。/actuator/env 等は
                    // exposure で未公開かつここでも許可しないため、匿名では到達できない。
                    // /actuator/prometheus はここに含めない（ACC-OPS-P1-002: 認証必須）。
                    "/actuator/health",
                    "/actuator/health/liveness",
                    "/actuator/health/readiness"
                ).permitAll()
                // Prometheus: sessionの管理者/マネージャーだけ。匿名・営業・HR・要員は拒否。
                // env/beans は exposure 未登録のまま公開しない。
                // Basic資格情報つきの要求は metricsSecurityFilterChain が先に処理する（scraper口座だけ）。本chainへ来るのは
                // session主体（自前filterの検証を通過済み）または未認証の要求だけで、scraperは本chainでは認証できない。
                .requestMatchers(METRICS_ENDPOINT).hasAnyRole("管理者", "マネージャー")
                // ===== NF07 privacy（W-5 §6.1・§6.8）: 管理者だけの静的境界（/user/** と同じ二重化）。 =====
                // action層は privacy-admin・role-admin（#1017）の管理者だけを許可する（緊急の口座・group の無い管理者は MenuPermissionFilter で403）。
                // 画面は ActionPermissionResolver が action key を返す6 methodだけ許し、それ以外（OPTIONS等）は拒否する
                // （画面の null action は MenuPermissionFilter で素通しになるため）。APIの他methodは null action で filter が拒否する。
                .requestMatchers(HttpMethod.GET, "/privacy", "/privacy/**").hasRole("管理者")
                .requestMatchers(HttpMethod.HEAD, "/privacy", "/privacy/**").hasRole("管理者")
                .requestMatchers(HttpMethod.POST, "/privacy", "/privacy/**").hasRole("管理者")
                .requestMatchers(HttpMethod.PUT, "/privacy", "/privacy/**").hasRole("管理者")
                .requestMatchers(HttpMethod.PATCH, "/privacy", "/privacy/**").hasRole("管理者")
                .requestMatchers(HttpMethod.DELETE, "/privacy", "/privacy/**").hasRole("管理者")
                .requestMatchers("/privacy", "/privacy/**").denyAll()
                .requestMatchers("/api/privacy", "/api/privacy/**").hasRole("管理者")
                // ユーザー管理・identity-provider・権限設定・監査・システム設定は管理者のみアクセス可能
                .requestMatchers(
                    "/user/**",
                    "/api/users/**",
                    "/api/identity-providers/**",
                    "/api/permission-groups/**",
                    "/api/files/*/rescan",
                    "/api/role-menus/**",
                    "/api/notifications/generate",
                    "/system-config/**",
                    "/api/system-configs/**",
                    "/audit-log/**",
                    "/api/audit-logs/**",
                    "/api/autocomplete/users",
                    // ポータルユーザーと要員の紐付け（NF01 退社自動処理の対象特定、決定 Q-10）。
                    // portal-admin menuは営業にも付与されるため、紐付けの参照・登録・解除だけを管理者へ静的に限定する。
                    "/api/portal-admin/users/*/engineer-links",
                    "/api/portal-admin/engineer-links/**",
                    // 隔離中のファイルの一覧と再検査は管理者だけ（共通の /api/files とは root を分ける）。
                    "/file-quarantine",
                    "/file-quarantine/**",
                    "/api/file-quarantine",
                    "/api/file-quarantine/**",
                    // 全ての組織へ同じ法人を割り当てる操作は管理者だけ（組織の menu は営業・HR・マネージャーにも付与できる）。
                    "/api/organizations/legal-entity",
                    "/api/organizations/legal-entity/**"
                ).hasRole("管理者")
                .requestMatchers("/api/management-reports/schedules/*/enable",
                        "/api/management-reports/schedules/*/disable")
                .hasRole("管理者")
                // 定期管理レポートは管理者・マネージャーのみ。section/scopeの再検証はserviceで行う。
                .requestMatchers("/management-reports/**", "/api/management-reports/**")
                .hasAnyRole("管理者", "マネージャー")
                // 会計連携・労働契約の期限の画面。controllerの@PreAuthorizeと同じ規則をここにも置き、
                // 左ナビ・リンクの判定（MenuAccessService）がロールの制限を知れるようにする（#1509）。
                .requestMatchers("/accounting/integration", "/accounting/integration/**")
                .hasAnyRole("管理者", "マネージャー")
                .requestMatchers("/labor-contract-deadlines", "/labor-contract-deadlines/**")
                .hasAnyRole("管理者", "HR", "マネージャー")
                // 資格・学習・skill gapの管理導線。本人申請はA2の /api/my/** へ分離する。
                .requestMatchers("/certification-learning-skill-gap/**", "/api/certification-learning-gap/**")
                .hasAnyRole("管理者", "HR", "マネージャー")
                // HR/マネージャーに開放済みの運用導線。管理者境界とは分離して定義する。
                .requestMatchers(
                    "/api/work-records/confirm",
                    "/api/work-records/reopen",
                    "/api/contracts/generate-renewals",
                    // G2 gate approval（R23-P1-01 §5・P0-2）: 管理者・HR・マネージャーはapproval画面へ入れる。
                    // ただしserviceでcurrent assignment.user_id == currentUserIdを必須にする（§5）。
                    // 具体的パターンを先にマッチさせる（/** 管理者限定より前に置かないと到達不能）。
                    // page/APIのapproval・read系を管理者・HR・マネージャーへ開放。
                    "/api/compliance-gate/approvals",
                    "/api/compliance-gate/capabilities",
                    "/api/compliance-gate/mappings/*/external-reviews",
                    "/api/compliance-gate/mappings/*/verifications",
                    "/api/compliance-gate/submitted-reviews/*/verifications",
                    "/api/compliance-gate/submitted-reviews/*/adoptions"
                ).hasAnyRole("管理者", "HR", "マネージャー")
                // subjectsのGET（閲覧）はHR/マネージャー可・POST（作成・P0-4）は管理者のみ
                .requestMatchers(HttpMethod.GET, "/api/compliance-gate/subjects")
                .hasAnyRole("管理者", "HR", "マネージャー")
                // G2 gate（Phase A step 3・R23-P1-01）: type/policy/assignment/external review/verification/adoption管理は管理者のみ
                .requestMatchers(
                    "/compliance-gate/**",
                    "/api/compliance-gate/**"
                ).hasRole("管理者")
                // 新雇用勤怠の管理画面/API。営業には客先工数のwork-record権限があっても見せない。
                .requestMatchers("/work-record/attendance/**", "/api/work-records/attendance/**")
                .hasAnyRole("管理者", "HR", "マネージャー")
                // 36協定の登録画面/API（#1131）。上限の登録は管理者とHRだけ。
                .requestMatchers("/work-record/overtime-agreements/**", "/api/work-records/overtime-agreements/**")
                .hasAnyRole("管理者", "HR")
                // 休暇管理（T071/A2）。営業は休暇scopeを持たず、客先報告が必要な休暇の通知だけを受ける（design §5.3）。
                // 本人申請 /my/leave は要員ロールの /my/** 規則が先に適用される。
                .requestMatchers("/leave/**", "/api/leave/**")
                .hasAnyRole("管理者", "HR", "マネージャー")
                // 休日の設定（勤務の暦）。勤怠を締める HR には参照だけを開き、登録・変更は管理者だけにする
                // （お問い合わせの期限・機能の開放の条件・全員の勤怠の計算に効くため）。
                .requestMatchers(HttpMethod.GET, "/work-calendar", "/work-calendar/**",
                        "/api/work-calendars", "/api/work-calendars/**")
                .hasAnyRole("管理者", "HR")
                .requestMatchers(HttpMethod.HEAD, "/work-calendar", "/work-calendar/**",
                        "/api/work-calendars", "/api/work-calendars/**")
                .hasAnyRole("管理者", "HR")
                .requestMatchers("/work-calendar", "/work-calendar/**",
                        "/api/work-calendars", "/api/work-calendars/**")
                .hasRole("管理者")
                // 要員本人のマイ勤怠は要員ロールのみ（本人の画面。管理側は勤怠グリッドで到達する）
                // 休暇・経費だけは営業・HR・マネージャー本人の申請にも開く（#1757）。どのAPIも紐付いた本人の分に限る
                .requestMatchers("/my/leave", "/my/expenses", "/api/my/leave", "/api/my/leave/**",
                        "/api/my/expenses", "/api/my/expenses/**")
                .hasAnyRole("要員", "営業", "HR", "マネージャー")
                .requestMatchers("/my/**", "/api/my/**").hasRole("要員")
                // ===== HFP-01: freee給与連携の静的境界（menu権限は第三層。UI非表示だけを境界にしない） =====
                // OAuth認可・callback・解除は管理者のみ（callbackも有効な管理者sessionを要求）
                .requestMatchers("/integrations/freee/**").hasRole("管理者")
                // 給与page/APIは管理者・HRのみ
                .requestMatchers("/payroll/**", "/api/payroll/**").hasAnyRole("管理者", "HR")
                // ===== 要員を含む全認証ユーザーが利用できる共通経路 =====
                // 新たに認証ユーザー全体向け機能を追加する場合は必ずここへ追記すること。
                //   /                    ← ロール別振り分けルーター（LoginSuccessHandler が全ロールを / へ送る）
                //   /api/profile/**      ← パスワード変更（ヘッダーに表示・要員も利用）
                //   /password/change     ← 初回ログイン時のパスワード変更画面（PasswordChangeEnforcementFilter）
                //   /api/notifications   ← 通知ベル
                .requestMatchers("/", "/password/change", "/api/profile/**",
                        "/profile/calendar", "/integrations/calendar/**").authenticated()
                // 本人の健康（#1260）。要員を含む認証済み全員にこの1本だけ開ける。他の /profile/** は開けない。
                .requestMatchers(HttpMethod.GET, "/profile/health").authenticated()
                .requestMatchers("/api/notifications", "/api/notifications/**").authenticated()
                // #1173: タスクの担当者に要員を選べるのに、要員は /todo・/api/tasks が403で
                // 頼まれた仕事を見られなかった。要員には自分の分（service側で担当/依頼者=本人に限定）の
                // 閲覧とステータス更新だけを開く。作成・詳細変更（担当変更含む）は従来どおり管理側のみ。
                .requestMatchers(HttpMethod.GET, "/todo", "/todo/**", "/tasks", "/tasks/**",
                        "/api/tasks", "/api/tasks/**")
                .hasAnyRole("管理者", "営業", "HR", "マネージャー", "要員")
                .requestMatchers(HttpMethod.PUT, "/api/tasks/*/status")
                .hasAnyRole("管理者", "営業", "HR", "マネージャー", "要員")
                // 資産貸与証跡のdetail/downloadはDocumentServiceのDocumentLink認可を通す。
                // 一覧/exportは要員へ開放せず、本人証跡の対象IDだけをserviceで再検証する。
                // CERTIFICATION_EVIDENCE は本経路では認可しない（FileScopeが403）。
                // 資格証憑は /api/certification-learning-gap/** または /api/my/** の専用境界のみ。
                .requestMatchers(HttpMethod.GET, "/api/documents/*",
                        "/api/documents/*/versions/*/download")
                .hasAnyRole("管理者", "営業", "HR", "マネージャー", "要員")
                // MFA/session管理は認証後の共通セキュリティ経路（管理者resetはmethod securityで制限）
                // /security/settings（自分の安全の設定）は、認証アプリを使える主体だけに開く（SecuritySettingsPageController が判定する）
                .requestMatchers("/mfa/**", "/security/settings", "/api/security/**").authenticated()
                // それ以外のリクエストは要員以外のロール（管理者、営業、HR、マネージャー）のみ許可する
                .anyRequest().hasAnyRole("管理者", "営業", "HR", "マネージャー")
            )
            // 例外処理:
            //   - API(/api/**)への未認証アクセスは302ではなく401 JSON
            //   - Prometheus は Basic 向けに 401 + WWW-Authenticate（フォームリダイレクトにしない）。
            //     challengeを受けたclientが資格情報を付けて再送すると metricsSecurityFilterChain が処理する。
            .exceptionHandling(ex -> {
                ex.defaultAuthenticationEntryPointFor(
                    new org.springframework.security.web.authentication.HttpStatusEntryPoint(org.springframework.http.HttpStatus.UNAUTHORIZED),
                    PATHS.matcher("/api/**")
                );
                ex.defaultAuthenticationEntryPointFor(
                    metricsEntryPoint(),
                    PATHS.matcher(METRICS_ENDPOINT)
                );
            })
            // HTTP Basicは本chainでは有効にしない（冒頭の不変条件を参照）。
            // フォームログインの設定（local-login-enabled=false時はUserDetailsService側でbreak-glass以外を拒否）
            .formLogin(form -> form
                .loginPage("/login")
                .loginProcessingUrl("/login")
                .successHandler(loginSuccessHandler)
                .failureHandler(loginFailureHandler)
                .permitAll()
            );

        // scraperのproviderは本chainへ登録しない（ENT-AUTH-A）。登録するとscraperの名前で /login のパスワードを試せ、
        // scraperはDBの利用者でないため失敗回数もlockも無い推測の口になる。scraperは metricsSecurityFilterChain だけで認証する。

        if (oidcSecurityProperties.isEnabled()) {
            http.oauth2Login(oauth2 -> oauth2
                .loginPage("/login")
                .successHandler(loginSuccessHandler)
                .failureHandler(oidcAuthenticationFailureHandler)
                .tokenEndpoint(token -> {
                    org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient<
                            org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest>
                            client = oidcTokenResponseClientProvider.getIfAvailable();
                    if (client != null) {
                        token.accessTokenResponseClient(client);
                    }
                })
                .userInfoEndpoint(userInfo -> userInfo.oidcUserService(oidcLoginUserService))
                .permitAll());
        }

        // ログアウトの設定。OIDC endpointが利用可能な場合だけRP initiated logoutへ遷移する。
        // backup の書込み静止の間は、session の行の失効と LOGOUT の監査を解除の後へ回す（U-8。HTTP session は直ちに無効にする）。
        com.ses.backup.quiesce.BackupQuiesceLogoutDeferral logoutDeferral =
                new com.ses.backup.quiesce.BackupQuiesceLogoutDeferral(persistentSessionService, auditLogService,
                        backupWriteGateProvider::getIfAvailable, backupQuiesceMetricsProvider::getIfAvailable);
        http.logout(logout -> {
            // POST 限定: GET /logout による外部サイトからの強制ログアウト（A7-27）を防ぐ。
            logout.logoutRequestMatcher(PATHS.matcher(HttpMethod.POST, "/logout"))
                .addLogoutHandler((request, response, authentication) ->
                    logoutDeferral.revokeOnLogout(request, authentication))
                .invalidateHttpSession(true)
                .deleteCookies("JSESSIONID")
                .permitAll();
            ClientRegistrationRepository repository = clientRegistrationRepositoryProvider.getIfAvailable();
            OidcClientInitiatedLogoutSuccessHandler oidcHandler = null;
            if (oidcSecurityProperties.isEnabled() && repository != null) {
                oidcHandler = new OidcClientInitiatedLogoutSuccessHandler(repository);
                // redirect先は固定したlogin画面だけにし、request parameterのopen redirectを許さない。
                oidcHandler.setPostLogoutRedirectUri("{baseUrl}/login?logout");
            }
            final OidcClientInitiatedLogoutSuccessHandler selectedOidcHandler = oidcHandler;
            logout.logoutSuccessHandler((request, response, authentication) -> {
                logoutDeferral.recordLogoutAudit(authentication);
                if (selectedOidcHandler != null) {
                    selectedOidcHandler.onLogoutSuccess(request, response, authentication);
                } else {
                    response.sendRedirect("/login?logout");
                }
            });
        })
            // CSRF: Cookie(XSRF-TOKEN)→ヘッダー(X-XSRF-TOKEN)方式に移行。
            // 生トークンをCookieに載せ、JSがヘッダーへ複製する（SPA/AJAX向け標準構成）。
            .csrf(csrf -> csrf
                .csrfTokenRepository(csrfTokenRepository())
                .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                .ignoringRequestMatchers("/api/webhooks/**")
            );

        applyTransportSecurity(http);

        http
            // CSRFトークンを毎リクエストで解決し、XSRF-TOKEN Cookieを確実に発行する
            .addFilterAfter(new CsrfCookieFilter(), CsrfFilter.class);

        return http.build();
    }

    /**
     * Prometheus scrape専用SecurityFilterChain（HTTP Basicを受け付ける唯一の内部chain）。
     *
     * <p>対象は {@code Authorization: Basic ...} を伴う {@value #METRICS_ENDPOINT} への要求だけである。
     * Basic資格情報を伴わない要求（OIDC/form loginのsession主体、未認証の要求）は従来どおり業務chainへ流れ、
     * session失効・MFA未完了・break-glass scope等の自前filterによる検証を受ける。</p>
     * <ul>
     *   <li>sessionを読まず発行もしない。毎要求でBasic資格情報そのものを検証する。</li>
     *   <li>認証するのはscraper口座だけ（{@link #metricsAuthenticationManager()}）。DB利用者（管理者・break-glass・本番初回
     *       bootstrapの初期管理者を含む）のパスワードは照合しない。Basicの失敗は {@code LoginFailureHandler} を通らず、失敗回数・
     *       lock・監査・MFAのどれも伴わないため、照合すると推測の口になる（DOC-FINAL review N-2、ENT-AUTH-A）。</li>
     *   <li>GETだけを許可し、それ以外はdenyAll。cookie/sessionによる認証を受け付けず、
     *       状態を変える操作も持たないためCSRF tokenは扱わない。</li>
     * </ul>
     */
    @Bean
    @Order(2)
    public SecurityFilterChain metricsSecurityFilterChain(HttpSecurity http) throws Exception {
        BasicAuthenticationEntryPoint entryPoint = metricsEntryPoint();
        http
            .securityMatcher(metricsBasicRequestMatcher())
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(PATHS.matcher(HttpMethod.GET, METRICS_ENDPOINT))
                .hasRole(MetricsScraperAuthConfig.ROLE_METRICS_SCRAPER)
                .anyRequest().denyAll()
            )
            // authenticationManagerを明示し、親AuthenticationManager（DB利用者の照合）を持たせない
            .authenticationManager(metricsAuthenticationManager())
            .httpBasic(basic -> basic.authenticationEntryPoint(entryPoint))
            .addFilterBefore(loginThrottleFilter.forMetrics(),
                    org.springframework.security.web.authentication.www.BasicAuthenticationFilter.class)
            .exceptionHandling(ex -> ex.authenticationEntryPoint(entryPoint))
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .securityContext(context -> context.securityContextRepository(new NullSecurityContextRepository()))
            .requestCache(AbstractHttpConfigurer::disable)
            .csrf(AbstractHttpConfigurer::disable)
            .logout(AbstractHttpConfigurer::disable);

        applyTransportSecurity(http);
        return http.build();
    }

    /**
     * metrics chain専用のAuthenticationManager。親を持たず、scraper口座のproviderだけで認証する（資格情報が未設定なら誰も
     * 認証しない）。scraperの名前を誤ってbreak-glass名・{@value ProductionBootstrapMode#BOOTSTRAP_USERNAME} と同じに設定した場合も
     * その名前では認証させないよう、{@link BreakGlassBasicRejectingProvider} を先頭に残す。
     */
    private AuthenticationManager metricsAuthenticationManager() {
        // 専用providerは @Bean にしない（UserDetailsServiceの自動配線を壊し得るため、ここでだけ作る）
        AuthenticationProvider scraperProvider = MetricsScraperAuthConfig.createAuthenticationProvider(
                metricsScraperProperties, passwordEncoder);
        if (scraperProvider == null) {
            // 資格情報が無ければ、どの名前も照合せずに401（未知の名前との時間の差も無い）
            return new ProviderManager(List.of(new BreakGlassBasicRejectingProvider(oidcSecurityProperties)));
        }
        // scraper以外の名前は DaoAuthenticationProvider が時間合わせの照合を1回行う。照合の前に拒否する名前だけ速く返ると、
        // 時間の差でbreak-glassの名前を見分けられるため、同じ回数の照合をしてから拒否する（review P3-1）
        String timingGuardHash = passwordEncoder.encode("ses-metrics-timing-guard");
        return new ProviderManager(List.of(
                new BreakGlassBasicRejectingProvider(oidcSecurityProperties,
                        () -> passwordEncoder.matches("ses-metrics-timing-guard", timingGuardHash)),
                scraperProvider));
    }

    /**
     * {@value #METRICS_ENDPOINT} かつBasic資格情報を伴う要求だけに一致するmatcher。
     * 一致しない要求は業務chainへ流れるが、業務chainはBasicを処理しないため、判定の取りこぼしは
     * 「Basicが無視されて未認証扱い」になるだけで、自前filterの迂回にはならない（fail-closed）。
     */
    private static RequestMatcher metricsBasicRequestMatcher() {
        RequestMatcher basicCredentials = request -> {
            String header = request.getHeader(HttpHeaders.AUTHORIZATION);
            // BasicAuthenticationConverterと同じく前後空白を除き、scheme名の大小文字を区別しない
            return header != null && StringUtils.startsWithIgnoreCase(header.trim(), "Basic");
        };
        return new AndRequestMatcher(PATHS.matcher(METRICS_ENDPOINT), basicCredentials);
    }

    private static BasicAuthenticationEntryPoint metricsEntryPoint() {
        BasicAuthenticationEntryPoint entryPoint = new BasicAuthenticationEntryPoint();
        entryPoint.setRealmName(METRICS_REALM);
        return entryPoint;
    }

    /**
     * HTTPのままでもHTTPSへredirectしないhealth probe（FWD-SANITIZE P2-1）。完全一致の3pathだけで、
     * {@code /actuator/health/**} の他のpathや他のactuatorは含めない。
     *
     * <p>ECSのcontainer health check（task内の127.0.0.1から）とALBのtarget group health checkは
     * HTTPで直接届き、信頼プロキシ経由の {@code X-Forwarded-Proto} を持たない。HTTPS強制のままだと302になり、
     * {@code curl -f} は302を成功と扱うためLivenessState=BROKEN（503）を検知できず、ALBは {@code matcher=200} で
     * targetをhealthyにできない。応答は {@code show-details/show-components: never} によりUP/DOWNだけで、
     * cookie・sessionに依存せず秘密も含まないため、平文で返しても漏れる情報は無い。
     * loopbackを信頼プロキシにして {@code X-Forwarded-Proto} を受け入れる方式は採らない（同じtask内の任意の
     * processがHTTPS判定とclient IPを偽装できるようになるため）。
     */
    static final String[] PLAIN_HTTP_HEALTH_PROBES = {
        "/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness"
    };

    /** HTTPS強制とHSTSを全内部chainで同一にする（metrics chainだけ平文で到達させない）。 */
    private void applyTransportSecurity(HttpSecurity http) throws Exception {
        http.headers(headers -> {
            // #1187 外部host禁止方針の二重防御。画像は自サイト（要員写真・発行者画像等の
            // /api配下）とdata:/blob:（プレビュー）だけに限り、AI回答等に混入した外部
            // 画像URLへのブラウザ通信を止める。他のdirectiveは既存画面（inline script等）
            // への影響が大きいため付けない。
            headers.contentSecurityPolicy(csp -> csp
                .policyDirectives("img-src 'self' data: blob:"));
            // #1187 追加指摘: Referrer-Policy が通常画面・API・静的ファイルに無かった。URL（path・query）を
            // 外部へ渡さないよう、/activate の既存値と同じ no-referrer を全応答に付ける。
            headers.referrerPolicy(referrer -> referrer
                .policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER));
            if (requireHttps) {
                headers.httpStrictTransportSecurity(hsts -> hsts
                    .includeSubDomains(true)
                    .preload(false)
                    .maxAgeInSeconds(31536000));
            }
        });
        if (requireHttps) {
            org.springframework.security.web.util.matcher.RequestMatcher[] healthProbes =
                java.util.Arrays.stream(PLAIN_HTTP_HEALTH_PROBES)
                    .map(path -> (org.springframework.security.web.util.matcher.RequestMatcher)
                        PATHS.matcher(HttpMethod.GET, path))
                    .toArray(org.springframework.security.web.util.matcher.RequestMatcher[]::new);
            // health probe 以外の HTTP の要求を全て HTTPS へ redirect する。Spring Security 6.5 で requiresChannel
            // （ChannelProcessingFilter）は非推奨になったため、同じ位置に入る HttpsRedirectFilter（redirectToHttps）へ移した。
            // 対象と判定（転送 header を反映した後の scheme が https か）と redirect 先の host・port（80→443・8080→8443）は
            // 従来と同じ。違いは 2 つ。(1) redirect 先の URL の encode が変わる（HttpsRedirectFilter は URL を組み直して encode
            // するため、encode 済みの path・query の %XX が二重に encode され %25XX になる。例 ?keyword=%E7%94%B0 の検索語が
            // 「%E7%94%B0」という文字列になる）。(2) 対応の無い port（例 8081）への HTTP は、従来は同じ URI への相対 redirect
            // （繰り返し）だったが、今は 500 になる。どちらも本番では届かない: ALB の 80 は ALB 自身が HTTPS へ 301 し、app へは
            // HTTPS の listener からだけ来る（信頼する proxy の X-Forwarded-Proto: https で https と判断する）。redirect されるのは
            // VPC の中から 8080 へ直に HTTP で来た時だけで、その redirect 先は従来と同じく存在しない 8443。
            http.redirectToHttps(https -> https.requestMatchers(
                new org.springframework.security.web.util.matcher.NegatedRequestMatcher(
                    new org.springframework.security.web.util.matcher.OrRequestMatcher(healthProbes))));
        }
    }

    /**
     * metrics chainでbreak-glass利用者と本番初回bootstrapの初期管理者（{@value ProductionBootstrapMode#BOOTSTRAP_USERNAME}）の
     * Basic認証をパスワード照合前に拒否するprovider。
     * {@link DisabledException} は AccountStatusException のため、ProviderManagerは後続providerへ進まずに
     * その場で認証失敗（401）とする。どちらでもない名前は {@code null} を返し、scraperの認証へ委ねる。
     *
     * <p>metrics chainはDB利用者のパスワードを照合しない（{@link #metricsAuthenticationManager()}）。このproviderは、その上で
     * これらの名前をscraperの設定に関わらず拒否する二重の守りである（DOC-FINAL review N-2）。照合の前に拒否するので、正しい
     * パスワードでも誤ったパスワードでも同じ401になる。</p>
     */
    static final class BreakGlassBasicRejectingProvider implements AuthenticationProvider {

        private final OidcSecurityProperties oidcSecurityProperties;
        /** 拒否の前に行う時間合わせ（scraperの照合と同じ回数のencoderの計算）。 */
        private final Runnable beforeReject;

        BreakGlassBasicRejectingProvider(OidcSecurityProperties oidcSecurityProperties) {
            this(oidcSecurityProperties, () -> { });
        }

        BreakGlassBasicRejectingProvider(OidcSecurityProperties oidcSecurityProperties, Runnable beforeReject) {
            this.oidcSecurityProperties = oidcSecurityProperties;
            this.beforeReject = beforeReject;
        }

        @Override
        public Authentication authenticate(Authentication authentication) {
            String username = authentication.getName();
            if (username == null) {
                return null;
            }
            // DBの照合順序（大小文字・末尾空白を区別しない）で対象の行へ解決される表記揺れも止める
            String candidate = username.trim();
            if (ProductionBootstrapMode.BOOTSTRAP_USERNAME.equalsIgnoreCase(candidate)) {
                beforeReject.run();
                throw new DisabledException("bootstrap account cannot use HTTP Basic");
            }
            Set<String> breakGlassUsernames = oidcSecurityProperties.getBreakGlassUsernames();
            if (breakGlassUsernames == null) {
                return null;
            }
            boolean breakGlass = breakGlassUsernames.stream()
                    .anyMatch(name -> name != null && name.trim().equalsIgnoreCase(candidate));
            if (breakGlass) {
                beforeReject.run();
                throw new DisabledException("break-glass account cannot use HTTP Basic");
            }
            return null;
        }

        @Override
        public boolean supports(Class<?> authentication) {
            return UsernamePasswordAuthenticationToken.class.isAssignableFrom(authentication);
        }
    }

    private CookieCsrfTokenRepository csrfTokenRepository() {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieCustomizer(cookie -> cookie
            .secure(requireHttps)
            .sameSite("Lax"));
        return repository;
    }

    // PasswordEncoder の定義は PasswordEncoderConfig に集約した（ACC-SEC-P1-007）。
    // 明示的な dev/test プロファイルでのみ平文(NoOp)を許可し、prod は BCrypt、
    // プロファイル未指定・不明な場合は起動を fail-closed で失敗させる。

    /**
     * CSRFトークンを解決してCookie(XSRF-TOKEN)を確実に発行するためのフィルター。
     * CookieCsrfTokenRepositoryはトークンが読み出された時にCookieを書き込むため、
     * 各リクエストでgetToken()を呼び出してCookie発行をトリガーする。
     *
     * <p>静的ファイルとPWA shellの応答では発行しない。ログイン・ログアウトの直後はCookieが一度消えるため、
     * Service Workerのinstallなどが並行して取るファイルの応答が別のトークンを発行し、先に開いたログイン画面の
     * hidden項目（_csrf）と食い違って、正しいパスワードでも403になっていた。</p>
     */
    static class CsrfCookieFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                        FilterChain filterChain) throws ServletException, IOException {
            CsrfToken csrfToken = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
            if (csrfToken != null && !com.ses.common.util.SecurityInfrastructureUtils.isBackgroundAsset(request)) {
                // getToken() の呼び出しでCookieへの書き込みが行われる
                csrfToken.getToken();
            }
            filterChain.doFilter(request, response);
        }
    }
}
