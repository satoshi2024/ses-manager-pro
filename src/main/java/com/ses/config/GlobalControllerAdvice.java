package com.ses.config;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * RoleMenuServiceはObjectProvider経由で取得する。@ControllerAdviceは
 * @WebMvcTest等のテストスライスでも読み込まれるため、必須依存にすると
 * サービス層Beanが存在しないスライスで無関係なテストまで壊れてしまう。
 */
@Slf4j
@ControllerAdvice(basePackages = "com.ses.controller.page")
@RequiredArgsConstructor
public class GlobalControllerAdvice {

    private static final List<NavRoute> NAV_ROUTES = List.of(
            new NavRoute("/dashboard", "/dashboard"),
            new NavRoute("/my/attendance", "/my/attendance"),
            new NavRoute("/my/timesheet", "/my/timesheet"),
            new NavRoute("/my/leave", "/my/leave"),
            new NavRoute("/my/dashboard", "/my/dashboard"),
            new NavRoute("/my/profile", "/my/profile"),
            new NavRoute("/my/payroll", "/my/payroll"),
            new NavRoute("/my/expenses", "/my/expenses"),
            new NavRoute("/my/certification-learning-skill-gap", "/my/certification-learning-skill-gap"),
            new NavRoute("/my/one-on-ones", "/my/one-on-ones"),
            new NavRoute("/my/interviews", "/my/interviews"),
            new NavRoute("/my/treatment-statements", "/my/treatment-statements"),
            new NavRoute("/interview", "/interview"),
            new NavRoute("/labor-contract-deadlines", "/labor-contract-deadlines"),
            new NavRoute("/my/surveys", "/my/surveys"),
            new NavRoute("/my/lifecycle", "/my/lifecycle"),
            new NavRoute("/engineer-change-requests", "/engineer-change-requests"),
            new NavRoute("/bp-availability-ingestion", "/bp-availability-ingestion"),
            new NavRoute("/project-ingestion", "/project-ingestion"),
            new NavRoute("/contract-document", "/contract-document"),
            new NavRoute("/compliance-gate", "/compliance-gate"),
            new NavRoute("/dispatch-management", "/dispatch-management"),
            new NavRoute("/portal-admin", "/portal-admin"),
            new NavRoute("/work-record/attendance", "/work-record/attendance"),
            new NavRoute("/work-record/overtime-agreements", "/work-record/overtime-agreements"),
            new NavRoute("/work-calendar", "/work-calendar"),
            new NavRoute("/file-quarantine", "/file-quarantine"),
            new NavRoute("/approval/routes", "/approval/routes"),
            new NavRoute("/crm/leads", "/crm/leads"),
            new NavRoute("/crm/opportunities", "/crm/opportunities"),
            new NavRoute("/email/template", "/email/template"),
            new NavRoute("/accounting/integration", "/accounting/integration"),
            new NavRoute("/ai/evaluation", "/ai/evaluation"),
            new NavRoute("/ai/matching", "/ai/matching"),
            new NavRoute("/copilot", "/copilot"),
            new NavRoute("/security", "/security"),
            new NavRoute("/engineer", "/engineer"),
            new NavRoute("/lifecycle", "/lifecycle"),
            new NavRoute("/certification-learning-skill-gap", "/certification-learning-skill-gap"),
            new NavRoute("/customer", "/customer"),
            new NavRoute("/project", "/project"),
            new NavRoute("/candidate", "/candidate"),
            new NavRoute("/resume-ingestion", "/resume-ingestion"),
            new NavRoute("/bp-availability", "/bp-availability"),
            new NavRoute("/bp-company", "/bp-company"),
            new NavRoute("/proposal", "/proposal"),
            new NavRoute("/quotation", "/quotation"),
            new NavRoute("/sales-order", "/sales-order"),
            new NavRoute("/acceptance", "/acceptance"),
            new NavRoute("/contract", "/contract"),
            new NavRoute("/document/disposal", "/document/disposal"),
            new NavRoute("/document", "/document"),
            new NavRoute("/work-record", "/work-record"),
            new NavRoute("/leave", "/leave"),
            new NavRoute("/approval", "/approval"),
            new NavRoute("/expenses", "/expenses"),
            new NavRoute("/one-on-ones", "/one-on-ones"),
            new NavRoute("/surveys", "/surveys"),
            new NavRoute("/invoice", "/invoice"),
            new NavRoute("/reconciliation", "/reconciliation"),
            new NavRoute("/payroll", "/payroll"),
            new NavRoute("/analytics", "/analytics"),
            new NavRoute("/sales-performance", "/sales-performance"),
            new NavRoute("/management-reports", "/management-reports"),
            new NavRoute("/monthly-closing", "/monthly-closing"),
            new NavRoute("/compliance", "/compliance"),
            new NavRoute("/todo", "/todo"),
            new NavRoute("/ai", "/ai/matching"),
            new NavRoute("/organization", "/organization"),
            new NavRoute("/management-accounting", "/management-accounting"),
            new NavRoute("/user", "/user"),
            new NavRoute("/system-config", "/system-config"),
            new NavRoute("/audit-log", "/audit-log"),
            new NavRoute("/privacy/holds", "/privacy/holds"),
            new NavRoute("/privacy/policies", "/privacy/policies"),
            new NavRoute("/health/checkups", "/health/checkups"),
            new NavRoute("/health/doctor-interviews", "/health/doctor-interviews"),
            new NavRoute("/health/stress-checks", "/health/stress-checks"),
            new NavRoute("/health", "/health"),
            new NavRoute("/profile/health", "/profile/health")
    );

