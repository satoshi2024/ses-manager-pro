package com.ses.controller.page;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

import lombok.RequiredArgsConstructor;

/**
 * ログイン・ページ遷移コントローラー
 * ログイン画面、ダッシュボードなどのページ遷移を管理する
 */
@Controller
@RequiredArgsConstructor
public class LoginPageController {

    /** 会計年度の開始月を読む。テストスライスでは未配置でもよい（4月始まり）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.SystemConfigService systemConfigService;

    private final com.ses.service.MenuCacheService menuCacheService;
    private final com.ses.config.OidcSecurityProperties oidcSecurityProperties;
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.security.BreakGlassService>
            breakGlassServiceProvider;

    /**
     * 機能スイッチ。OFFの機能のメニューをログイン後の着地先に選ばない（404画面へ誘導しない）。
     * スライス・Spring管理外では未取得（null）となり、従来どおりの判定になる。
     */
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<com.ses.config.feature.FeatureSwitches>
            featureSwitchesProvider;

    /**
     * 本番初回の期限付きbootstrap mode。期限内だけ初期管理者のlocal login formを表示する
     * （通常local login無効・incident無しのprodでは、formが無いと初回ログインできないため）。
     * スライス・Spring管理外では未取得（null）となり、formの表示条件は従来どおり。
     */
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<com.ses.config.ProductionBootstrapMode>
            bootstrapModeProvider;

    /** ログインの方式（slice の試験では無い）。 */
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<com.ses.config.LoginModePolicy> loginModeProvider;

    /**
     * 「この画面を開けるか」の共通判定（#1509）。着地先はロールのメニュー付与だけでは決めない
     * （#1683: 会計閲覧だけのマネージャーは dashboard のメニューを持つが action が無く、403 へ誘導していた）。
     * スライス・Spring管理外では未取得（null）となり、従来どおりロールのメニューで決める。
     */
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.security.MenuAccessService>
            menuAccessServiceProvider;

    /** 自社向け会計帳簿スイッチ（#1566）。OFF の会計画面を着地先に選ばない（404画面へ誘導しない）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<com.ses.config.gl.GeneralLedgerProperties>
            generalLedgerPropertiesProvider;

    /**
     * ログインページを表示する
     *
     * @return ログインテンプレート名
     */
    @GetMapping("/login")
    public String loginPage(Model model) {
        model.addAttribute("oidcEnabled", oidcSecurityProperties.isEnabled());
        model.addAttribute("localLoginEnabled", oidcSecurityProperties.isLocalLoginEnabled());
        com.ses.service.security.BreakGlassService breakGlassService = breakGlassServiceProvider.getIfAvailable();
        model.addAttribute("breakGlassLoginEnabled", oidcSecurityProperties.isBreakGlassLoginEnabled()
                && breakGlassService != null && breakGlassService.hasActiveIncident());
        com.ses.config.ProductionBootstrapMode bootstrapMode =
                bootstrapModeProvider == null ? null : bootstrapModeProvider.getIfAvailable();
        model.addAttribute("bootstrapLoginEnabled", bootstrapMode != null && bootstrapMode.isActive());
        model.addAttribute("oidcRegistrationId", oidcSecurityProperties.getProviderRegistrationId());
        // ログインの方式ごとに日常の入口を1つにする（ENT-AUTH-F1。LOCAL は form と「初めての方」、OIDC は企業の SSO）。未設定は従来どおり
        com.ses.config.LoginModePolicy loginModePolicy = loginModeProvider == null ? null : loginModeProvider.getIfAvailable();
        com.ses.config.LoginMode loginMode = loginModePolicy == null ? null : loginModePolicy.mode();
        model.addAttribute("loginMode", loginMode == null ? null : loginMode.name());
        return "login";
    }

    /**
     * ルートパスからダッシュボードにリダイレクトする
     *
     * @return 適切なページへのリダイレクト
     */
    @GetMapping("/")
    public String index(org.springframework.security.core.Authentication auth,
                        jakarta.servlet.http.HttpServletRequest request) {
        if (auth == null || !auth.isAuthenticated()) {
            return "redirect:/login";
        }
        // #1209: 緊急の口座はダッシュボードを開けないため、使える画面へ直接案内する。
        // ユーザー管理が許されていればそこへ、無ければ自分の安全の設定へ。
        if (oidcSecurityProperties.isBreakGlassUsername(auth.getName())) {
            com.ses.service.security.BreakGlassService breakGlassService =
                    breakGlassServiceProvider == null ? null : breakGlassServiceProvider.getIfAvailable();
            if (breakGlassService != null
                    && breakGlassService.allowsInBoundSession(request, auth, "user.view")) {
                return "redirect:/user/list";
            }
            return "redirect:/security/settings";
        }
        boolean isEngineer = auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_要員".equals(a.getAuthority()));
        if (isEngineer) {
            return "redirect:/my/timesheet";
        }
        String role = auth.getAuthorities().stream()
                .filter(a -> a.getAuthority().startsWith("ROLE_"))
                .map(a -> a.getAuthority().substring(5))
                .findFirst().orElse("");
        if ("管理者".equals(role)) {
            return "redirect:/dashboard";
        }

        java.util.List<String> allowedMenus = openableMenuKeys(auth, role);
        if (allowedMenus.isEmpty()) {
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.FORBIDDEN, "アクセス可能なメニューがありません");
        }

