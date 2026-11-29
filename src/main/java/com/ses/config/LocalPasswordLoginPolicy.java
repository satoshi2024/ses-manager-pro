package com.ses.config;

import com.ses.entity.SysUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 内部利用者のパスワード（local login）についての判定を1か所に集める（ENT-AUTH-A2。review P2-2・P3-9）。
 *
 * <ul>
 *   <li>{@link #isPasswordUsableForLogin}: その利用者のパスワードが login に使えるか（その時点の許可の有無は問わない）。次の3つは全て
 *       この判定だけを使う: 再認証の誤りを失敗回数に数えるか、再認証で lock を見るか、パスワードの変更で session を失効させるか。
 *       使えない利用者（OIDC だけの環境の OIDC の利用者）で数えると、本人の再認証の誤りが lock になり、lock を見る認可の判定
 *       （機能の開放・privacy・integration hub）が本人を拒否するようになる（D-P3-1 と同じ）。</li>
 *   <li>{@link #isLoginPermitted}: login の入口で、今パスワードの照合へ進んでよいか（{@link CustomUserDetailsService}）。
 *       これが true になる利用者は、必ず {@link #isPasswordUsableForLogin} も true になる。</li>
 * </ul>
 */
@Component
public class LocalPasswordLoginPolicy {

    private final OidcSecurityProperties oidcSecurityProperties;

    /** 本番初回の期限付きbootstrap mode。slice等で不在なら従来どおり（bootstrap loginを許さない）。 */
    private ProductionBootstrapMode productionBootstrapMode;

    public LocalPasswordLoginPolicy(OidcSecurityProperties oidcSecurityProperties) {
        this.oidcSecurityProperties = oidcSecurityProperties;
    }

    @Autowired(required = false)
    public void setProductionBootstrapMode(ProductionBootstrapMode productionBootstrapMode) {
        this.productionBootstrapMode = productionBootstrapMode;
    }

    /**
     * その利用者のパスワードが login に使えるか。通常の local login が有効なら全員、無効でも break-glass の口座と初期管理者
     * （本番初回 bootstrap）は使える。break-glass の incident・bootstrap の期限がその時点で有効かは問わない。
     */
    public boolean isPasswordUsableForLogin(String username) {
        return oidcSecurityProperties.isLocalLoginEnabled()
                || oidcSecurityProperties.isBreakGlassUsername(username)
                || ProductionBootstrapMode.namesBootstrapAccount(username);
    }

    /** 緊急の口座か初期管理者の名前か（手順と停止の扱いを、一般の local の利用者と分ける）。 */
    public static boolean isReservedAccount(OidcSecurityProperties oidcSecurityProperties, String username) {
        return oidcSecurityProperties.isBreakGlassUsername(username) || ProductionBootstrapMode.namesBootstrapAccount(username);
    }

    /**
     * login の入口で、今パスワードの照合へ進んでよいか。break-glass の口座と本番の初期管理者 {@code admin} は、通常の local login が
     * 有効かに依らず、それぞれの許可（有効な incident・期限内の bootstrap）がある時だけ照合する（ENT-AUTH-A）。許可の無いまま照合すると、
     * 正しいパスワードは {@link LoginSuccessHandler} の拒否（500）、誤りは {@code /login?error} になり、当否を外から区別できる。
     *
     * <p>break-glass の名前の口座は bootstrap の許可では開かない（起動時検査も bootstrap 中の break-glass 名を拒否する）。それ以外の
     * 利用者は、通常の local login が有効な時だけ照合する（IdP 障害時の無制限の local fallback を防ぐ）。
     *
     * @param username          login の入力名
     * @param user              入力名が解決した行
     * @param breakGlassAllowed {@code BreakGlassService#isLoginAllowed} の結果
     */
    public boolean isLoginPermitted(String username, SysUser user, boolean breakGlassAllowed) {
        if (breakGlassAllowed) {
            return true;
        }
        // 入力名と解決した行の名前のどちらかが break-glass 名なら break-glass の口座とみなす（照合順序が別の表記を同じ行へ
        // 解決しても、許可の無いまま照合しない）。
        if (oidcSecurityProperties.isBreakGlassUsername(username)
                || oidcSecurityProperties.isBreakGlassUsername(user.getUsername())) {
            return false;
        }
        if (productionBootstrapMode != null) {
            // 本番初回の期限付きbootstrap中だけ、初期管理者adminのlocal loginを許す（他のユーザーは引き続き拒否）。
            if (productionBootstrapMode.isBootstrapLoginAllowed(username, user)) {
                return true;
            }
            if (productionBootstrapMode.isBootstrapReservedAccount(username, user)) {
                return false;
            }
        }
        return oidcSecurityProperties.isLocalLoginEnabled();
    }
}