    /** NF07 保全 hold の画面の action（privacy-admin・role-admin の管理者だけが許可される）。 */
    private static final String PRIVACY_HOLD_VIEW_ACTION = "privacy.hold.view";

    private final ObjectProvider<com.ses.service.MenuCacheService> menuCacheServiceProvider;
    private final ObjectProvider<com.ses.service.security.AuthorizationService> authorizationServiceProvider;

    /**
     * 機能スイッチ。スライスでは存在しないためObjectProvider経由で取得し、未取得時は何も隠さない。
     * 既存の2引数constructorを保つためfield injectionにする（Spring管理外で生成した場合はnull）。
     */
    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<com.ses.config.feature.FeatureSwitches> featureSwitchesProvider;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.core.env.Environment environment;

    /** ロール表示名の多言語化用（#458）。スライスでは存在しないため任意依存にする。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<org.springframework.context.MessageSource> messageSourceProvider;

    @ModelAttribute("currentUri")
    public String currentUri(HttpServletRequest request) {
        return request.getRequestURI();
    }

    @ModelAttribute("currentNavKey")
    public String currentNavKey(HttpServletRequest request) {
        return currentNavKeyForUri(request.getRequestURI());
    }

    /**
     * URI から左ナビの現在位置キーを引く（#935: エラー画面は /error へ
     * ディスパッチされるため、元の画面の URI で引けるように切り出した）。
     */
    public String currentNavKeyForUri(String uri) {
        if (uri == null || uri.isBlank() || "/".equals(uri)) {
            return "/";
        }
        return NAV_ROUTES.stream()
                .filter(route -> isPathPrefix(uri, route.pathPrefix()))
                .max(Comparator.comparingInt(route -> route.pathPrefix().length()))
                .map(NavRoute::navKey)
                .orElse("/");
    }

    private static boolean isPathPrefix(String uri, String pathPrefix) {
        return uri.equals(pathPrefix) || uri.startsWith(pathPrefix + "/");
    }

    private record NavRoute(String pathPrefix, String navKey) {
    }

    /**
     * 言語切替リンクのベースURL(現在URI+クエリ、既存の lang パラメータは除去し
     * 末尾を "lang=" にした文字列)。テンプレート側で言語コードを連結して使う。
     * 例: th:href="${langSwitchBase} + 'en'"
     */
    @ModelAttribute("langSwitchBase")
    public String langSwitchBase(HttpServletRequest request) {
        return langSwitchBaseFor(request.getRequestURI(), request.getQueryString());
    }

