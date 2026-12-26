package com.ses.test;

import com.ses.service.MenuCacheService;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.MenuAccessService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.access.WebInvocationPrivilegeEvaluator;

import java.util.function.BiPredicate;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 「画面を開けるか」の共通部品（#1509）を、mockのメニュー・actionから組み立てる単体テスト用の部品。 */
public final class MenuAccessFixtures {

    private MenuAccessFixtures() {
    }

    /** ロールの制限（SecurityConfig）は全て許す。 */
    public static ObjectProvider<MenuAccessService> provider(ObjectProvider<MenuCacheService> menus,
                                                             ObjectProvider<AuthorizationService> authorization) {
        return provider(menus, authorization, (authentication, path) -> true);
    }

    /** ロールの制限を {@code (主体, path)} の条件で与える。 */
    public static ObjectProvider<MenuAccessService> provider(ObjectProvider<MenuCacheService> menus,
                                                             ObjectProvider<AuthorizationService> authorization,
                                                             BiPredicate<Authentication, String> roleRule) {
        return providerOf(service(menus, authorization, roleRule));
    }

    public static MenuAccessService service(ObjectProvider<MenuCacheService> menus,
                                            ObjectProvider<AuthorizationService> authorization,
                                            BiPredicate<Authentication, String> roleRule) {
        WebInvocationPrivilegeEvaluator evaluator = mock(WebInvocationPrivilegeEvaluator.class);
        when(evaluator.isAllowed(anyString(), anyString(), anyString(), any())).thenAnswer(invocation ->
                roleRule.test(invocation.getArgument(3), invocation.getArgument(1)));
        return new MenuAccessService(menus, authorization, providerOf(evaluator));
    }

    @SuppressWarnings("unchecked")
    public static <T> ObjectProvider<T> providerOf(T bean) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(bean);
        return provider;
    }
}
