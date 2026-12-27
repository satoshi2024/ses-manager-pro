package com.ses.service.security;

import com.ses.entity.Menu;
import com.ses.service.MenuCacheService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.access.WebInvocationPrivilegeEvaluator;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * 「この画面を開けるか」の判定（#1509）。左ナビ・画面の中のリンク・文書や通知の行き先が、画面の入口
 * （{@code MenuPermissionFilter} と {@code SecurityConfig}）と同じ結論になるよう、判定をここへ1つにまとめる。
 *
 * <p>次の3つを全て満たす時だけ「開ける」とする。判定できない時（部品が無い・例外）は「開けない」とする。</p>
 * <ol>
 *   <li>メニュー: 画面のメニューがロールに付いている（管理者は免除。どのメニューにも当たらない共通の画面は対象外）</li>
 *   <li>action: 画面の path から求めた action（無ければメニューの api_prefix から求めた action）が許可されている</li>
 *   <li>ロールの制限: {@code SecurityConfig} の規則が許す（対応表は持たず、Spring Security に答えさせる）</li>
 * </ol>
 *
 * <p>表示のための判定であり、入口の403の代わりにはならない。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MenuAccessService {

    private static final String ADMIN_ROLE = "管理者";
    private static final String ROLE_PREFIX = "ROLE_";
    private static final String CACHE_ATTRIBUTE_PREFIX = MenuAccessService.class.getName() + ".";

    /**
     * 画面は開けなくても付与が要るメニュー。HR・マネージャーは派遣コンプライアンスゲートの画面を開けないが、
     * 承認APIがこのメニューで守られている（#637）。
     */
    private static final Set<String> GRANTED_FOR_API_ONLY = Set.of("compliance-gate");

    private final ObjectProvider<MenuCacheService> menuCacheServiceProvider;
    private final ObjectProvider<AuthorizationService> authorizationServiceProvider;
    private final ObjectProvider<WebInvocationPrivilegeEvaluator> privilegeEvaluatorProvider;

    /**
     * path を受け持つメニュー。画面プレフィックス・APIプレフィックスのどちらかに前方一致するもののうち、
     * 一致が最長（最も具体的）のものを返す。{@code MenuPermissionFilter} もこれを使う。
     */
    public static Optional<Menu> matchMenu(Collection<Menu> menus, String path) {
        return menus.stream()
                .filter(menu -> matchedPrefixLength(menu, path) > 0)
                .max((a, b) -> Integer.compare(matchedPrefixLength(a, path), matchedPrefixLength(b, path)));
    }

    private static int matchedPrefixLength(Menu menu, String path) {
        return Math.max(prefixLength(menu.getPathPrefix(), path), prefixLength(menu.getApiPrefix(), path));
    }

    private static int prefixLength(String prefix, String path) {
        return prefix != null && !prefix.isEmpty() && path.startsWith(prefix) ? prefix.length() : 0;
    }

    /** メニューの画面を開く時の action。入口と同じく画面の path を先に見て、無ければ api_prefix から求める。 */
    public static String viewAction(Menu menu) {
        String action = StringUtils.hasText(menu.getPathPrefix())
                ? ActionPermissionResolver.resolve("GET", menu.getPathPrefix()) : null;
        if (action != null) {
            return action;
        }
        return ActionPermissionResolver.resolve("GET", StringUtils.hasText(menu.getApiPrefix())
                ? menu.getApiPrefix() : "/api/" + menu.getMenuKey());
    }

    /**
     * ログイン中の利用者が、このメニューの画面を開けるか（左ナビ用）。DBに届かない等の例外はそのまま投げる
     * （全メニュー分の待ちを重ねないよう、呼び出し側が最初の1件で打ち切る）。
     */
    public boolean canOpen(Authentication authentication, Menu menu) {
        String role = role(authentication);
        if (menu == null || role == null) {
            return false;
        }
        return cached("menu:" + role + ":" + authentication.getName() + ":" + menu.getMenuKey(),
                () -> hasMenu(role, menu)
                        && actionAllowed(authentication, viewAction(menu))
                        && roleAllowed(authentication, menu.getPathPrefix()));
    }

    /** ログイン中の利用者が、このURLの画面を開けるか（画面の中のリンク・サーバーが作るURL用）。クエリは見ない。 */
    public boolean canOpenPath(Authentication authentication, String url) {
        String role = role(authentication);
        String path = pathOf(url);
        if (role == null || path == null) {
            return false;
        }
        try {
            return cached("path:" + role + ":" + authentication.getName() + ":" + path,
                    () -> evaluatePath(authentication, role, path));
        } catch (RuntimeException e) {
            log.warn("画面を開けるかを判定できないため、開けないとして扱います: exceptionClass={}",
                    e.getClass().getSimpleName());
            return false;
        }
    }

    /** 現在の利用者で {@link #canOpenPath(Authentication, String)} を判定する。 */
    public boolean canCurrentUserOpenPath(String url) {
        return canOpenPath(SecurityContextHolder.getContext().getAuthentication(), url);
    }

    /**
     * メニューを付けても、そのロールでは画面を開けないメニューのキー（権限の設定画面用）。
     * {@code SecurityConfig} のロールの制限だけで決まり、利用者の権限グループには依らない。
     */
    public List<String> unopenableMenuKeys(String role) {
        MenuCacheService menuCacheService = menuCacheServiceProvider.getIfAvailable();
        if (!StringUtils.hasText(role) || menuCacheService == null) {
            return List.of();
        }
        Authentication roleOnly = UsernamePasswordAuthenticationToken.authenticated(
                "role-menu-setting", null, List.of(new SimpleGrantedAuthority(ROLE_PREFIX + role)));
        return menuCacheService.getAllMenus().stream()
                .filter(menu -> !GRANTED_FOR_API_ONLY.contains(menu.getMenuKey()))
                .filter(menu -> !roleAllowed(roleOnly, menu.getPathPrefix()))
                .map(Menu::getMenuKey)
                .toList();
    }

    private boolean evaluatePath(Authentication authentication, String role, String path) {
        if (!roleAllowed(authentication, path)) {
            return false;
        }
        // 「/」は入口のfilterも検査しない振り分け用のpath。
        if ("/".equals(path)) {
            return true;
        }
        MenuCacheService menuCacheService = menuCacheServiceProvider.getIfAvailable();
        if (menuCacheService == null) {
            return false;
        }
        Optional<Menu> menu = matchMenu(menuCacheService.getAllMenus(), path);
        String action = ActionPermissionResolver.resolve("GET", path);
        if (action == null && menu.isPresent()) {
            action = ActionPermissionResolver.resolve("GET", menu.get().getApiPrefix());
            if (action == null) {
                return false;
            }
        }
        // メニューもactionも無い共通の画面（/profile/calendar 等）は、入口と同じくロールの制限だけで決まる。
        return (action == null || actionAllowed(authentication, action))
                && (menu.isEmpty() || hasMenu(role, menu.get()));
    }

    private boolean hasMenu(String role, Menu menu) {
        if (ADMIN_ROLE.equals(role)) {
            return true;
        }
        MenuCacheService menuCacheService = menuCacheServiceProvider.getIfAvailable();
        return menuCacheService != null && menuCacheService.getMenuKeysByRole(role).contains(menu.getMenuKey());
    }

    private boolean actionAllowed(Authentication authentication, String action) {
        AuthorizationService authorizationService = authorizationServiceProvider.getIfAvailable();
        return action != null && authorizationService != null
                && cached("action:" + role(authentication) + ":" + authentication.getName() + ":" + action,
                        () -> authorizationService.isAllowed(authentication, action));
    }

    private boolean roleAllowed(Authentication authentication, String path) {
        WebInvocationPrivilegeEvaluator evaluator = privilegeEvaluatorProvider.getIfAvailable();
        return evaluator != null && StringUtils.hasText(path)
                && evaluator.isAllowed("", path, "GET", authentication);
    }

    /** 1回の画面表示（リクエスト）の中では、同じ判定を繰り返さない。 */
    private boolean cached(String key, BooleanSupplier evaluation) {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        String attributeName = CACHE_ATTRIBUTE_PREFIX + key;
        if (attributes != null
                && attributes.getAttribute(attributeName, RequestAttributes.SCOPE_REQUEST) instanceof Boolean known) {
            return known;
        }
        boolean result = evaluation.getAsBoolean();
        if (attributes != null) {
            attributes.setAttribute(attributeName, result, RequestAttributes.SCOPE_REQUEST);
        }
        return result;
    }

    private static String role(Authentication authentication) {
        if (authentication == null || authentication instanceof AnonymousAuthenticationToken
                || !authentication.isAuthenticated()) {
            return null;
        }
        return authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(authority -> authority != null && authority.startsWith(ROLE_PREFIX))
                .map(authority -> authority.substring(ROLE_PREFIX.length()))
                .findFirst().orElse(null);
    }

    /** アプリ内のURLからpathだけを取り出す。外部のURL（{@code //host} を含む）はnull。 */
    private static String pathOf(String url) {
        if (url == null || !url.startsWith("/") || url.startsWith("//")) {
            return null;
        }
        int end = url.length();
        for (char delimiter : new char[] {'?', '#'}) {
            int index = url.indexOf(delimiter);
            if (index >= 0) {
                end = Math.min(end, index);
            }
        }
        return url.substring(0, end);
    }
}