    /**
     * URI とクエリ文字列から言語切替リンクのベースURLを組み立てる（既存の
     * lang パラメータだけ除去し、他のパラメータは保持して末尾を "lang=" にする）。
     * エラー画面（CustomErrorController）は元の画面の URI と
     * ERROR_QUERY_STRING で同じ組み立てを使うため切り出した。
     */
    public static String langSwitchBaseFor(String uri, String queryString) {
        StringBuilder sb = new StringBuilder(uri);
        sb.append('?');
        boolean hasParam = false;
        if (queryString != null && !queryString.isEmpty()) {
            for (String pair : queryString.split("&")) {
                if (pair.isEmpty() || pair.startsWith("lang=") || pair.equals("lang")) {
                    continue;
                }
                if (hasParam) {
                    sb.append('&');
                }
                sb.append(pair);
                hasParam = true;
            }
        }
        if (hasParam) {
            sb.append('&');
        }
        sb.append("lang=");
        return sb.toString();
    }

    /** 緊急の手続の判定（#1209）。スライスでは存在しないためObjectProvider経由で取得する。 */
    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<com.ses.service.security.BreakGlassService> breakGlassServiceProvider;

    /**
     * ログイン中ユーザーのロールがアクセス可能なメニューキー一覧
     * サイドバーのメニュー表示可否の判定に使用する。
     * 機能スイッチOFFの機能のメニューは、管理者を含む全ロールで除外する（権限ではなく公開可否）。
     */
    @ModelAttribute("allowedMenus")
    public List<String> allowedMenus(Authentication authentication, HttpServletRequest request) {
        List<String> menuKeys = resolveAllowedMenus(authentication);
        com.ses.config.feature.FeatureSwitches switches = featureSwitches();
        List<String> visible = switches == null ? menuKeys : switches.visibleMenuKeys(menuKeys);
        return filterBreakGlassMenus(authentication, request, visible);
    }

    /**
     * #1209: 緊急の口座の session では、束ねた手続が許す画面だけをメニューに出す
     * （押すと403になる項目を並べない）。判定できない時は出さない（fail-closed）。
     */
    private List<String> filterBreakGlassMenus(Authentication authentication, HttpServletRequest request,
                                               List<String> menuKeys) {
        jakarta.servlet.http.HttpSession session = request == null ? null : request.getSession(false);
        if (session == null
                || session.getAttribute(com.ses.service.security.BreakGlassService.INCIDENT_ID_ATTRIBUTE) == null) {
            return menuKeys;
        }
        com.ses.service.security.BreakGlassService breakGlass = breakGlassServiceProvider == null
                ? null : breakGlassServiceProvider.getIfAvailable();
        com.ses.service.MenuCacheService menuCacheService = menuCacheServiceProvider.getIfAvailable();
        if (breakGlass == null || menuCacheService == null) {
            return List.of();
        }
        try {
            return menuCacheService.getAllMenus().stream()
                    .filter(menu -> menuKeys.contains(menu.getMenuKey()))
                    .filter(menu -> {
                        String apiPrefix = menu.getApiPrefix();
                        if (apiPrefix == null || apiPrefix.isBlank()) {
                            apiPrefix = "/api/" + menu.getMenuKey();
                        }
                        String action = com.ses.service.security.ActionPermissionResolver.resolve("GET", apiPrefix);
                        return action != null
                                && breakGlass.allowsInBoundSession(request, authentication, action);
                    })
                    .map(com.ses.entity.Menu::getMenuKey)
                    .toList();
        } catch (RuntimeException e) {
            log.warn("緊急の口座のメニュー判定に失敗したためメニューを出しません: exceptionClass={}",
                    e.getClass().getSimpleName());
            return List.of();
        }
    }

    /** 緊急の口座で入っていることの帯（期限・ticket。#1209）。通常の session では null。 */
    public record EmergencyAccessBanner(String expiresAt, String ticket) {
    }