        // ダッシュボード権限があれば最優先 (R7-05)
        if (allowedMenus.contains("dashboard")) {
            return "redirect:/dashboard";
        }

        for (com.ses.entity.Menu menu : menuCacheService.getAllMenus()) {
            if (allowedMenus.contains(menu.getMenuKey())) {
                String path = menu.getPathPrefix();
                if (path != null && !path.isEmpty()) {
                    // bare prefix を実際の一覧画面等へ変換する（R7-05）
                    switch (path) {
                        case "/ai": return "redirect:/ai/matching";
                        case "/candidate": return "redirect:/candidate/list";
                        case "/contract": return "redirect:/contract/list";
                        case "/customer": return "redirect:/customer/list";
                        case "/email/template": return "redirect:/email/template/list";
                        case "/engineer": return "redirect:/engineer/list";
                        case "/general-ledger": return "redirect:/general-ledger/entries";
                        case "/project": return "redirect:/project/list";
                        case "/proposal": return "redirect:/proposal/kanban";
                        case "/user": return "redirect:/user/list";
                        // 以下は prefix と 着地URL が同一（GetMapping が空または /）
                        case "/analytics":
                        case "/audit-log":
                        case "/contract-document":
                        case "/invoice":
                        case "/monthly-closing":
                        case "/payroll":
                        case "/quotation":
                        case "/sales-performance":
                        case "/system-config":
                        case "/todo":
                        case "/work-record":
                            return "redirect:" + path;
                        default: 
                            return "redirect:" + path;
                    }
                }
            }
        }

        throw new org.springframework.web.server.ResponseStatusException(
            org.springframework.http.HttpStatus.FORBIDDEN, "アクセス可能なメニューがありません");
    }

    /**
     * 着地先に選んでよいメニューキー。入口（{@code MenuPermissionFilter}）・左ナビと同じ
     * {@code MenuAccessService.canOpen}（メニュー付与・action・ロールの制限の積集合）で決めるため、
     * 閲覧専用グループだけの利用者（会計閲覧・健康情報の担当など）を権限の無い画面へ誘導しない（#1683）。
     * 判定部品が取れないスライスでは、従来どおりロールのメニュー付与で決める。
     */
    private java.util.List<String> openableMenuKeys(org.springframework.security.core.Authentication auth,
                                                     String role) {
        com.ses.service.security.MenuAccessService menuAccessService =
                menuAccessServiceProvider == null ? null : menuAccessServiceProvider.getIfAvailable();
        if (menuAccessService == null) {
            return visibleMenuKeys(menuCacheService.getMenuKeysByRole(role));
        }
        java.util.List<String> visible = visibleMenuKeys(menuCacheService.getAllMenus().stream()
                .map(com.ses.entity.Menu::getMenuKey).toList());
        return menuCacheService.getAllMenus().stream()
                .filter(menu -> visible.contains(menu.getMenuKey()))
                .filter(menu -> !"general-ledger".equals(menu.getMenuKey()) || generalLedgerEnabled())
                .filter(menu -> menuAccessService.canOpen(auth, menu))
                .map(com.ses.entity.Menu::getMenuKey)
                .toList();
    }

    private boolean generalLedgerEnabled() {
        if (generalLedgerPropertiesProvider == null) {
            // Spring管理外（単体試験の直接生成）では従来どおり判定しない。
            return true;
        }
        com.ses.config.gl.GeneralLedgerProperties props = generalLedgerPropertiesProvider.getIfAvailable();
        return props != null && props.isEnabled();
    }

    private java.util.List<String> visibleMenuKeys(java.util.List<String> menuKeys) {
        com.ses.config.feature.FeatureSwitches switches =
                featureSwitchesProvider == null ? null : featureSwitchesProvider.getIfAvailable();
        return switches == null ? menuKeys : switches.visibleMenuKeys(menuKeys);
    }

    /**
     * ダッシュボードページを表示する
     *
     * @return ダッシュボードテンプレート名
     */
    @GetMapping("/dashboard")
    public String dashboard(org.springframework.ui.Model model) {
        model.addAttribute("fiscalYearStartMonth",
                com.ses.common.util.FiscalYears.startMonth(systemConfigService));
        return "dashboard/index";
    }

    @GetMapping("/dashboard/profit")
    public String dashboardProfit() {
        return "dashboard/profit";
    }
}
