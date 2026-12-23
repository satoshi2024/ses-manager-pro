package com.ses.service.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 退社済み要員（{@code t_engineer.resigned_at} 非NULL、V224）の表示可否。
 *
 * <p>退社済みは既定で一覧・検索から外す。「退社済みを表示」の条件で出せるのは
 * 管理者・人事（HR）だけとし、他のロールが条件を付けても外れたままにする。</p>
 *
 * <p>例外は要員一覧のExcel・CSV出力で、管理者・人事なら条件を付けなくても退社済みを含める（#1018）。
 * 出力は {@link #canViewResigned()} だけで判定し、画面の一覧は {@link #includeResigned(Boolean)} で判定する。</p>
 */
public final class ResignedEngineerVisibility {

    private ResignedEngineerVisibility() {
    }

    /** 現在の認証主体が退社済み要員を表示できるか（管理者・HR）。 */
    public static boolean canViewResigned() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return canViewResigned(authentication);
    }

    public static boolean canViewResigned(Authentication authentication) {
        if (authentication == null || authentication.getAuthorities() == null) {
            return false;
        }
        return authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_管理者".equals(authority.getAuthority())
                        || "ROLE_HR".equals(authority.getAuthority()));
    }

    /** 表示条件と権限の両方を満たす時だけ退社済みを含める。 */
    public static boolean includeResigned(Boolean requested) {
        return Boolean.TRUE.equals(requested) && canViewResigned();
    }
}