    @ModelAttribute("emergencyAccess")
    public EmergencyAccessBanner emergencyAccess(HttpServletRequest request) {
        jakarta.servlet.http.HttpSession session = request == null ? null : request.getSession(false);
        if (session == null
                || session.getAttribute(com.ses.service.security.BreakGlassService.INCIDENT_ID_ATTRIBUTE) == null) {
            return null;
        }
        Object expiresAt = session.getAttribute(
                com.ses.service.security.BreakGlassService.EXPIRES_AT_ATTRIBUTE);
        Object ticket = session.getAttribute(com.ses.service.security.BreakGlassService.TICKET_ATTRIBUTE);
        String expiresText = expiresAt instanceof java.time.LocalDateTime dateTime
                ? dateTime.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                : (expiresAt == null ? "" : String.valueOf(expiresAt));
        return new EmergencyAccessBanner(expiresText, ticket == null ? "" : String.valueOf(ticket));
    }

    /**
     * 機能スイッチOFFの機能の識別子（例: nf04）。サイドバー以外の埋込み導線
     * （PWA shell・資格番号の入力欄・要員詳細のライフサイクル欄）の表示制御に使う。
     */
    @ModelAttribute("disabledFeatures")
    public java.util.Set<String> disabledFeatures() {
        com.ses.config.feature.FeatureSwitches switches = featureSwitches();
        return switches == null ? Collections.emptySet() : switches.disabledKeys();
    }

    /**
     * NF07 保全 hold の導線を出すか（production-bridge-phased-plan.md §6.8）。{@code allowedMenus} は管理者に全 menu を返すため、
     * それだけでは権限の無い管理者（緊急の口座・group の無い管理者など）にも出てしまう。機能スイッチ ON の管理者についてだけ privacy action を判定し、
     * 判定部品が取れない・例外の場合は出さない（fail-closed。到達可否そのものは action 層と service 層が決める）。
     */
    @ModelAttribute("privacyHoldMenuAllowed")
    public boolean privacyHoldMenuAllowed(Authentication authentication) {
        return privacyMenuAllowed(authentication, com.ses.config.feature.Feature.NF07_RETENTION,
                PRIVACY_HOLD_VIEW_ACTION);
    }

    /** NF07 保存ポリシーの導線を出すか（#987。判定は保全 hold と同じ）。 */
    @ModelAttribute("privacyPolicyMenuAllowed")
    public boolean privacyPolicyMenuAllowed(Authentication authentication) {
        return privacyMenuAllowed(authentication, com.ses.config.feature.Feature.NF07_RETENTION,
                "privacy.policy.view");
    }

    /** 管理者の人数の不足（ENT-AUTH-F1 裁定4）。スライスでは存在しないためObjectProvider経由で取得し、未取得時は帯を出さない。 */
    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<AdministratorReadinessMonitor> administratorReadinessProvider;

    /** 管理者の画面の帯（人数の不足・認証アプリを登録していない日常の管理者）。管理者でなければ・不足が無ければ null。 */
    @ModelAttribute("administratorReadiness")
    public AdministratorReadinessMonitor.Readiness administratorReadiness(Authentication authentication) {
        if (authentication == null || authentication.getAuthorities().stream()
                .noneMatch(authority -> "ROLE_管理者".equals(authority.getAuthority()))) {
            return null;
        }
        AdministratorReadinessMonitor monitor =
                administratorReadinessProvider == null ? null : administratorReadinessProvider.getIfAvailable();
        try {
            return monitor == null ? null : monitor.current();
        } catch (RuntimeException e) {
            log.warn("[管理者] 管理者の人数の帯を作れません: exceptionClass={}", e.getClass().getSimpleName());
            return null;
        }
    }

    /** 第二要素の規則。スライスでは存在しないためObjectProvider経由で取得し、未取得時は導線を出さない。 */
    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<com.ses.service.security.SecondFactorAccess> secondFactorAccessProvider;

    /**
     * 「自分の安全の設定」の導線を出すか（今、認証アプリを使える主体だけ。ENT-AUTH-D D3）。到達の可否そのものは
     * {@code SecuritySettingsPageController} が同じ規則で決める。
     */
    @ModelAttribute("securitySettingsAvailable")
    public boolean securitySettingsAvailable(Authentication authentication, HttpServletRequest request) {
        com.ses.service.security.SecondFactorAccess access =
                secondFactorAccessProvider == null ? null : secondFactorAccessProvider.getIfAvailable();
        return access != null && access.mayUseTotp(authentication, request);
    }

