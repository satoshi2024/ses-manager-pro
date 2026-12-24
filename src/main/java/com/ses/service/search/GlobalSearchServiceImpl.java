package com.ses.service.search;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.search.GlobalSearchResultDTO;
import com.ses.service.MenuCacheService;
import com.ses.service.security.AuthorizationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.*;

@Slf4j
@Service
public class GlobalSearchServiceImpl implements GlobalSearchService {

    private static final int MAX_RESULTS_PER_TYPE = 10;
    private static final long GLOBAL_SEARCH_TIMEOUT_MS = 3000L; // 3秒
    /** menu設定によらず全menuに到達できる特権ロール（MenuPermissionFilterと同じ扱い）。 */
    private static final String ADMIN_ROLE = "管理者";

    private final Map<String, GlobalSearchProvider> providerMap = new LinkedHashMap<>();
    private final ObjectProvider<AuthorizationService> authorizationServiceProvider;
    private final ObjectProvider<MenuCacheService> menuCacheServiceProvider;

    @Autowired
    public GlobalSearchServiceImpl(List<GlobalSearchProvider> providers,
                                  ObjectProvider<AuthorizationService> authorizationServiceProvider,
                                  ObjectProvider<MenuCacheService> menuCacheServiceProvider) {
        this.authorizationServiceProvider = authorizationServiceProvider;
        this.menuCacheServiceProvider = menuCacheServiceProvider;
        if (providers != null) {
            for (GlobalSearchProvider provider : providers) {
                providerMap.put(provider.getType().toUpperCase(), provider);
            }
        }
    }

    @Override
    public Map<String, List<GlobalSearchResultDTO>> search(String query, List<String> types) {
        if (!StringUtils.hasText(query) || query.trim().length() < 2) {
            throw new BusinessException(400, "検索キーワードは2文字以上入力してください");
        }

        String cleanedQuery = query.trim();
        Map<String, List<GlobalSearchResultDTO>> resultMap = new LinkedHashMap<>();

        Set<String> targetTypes = new HashSet<>();
        if (types != null && !types.isEmpty()) {
            for (String t : types) {
                if (StringUtils.hasText(t)) {
                    targetTypes.add(t.trim().toUpperCase());
                }
            }
        }

        AuthorizationService authService = authorizationServiceProvider.getIfAvailable();
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        long startTime = System.currentTimeMillis();

        for (Map.Entry<String, GlobalSearchProvider> entry : providerMap.entrySet()) {
            String typeKey = entry.getKey();
            if (!targetTypes.isEmpty() && !targetTypes.contains(typeKey)) {
                continue;
            }

            // P1-07: 全体タイムアウトチェック (3秒)
            if (System.currentTimeMillis() - startTime > GLOBAL_SEARCH_TIMEOUT_MS) {
                log.warn("横断検索の全体タイムアウト ({}ms) に達したため残りのプロバイダをスキップします: query={}", GLOBAL_SEARCH_TIMEOUT_MS, cleanedQuery);
                break;
            }

            GlobalSearchProvider provider = entry.getValue();

            // P1-06 / #1170: 開けない種別は結果に出さない。判定材料が欠けたら許可へ倒さず0件にする
            // （fail-closed）。action権限だけでは足りない: role-hr は invoice.* を持つが invoice
            // menuが無く /invoice・/api/invoices は403になるため、menu権限も併せて判定する。
            if (!isTypeVisible(authService, authentication, provider.getRequiredActionKey())) {
                resultMap.put(typeKey, List.of());
                continue;
            }

            try {
                List<GlobalSearchResultDTO> results = provider.search(cleanedQuery, MAX_RESULTS_PER_TYPE);
                if (results == null) {
                    results = List.of();
                }
                resultMap.put(typeKey, results);
            } catch (Exception e) {
                // P1-07: 例外発生時はログ出力し、0件として格納
                log.warn("検索プロバイダでエラーが発生しました: type={}", typeKey, e);
                resultMap.put(typeKey, List.of());
            }
        }

        return resultMap;
    }

    /**
     * その種別を検索結果に出してよいか。認証・認可bean・action key のいずれかが欠けたら出さない。
     * action権限（{@code <resource>.view}）と、その resource と同名の menu の両方を要求する
     * （menu_key は resource 名と一致する: engineer / customer / invoice 等。管理者は menu 設定で
     * 自己lockoutしないよう menu 判定だけ免除し、action判定は従来どおり通す）。
     */
    private boolean isTypeVisible(AuthorizationService authService, Authentication authentication,
                                  String actionKey) {
        if (authService == null || authentication == null || !authentication.isAuthenticated()
                || authentication instanceof org.springframework.security.authentication.AnonymousAuthenticationToken
                || !StringUtils.hasText(actionKey)) {
            return false;
        }
        if (!authService.isAllowed(authentication, actionKey)) {
            return false;
        }
        String role = SecurityUtils.currentRole();
        if (ADMIN_ROLE.equals(role)) {
            return true;
        }
        int separator = actionKey.indexOf('.');
        if (role == null || separator <= 0) {
            return false;
        }
        MenuCacheService menuCacheService = menuCacheServiceProvider == null
                ? null : menuCacheServiceProvider.getIfAvailable();
        if (menuCacheService == null) {
            return false;
        }
        try {
            List<String> allowedMenuKeys = menuCacheService.getMenuKeysByRole(role);
            return allowedMenuKeys != null && allowedMenuKeys.contains(actionKey.substring(0, separator));
        } catch (RuntimeException e) {
            log.warn("横断検索のmenu権限判定に失敗したため種別を非表示にします: action={}", actionKey, e);
            return false;
        }
    }
}
