package com.ses.service.security;

import com.ses.entity.Engineer;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Collection;

/**
 * 要員の生年月日・性別（{@code t_engineer.birth_date} / {@code gender}、#1067）の閲覧・編集可否（#1119）。
 *
 * <p>この2項目は派遣の法定帳票（派遣先通知書・派遣元管理台帳等）のための人事情報で、
 * 営業の提案業務には要らない。派遣先通知書でも営業向けの版は年齢・性別を伏せる決まりであり、
 * 一覧・詳細APIの応答に含めると画面に出ていなくても営業・マネージャーへ全要員分が渡ってしまう。
 * 給与（{@code payroll.view}）・派遣管理・退社済み表示と同じく、管理者と人事（HR）だけに開く。</p>
 *
 * <p>伏せたロールが編集モーダルを保存しても既存値が消えないよう、更新時は
 * {@link #preserveOnUpdate(Engineer, Engineer)} で送信値を既存値へ差し替える
 * （モーダルは空欄を明示的な {@code null} として送るため、そのままでは
 * 「編集で空にした」扱いでNULL保存されてしまう）。新規登録でも同じ理由で送信値は捨てる。</p>
 */
public final class EngineerPiiVisibility {

    private EngineerPiiVisibility() {
    }

    /** 現在の認証主体が生年月日・性別を見られるか（管理者・HR）。 */
    public static boolean canView() {
        return canView(SecurityContextHolder.getContext().getAuthentication());
    }

    public static boolean canView(Authentication authentication) {
        if (authentication == null || authentication.getAuthorities() == null) {
            return false;
        }
        return authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_管理者".equals(authority.getAuthority())
                        || "ROLE_HR".equals(authority.getAuthority()));
    }

    /** 応答用に生年月日・性別を伏せる。保存対象の実体には使わないこと。 */
    public static void mask(Engineer engineer) {
        if (engineer != null) {
            engineer.setBirthDate(null);
            engineer.setGender(null);
        }
    }

    /** 権限が無ければ全件伏せる（CSV出力など、行の集まりをそのまま出す経路用）。 */
    public static void maskAllIfUnauthorized(Collection<? extends Engineer> engineers) {
        if (engineers != null && !canView()) {
            engineers.forEach(EngineerPiiVisibility::mask);
        }
    }

    /**
     * 更新で書き込む実体の生年月日・性別を、権限が無ければ既存値へ差し替える。
     * 伏せられたロールは値を知らないため、送信値（空欄の {@code null} 含む）を
     * 変更の意思として扱わず、既存値をそのまま書き戻す。
     */
    public static void preserveOnUpdate(Engineer target, Engineer existing) {
        if (target != null && existing != null && !canView()) {
            target.setBirthDate(existing.getBirthDate());
            target.setGender(existing.getGender());
        }
    }

    /** 新規登録で、権限が無ければ送信された生年月日・性別を捨てる。 */
    public static void discardOnCreate(Engineer target) {
        if (target != null && !canView()) {
            mask(target);
        }
    }
}