    private boolean privacyMenuAllowed(Authentication authentication, com.ses.config.feature.Feature feature,
                                       String actionKey) {
        if (authentication == null || authentication.getAuthorities().stream()
                .noneMatch(authority -> "ROLE_管理者".equals(authority.getAuthority()))) {
            return false;
        }
        com.ses.config.feature.FeatureSwitches switches = featureSwitches();
        if (switches == null || !switches.isEnabled(feature)) {
            return false;
        }
        com.ses.service.security.AuthorizationService authorizationService =
                authorizationServiceProvider == null ? null : authorizationServiceProvider.getIfAvailable();
        if (authorizationService == null) {
            return false;
        }
        try {
            return authorizationService.isAllowed(authentication, actionKey);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private com.ses.config.feature.FeatureSwitches featureSwitches() {
        return featureSwitchesProvider == null ? null : featureSwitchesProvider.getIfAvailable();
    }

    private List<String> resolveAllowedMenus(Authentication authentication) {
        com.ses.service.MenuCacheService menuCacheService = menuCacheServiceProvider.getIfAvailable();
        if (authentication == null || menuCacheService == null) {
            return Collections.emptyList();
        }
        String role = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(authority -> authority.startsWith("ROLE_"))
                .findFirst()
                .map(authority -> authority.substring("ROLE_".length()))
                .orElse(null);
        if (role == null) {
            return Collections.emptyList();
        }
        try {
            if ("管理者".equals(role)) {
                return filterHealthMenus(authentication, filterProfileExcludedMenus(menuCacheService.getAllMenuKeys()));
            }
            // コンプライアンスゲートの画面は SecurityConfig で管理者のみに閉じている。
            // 承認API（HR・マネージャー可）のためにメニュー付与自体は残すが、
            // 開くと必ず403になるサイドバーの入口は出さない（#637）。
            java.util.function.Predicate<String> visibleToNonAdmin =
                    key -> !"compliance-gate".equals(key);
            List<String> roleMenuKeys = menuCacheService.getMenuKeysByRole(role);
            com.ses.service.security.AuthorizationService authorizationService =
                    authorizationServiceProvider.getIfAvailable();
            if (authorizationService == null) {
                return filterProfileExcludedMenus(roleMenuKeys.stream().filter(visibleToNonAdmin).toList());
            }
            return filterProfileExcludedMenus(menuCacheService.getAllMenus().stream()
                    .filter(menu -> roleMenuKeys.contains(menu.getMenuKey()))
                    .filter(menu -> {
                        String apiPrefix = menu.getApiPrefix();
                        if (apiPrefix == null || apiPrefix.isBlank()) {
                            apiPrefix = "/api/" + menu.getMenuKey();
                        }
                        String action = com.ses.service.security.ActionPermissionResolver.resolve("GET", apiPrefix);
                        return action != null && authorizationService.isAllowed(authentication, action);
                    })
                    .map(com.ses.entity.Menu::getMenuKey)
                    .filter(visibleToNonAdmin)
                    .toList());
        } catch (Exception e) {
            log.warn("メニュー権限の取得に失敗しました（role={}）", role, e);
            return Collections.emptyList();
        }
    }

    /**
     * 健康管理のメニュー（#1260）は割当てのある人にだけ出す。管理者は全メニューが返るため、
     * ここで action を確かめないと割当ての無い管理者にも見えてしまう。判定できない時は出さない。
     */
    private List<String> filterHealthMenus(Authentication authentication, List<String> menuKeys) {
        java.util.Map<String, String> healthMenus = java.util.Map.of(
                "health-worker", "health-worker.view",
                "health-checkup", "health-check.view",
                "health-doctor-interview", "doctor-interview.view",
                "health-stress-check", "stress-check.view");
        if (menuKeys.stream().noneMatch(healthMenus::containsKey)) {
            return menuKeys;
        }
        com.ses.service.security.AuthorizationService authorizationService =
                authorizationServiceProvider == null ? null : authorizationServiceProvider.getIfAvailable();
        return menuKeys.stream()
                .filter(key -> {
                    String action = healthMenus.get(key);
                    if (action == null) {
                        return true;
                    }
                    if (authorizationService == null) {
                        return false;
                    }
                    try {
                        return authorizationService.isAllowed(authentication, action);
                    } catch (RuntimeException e) {
                        return false;
                    }
                })
                .toList();
    }

    /** 健康管理の導線を出すか（サイドバー用。割当てのある人だけ）。 */
    @ModelAttribute("healthMenuAllowed")
    public boolean healthMenuAllowed(Authentication authentication) {
        com.ses.service.security.AuthorizationService authorizationService =
                authorizationServiceProvider == null ? null : authorizationServiceProvider.getIfAvailable();
        if (authorizationService == null || authentication == null) {
            return false;
        }
        try {
            return authorizationService.isAllowed(authentication, "health-worker.view")
                    || authorizationService.isAllowed(authentication, "health-check.view")
                    || authorizationService.isAllowed(authentication, "doctor-interview.view")
                    || authorizationService.isAllowed(authentication, "stress-check.view");
        } catch (RuntimeException e) {
            return false;
        }
    }

    private List<String> filterProfileExcludedMenus(List<String> menuKeys) {
        if (menuKeys == null || menuKeys.isEmpty()) {
            return menuKeys;
        }
        boolean prod = environment != null
                && environment.acceptsProfiles(org.springframework.core.env.Profiles.of("prod"));
        return menuKeys.stream()
                // #724 AI-08（D-1=A）: 経営Copilotは凍結中。付与（t_role_menu）が残っていても
                // 全ロールでメニューを出さない。再開は B2c-2 着手の決定とセットで行う。
                .filter(key -> !"management-copilot".equals(key))
                .filter(key -> !prod || !"ai-evaluation".equals(key))
                .toList();
    }

    /**
     * ヘッダーに出す利用者の名前（#1280）。氏名が無い主体（テストの素のUserDetails等）はログインIDを出す。
     */
    @ModelAttribute("currentDisplayName")
    public String currentDisplayName(Authentication authentication) {
        if (authentication == null) {
            return "";
        }
        if (authentication.getPrincipal() instanceof LoginUser loginUser && loginUser.getSysUser() != null
                && org.springframework.util.StringUtils.hasText(loginUser.getSysUser().getRealName())) {
            return loginUser.getSysUser().getRealName().strip();
        }
        return authentication.getName();
    }

    /**
     * ロール判定用の生ロール名（表示言語で変わらない。#1316・#1475）。
     * {@code currentRoleName} は表示用に翻訳されるため、テンプレートやJSで
     * 「要員」等の文字列と比較すると非日本語画面で判定が外れる。判定にはこちらを使う。
     */
    @ModelAttribute("currentRoleCode")
    public String currentRoleCode(Authentication authentication) {
        if (authentication == null) {
            return "";
        }
        return authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(a -> a.startsWith("ROLE_"))
                .map(a -> a.substring("ROLE_".length()))
                .findFirst()
                .orElse("");
    }

    /**
     * サイドバーに表示するロール名。
     *
     * <p>テンプレートから {@code principal.authorities} を直接出すと "[ROLE_管理者]" のような
     * 内部表現がそのまま画面に出てしまう。かといって principal の具象型(LoginUser)に依存すると、
     * principal が素の UserDetails であるテストスライス等で テンプレート評価が落ちる。
     * ここで権限名から接頭辞を外した表示用の文字列を用意し、テンプレートは型に依存しないようにする。
     */
    @ModelAttribute("currentRoleName")
    public String currentRoleName(Authentication authentication) {
        String role = currentRoleCode(authentication);
        // 既知ロールは表示言語に合わせる（#458）。未知のロール名・MessageSource不在時は原文のまま。
        String key = switch (role) {
            case "管理者" -> "user.role.admin";
            case "営業" -> "user.role.sales";
            case "HR" -> "user.role.hr";
            case "マネージャー" -> "user.role.manager";
            case "要員" -> "user.role.member";
            default -> null;
        };
        org.springframework.context.MessageSource source = messageSourceProvider == null
                ? null : messageSourceProvider.getIfAvailable();
        if (key == null || source == null) {
            return role;
        }
        return source.getMessage(key, null, role,
                org.springframework.context.i18n.LocaleContextHolder.getLocale());
    }
}
