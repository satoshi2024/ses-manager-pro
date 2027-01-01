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
            new NavRoute("/general-ledger/settings", "/general-ledger/settings"),
            new NavRoute("/general-ledger/entries", "/general-ledger/entries"),
            new NavRoute("/general-ledger/books", "/general-ledger/books"),
            new NavRoute("/general-ledger/bank-statements", "/general-ledger/bank-statements"),
            new NavRoute("/general-ledger/comparison", "/general-ledger/comparison"),
            new NavRoute("/general-ledger/switch", "/general-ledger/switch"),
            new NavRoute("/general-ledger/fixed-assets", "/general-ledger/fixed-assets"),
            new NavRoute("/general-ledger/year-end", "/general-ledger/year-end"),
            new NavRoute("/general-ledger/etax", "/general-ledger/etax"),
            new NavRoute("/general-ledger/eltax", "/general-ledger/eltax"),
            new NavRoute("/general-ledger/closing", "/general-ledger/closing"),
            new NavRoute("/general-ledger/documents", "/general-ledger/documents"),
            new NavRoute("/general-ledger", "/general-ledger/entries"),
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
            new NavRoute("/system-config/issuer-profile", "/system-config/issuer-profile"),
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

    /** ヘッダー「＋ 新規作成」の項目（メニューキーと .create action の resource 名が一致する）。 */
    private static final List<String> QUICK_ADD_RESOURCES =
            List.of("engineer", "project", "customer", "proposal", "contract");

    private final ObjectProvider<com.ses.service.MenuCacheService> menuCacheServiceProvider;
    private final ObjectProvider<com.ses.service.security.AuthorizationService> authorizationServiceProvider;
    private final ObjectProvider<com.ses.service.security.MenuAccessService> menuAccessServiceProvider;

    /**
     * 機能スイッチ。スライスでは存在しないためObjectProvider経由で取得し、未取得時は何も隠さない。
     * 既存のconstructorを保つためfield injectionにする（Spring管理外で生成した場合はnull）。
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

    /** 自社向け会計帳簿スイッチ（#1566）。スライスでは未配線の場合OFF扱い。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<com.ses.config.gl.GeneralLedgerProperties> generalLedgerPropertiesProvider;

    @ModelAttribute("generalLedgerEnabled")
    public boolean generalLedgerEnabled() {
        com.ses.config.gl.GeneralLedgerProperties props = generalLedgerPropertiesProvider == null
                ? null : generalLedgerPropertiesProvider.getIfAvailable();
        return props != null && props.isEnabled();
    }

    /**
     * 会計帳簿の登録・変更・削除ができるか（#1656）。閲覧専用グループ（gl-viewer）では
     * 画面の書き込みボタンを出さないため、body の data-gl-can-write へ渡す。
     * 会計の画面以外では判定せず true（ボタン自体が無い）。判定できない時は
     * ボタンを出さない（fail-closed。サーバー側の 403 と食い違わせない）。
     */
    @ModelAttribute("glCanWrite")
    public boolean glCanWrite(Authentication authentication, HttpServletRequest request) {
        // 判定はアプリ内pathで行う。生のURIはcontext path・X-Forwarded-Prefix・%エンコードを含み、
        // 会計画面に到達しているのに判定だけ外れて閲覧専用に書き込みボタンが出てしまう。
        String uri = com.ses.common.util.RequestPaths.pathWithinApplication(request);
        if (!(uri.equals("/general-ledger") || uri.startsWith("/general-ledger/"))) {
            return true;
        }
        if (authentication == null || isBootstrapSession(request)) {
            return false;
        }
        com.ses.service.security.AuthorizationService authorizationService =
                authorizationServiceProvider == null ? null : authorizationServiceProvider.getIfAvailable();
        if (authorizationService == null) {
            return false;
        }
        try {
            for (String action : List.of("general-ledger.create", "general-ledger.update", "general-ledger.delete")) {
                if (authorizationService.isAllowed(authentication, action)
                        && allowsInBreakGlassIfBound(request, authentication, action)) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException e) {
            log.warn("会計の書き込み権限の判定に失敗したためボタンを出しません: exceptionClass={}",
                    e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * 契約画面で押せる書き込み操作（create / update / delete）。権限の無い人に、押すと必ず
     * 403 になるボタンを出さないために使う（#1782）。契約の画面以外では判定しない。
     */
    @ModelAttribute("contractWriteActions")
    public List<String> contractWriteActions(Authentication authentication, HttpServletRequest request) {
        String uri = com.ses.common.util.RequestPaths.pathWithinApplication(request);
        if (!(uri.equals("/contract") || uri.startsWith("/contract/"))) {
            return List.of();
        }
        com.ses.service.security.AuthorizationService authorizationService =
                authorizationServiceProvider == null ? null : authorizationServiceProvider.getIfAvailable();
        if (authentication == null || isBootstrapSession(request) || authorizationService == null) {
            return List.of();
        }
        try {
            return java.util.stream.Stream.of("create", "update", "delete")
                    .filter(operation -> authorizationService.isAllowed(authentication, "contract." + operation)
                            && allowsInBreakGlassIfBound(request, authentication, "contract." + operation))
                    .toList();
        } catch (RuntimeException e) {
            log.warn("契約の書き込み権限の判定に失敗したためボタンを出しません: exceptionClass={}",
                    e.getClass().getSimpleName());
            return List.of();
        }
    }

    /** 書き込みのボタンを持つ画面と、その画面で判定する action（#1770・#1776）。 */
    private static final java.util.Map<String, List<String>> PAGE_WRITE_ACTIONS = java.util.Map.of(
            "/engineer", List.of("engineer.delete", "proposal.create"),
            "/customer", List.of("customer.create", "customer.update", "customer.delete"),
            "/project", List.of("project.create", "project.update", "project.delete", "proposal.create"),
            "/proposal", List.of("proposal.create", "proposal.update", "proposal.delete"),
            "/contract", List.of("contract.create", "contract.update", "contract.delete"),
            "/ai/matching", List.of("proposal.create"),
            "/interview", List.of("proposal.update"),
            "/email/template", List.of("email.create", "email.update", "email.delete"));

    /**
     * 今の画面で使えない書き込みの action。押すと必ず 403 になるボタンを出さないために使う
     * （body の data-denied-actions と各テンプレート）。上の画面以外は空。判定できない時は
     * その画面の action を全て使えない扱いにする（fail-closed。サーバー側の 403 は別に効く）。
     */
    @ModelAttribute("deniedActions")
    public List<String> deniedActions(Authentication authentication, HttpServletRequest request) {
        String uri = com.ses.common.util.RequestPaths.pathWithinApplication(request);
        List<String> actions = PAGE_WRITE_ACTIONS.entrySet().stream()
                .filter(entry -> isPathPrefix(uri, entry.getKey()))
                .map(java.util.Map.Entry::getValue).findFirst().orElse(List.of());
        if (actions.isEmpty()) {
            return actions;
        }
        com.ses.service.security.AuthorizationService authorizationService =
                authorizationServiceProvider == null ? null : authorizationServiceProvider.getIfAvailable();
        if (authentication == null || isBootstrapSession(request) || authorizationService == null) {
            return actions;
        }
        try {
            return actions.stream()
                    .filter(action -> !(authorizationService.isAllowed(authentication, action)
                            && allowsInBreakGlassIfBound(request, authentication, action)))
                    .toList();
        } catch (RuntimeException e) {
            log.warn("書き込み権限の判定に失敗したためボタンを出しません: exceptionClass={}",
                    e.getClass().getSimpleName());
            return actions;
        }
    }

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
        if (!generalLedgerEnabled()) {
            visible = visible.stream().filter(key -> !"general-ledger".equals(key)).toList();
        }
        return filterBreakGlassMenus(authentication, request, filterBootstrapMenus(request, visible));
    }

    /**
     * #1536: 本番初回 bootstrap session では BootstrapSessionFilter が通すユーザー管理だけを残し、
     * 押すと 403 になるメニューと「＋ 新規作成」を出さない。
     */
    private List<String> filterBootstrapMenus(HttpServletRequest request, List<String> menuKeys) {
        if (!isBootstrapSession(request)) {
            return menuKeys;
        }
        return menuKeys.stream().filter("user"::equals).toList();
    }

    /** #1536: 横断検索を出してよいか（bootstrap は常に不可、break-glass は search.view が許される時だけ）。 */
    @ModelAttribute("globalSearchAvailable")
    public boolean globalSearchAvailable(Authentication authentication, HttpServletRequest request) {
        return !isBootstrapSession(request) && allowsInBreakGlassIfBound(request, authentication, "search.view");
    }

    /** #1536: 「自分の健康」を出してよいか（bootstrap は不可、break-glass は profile.view が許される時だけ）。 */
    @ModelAttribute("profileHealthAvailable")
    public boolean profileHealthAvailable(Authentication authentication, HttpServletRequest request) {
        return !isBootstrapSession(request) && allowsInBreakGlassIfBound(request, authentication, "profile.view");
    }

    /** #1536: 「カレンダー連携」を出してよいか（/profile/calendar は action key が無く制限セッションでは常に 403）。 */
    @ModelAttribute("profileCalendarAvailable")
    public boolean profileCalendarAvailable(HttpServletRequest request) {
        return !isBootstrapSession(request) && !isBreakGlassSession(request);
    }

    /**
     * #1536: 「パスワード変更」を出してよいか。
     * bootstrap では常に到達でき、break-glass では初回変更が必要なときか profile.update が許されるときだけ通る。
     */
    @ModelAttribute("passwordChangeAvailable")
    public boolean passwordChangeAvailable(Authentication authentication, HttpServletRequest request) {
        if (isBootstrapSession(request) || !isBreakGlassSession(request)) {
            return true;
        }
        jakarta.servlet.http.HttpSession session = request.getSession(false);
        if (authentication != null && session != null
                && PasswordChangeEnforcementFilter.isChangeOutstanding(session, authentication)) {
            return true;
        }
        return allowsInBreakGlassIfBound(request, authentication, "profile.update");
    }

    /** #1536: ヘッダー「＋ 新規作成」で作成できる項目（メニュー可視・.create 許可・制限セッション範囲内の積集合）。 */
    @ModelAttribute("quickAddMenus")
    public java.util.Set<String> quickAddMenus(Authentication authentication, HttpServletRequest request,
                                               @ModelAttribute(name = "allowedMenus", binding = false)
                                               List<String> allowedMenus) {
        if (authentication == null || isBootstrapSession(request)
                || allowedMenus == null || allowedMenus.isEmpty()) {
            return Collections.emptySet();
        }
        com.ses.service.security.AuthorizationService authorizationService =
                authorizationServiceProvider == null ? null : authorizationServiceProvider.getIfAvailable();
        if (authorizationService == null) {
            return Collections.emptySet();
        }
        java.util.Set<String> allowed = new java.util.LinkedHashSet<>();
        try {
            // 接続プールの枯渇等で最初の 1 件が失敗したら打ち切り、全項目分の接続待ちを重ねない（#1244）
            for (String resource : QUICK_ADD_RESOURCES) {
                if (!allowedMenus.contains(resource)) {
                    continue;
                }
                String createAction = resource + ".create";
                if (authorizationService.isAllowed(authentication, createAction)
                        && allowsInBreakGlassIfBound(request, authentication, createAction)) {
                    allowed.add(resource);
                }
            }
        } catch (RuntimeException e) {
            log.warn("新規作成の権限判定に失敗したため項目を出しません: exceptionClass={}",
                    e.getClass().getSimpleName());
            return Collections.emptySet();
        }
        return Collections.unmodifiableSet(allowed);
    }

    private boolean allowsInBreakGlassIfBound(HttpServletRequest request, Authentication authentication, String action) {
        if (!isBreakGlassSession(request)) {
            return true;
        }
        com.ses.service.security.BreakGlassService breakGlass = breakGlassServiceProvider == null
                ? null : breakGlassServiceProvider.getIfAvailable();
        if (breakGlass == null) {
            return false;
        }
        try {
            return breakGlass.allowsInBoundSession(request, authentication, action);
        } catch (RuntimeException e) {
            log.warn("緊急の口座の導線判定に失敗したため導線を出しません: action={}, exceptionClass={}",
                    action, e.getClass().getSimpleName());
            return false;
        }
    }

    private static boolean isBootstrapSession(HttpServletRequest request) {
        jakarta.servlet.http.HttpSession session = request == null ? null : request.getSession(false);
        return session != null
                && session.getAttribute(ProductionBootstrapMode.SESSION_ATTRIBUTE) != null;
    }

    private static boolean isBreakGlassSession(HttpServletRequest request) {
        jakarta.servlet.http.HttpSession session = request == null ? null : request.getSession(false);
        return session != null
                && session.getAttribute(com.ses.service.security.BreakGlassService.INCIDENT_ID_ATTRIBUTE) != null;
    }

    /**
     * #1209: 緊急の口座の session では、束ねた手続が許す画面だけをメニューに出す
     * （押すと403になる項目を並べない）。判定できない時は出さない（fail-closed）。
     */
    private List<String> filterBreakGlassMenus(Authentication authentication, HttpServletRequest request,
                                               List<String> menuKeys) {
        if (!isBreakGlassSession(request)) {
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
                        String action = com.ses.service.security.MenuAccessService.viewAction(menu);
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
            // 入口（MenuPermissionFilter・SecurityConfig）と同じ判定で、開けるメニューだけを出す（#1509）。
            com.ses.service.security.MenuAccessService menuAccessService = menuAccessServiceProvider.getIfAvailable();
            if (menuAccessService == null) {
                return Collections.emptyList();
            }
            return filterProfileExcludedMenus(menuCacheService.getAllMenus().stream()
                    .filter(menu -> menuAccessService.canOpen(authentication, menu))
                    .map(com.ses.entity.Menu::getMenuKey)
                    .toList());
        } catch (Exception e) {
            log.warn("メニュー権限の取得に失敗しました（role={}）", role, e);
            return Collections.emptyList();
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
