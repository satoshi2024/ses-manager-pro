package com.ses.config;

import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Collections;

/**
 * カスタムユーザー認証サービス
 * データベースからユーザー情報を読み込み、Spring Securityの認証に使用する
 */
@Service
public class CustomUserDetailsService implements UserDetailsService {

    private final SysUserMapper sysUserMapper;
    private final OidcSecurityProperties oidcSecurityProperties;
    private final com.ses.service.security.BreakGlassService breakGlassService;

    /**
     * コンストラクタインジェクション
     *
     * @param sysUserMapper ユーザーマッパー
     * @param oidcSecurityProperties OIDC/local login設定
     */
    public CustomUserDetailsService(SysUserMapper sysUserMapper,
                                    OidcSecurityProperties oidcSecurityProperties,
                                    com.ses.service.security.BreakGlassService breakGlassService) {
        this.sysUserMapper = sysUserMapper;
        this.oidcSecurityProperties = oidcSecurityProperties;
        this.breakGlassService = breakGlassService;
    }

    /** 本番初回の期限付きbootstrap mode。slice等で不在なら従来どおり（bootstrap loginを許さない）。 */
    private ProductionBootstrapMode productionBootstrapMode;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setProductionBootstrapMode(ProductionBootstrapMode productionBootstrapMode) {
        this.productionBootstrapMode = productionBootstrapMode;
    }

    /**
     * ユーザー名でユーザー情報を読み込む
     * sys_userテーブルからユーザーを検索し、Spring SecurityのUserDetailsに変換する
     *
     * @param username ユーザー名
     * @return UserDetails 認証用ユーザー情報
     * @throws UsernameNotFoundException ユーザーが見つからない場合
     */
    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        // データベースからユーザーを検索
        SysUser sysUser = sysUserMapper.selectByUsername(username);

        if (sysUser == null) {
            throw new UsernameNotFoundException("ユーザーが見つかりません: " + username);
        }
        if (!isConfiguredTenant(sysUser) || !isLocalLoginAllowed(username, sysUser)) {
            // パスワード照合前の拒否なので、LoginFailureHandler は失敗回数に数えない（D-P3-1）。
            throw new LocalLoginDisabledException();
        }

        // ユーザーステータスの確認は LoginUser の isEnabled() で行われます

        // ロールをSpring SecurityのGrantedAuthorityにマッピング（ROLE_プレフィックス付き）
        SimpleGrantedAuthority authority = new SimpleGrantedAuthority("ROLE_" + sysUser.getRole());

        return new LoginUser(
            sysUser,
            Collections.singletonList(authority),
            oidcSecurityProperties.getTenantId()
        );
    }

    /**
     * local login（パスワードの照合）へ進んでよいか。break-glass の口座と本番の初期管理者 {@code admin} は、通常の local login が
     * 有効かに依らず、それぞれの許可（有効な incident・期限内の bootstrap）がある時だけ照合する（ENT-AUTH-A）。許可の無いまま照合すると、
     * 正しいパスワードは {@link LoginSuccessHandler} の拒否（500）、誤りは {@code /login?error} になり、当否を外から区別できる。
     *
     * <p>break-glass の名前の口座は bootstrap の許可では開かない（起動時検査も bootstrap 中の break-glass 名を拒否する）。それ以外の
     * 利用者は、通常の local login が有効な時だけ照合する（IdP 障害時の無制限の local fallback を防ぐ）。
     */
    private boolean isLocalLoginAllowed(String username, SysUser sysUser) {
        if (breakGlassService.isLoginAllowed(username)) {
            return true;
        }
        // 入力名と解決した行の名前のどちらかが break-glass 名なら break-glass の口座とみなす（照合順序が別の表記を同じ行へ
        // 解決しても、許可の無いまま照合しない）。
        if (oidcSecurityProperties.isBreakGlassUsername(username)
                || oidcSecurityProperties.isBreakGlassUsername(sysUser.getUsername())) {
            return false;
        }
        if (productionBootstrapMode != null) {
            // 本番初回の期限付きbootstrap中だけ、初期管理者adminのlocal loginを許す（他のユーザーは引き続き拒否）。
            if (productionBootstrapMode.isBootstrapLoginAllowed(username, sysUser)) {
                return true;
            }
            if (productionBootstrapMode.isBootstrapReservedAccount(username, sysUser)) {
                return false;
            }
        }
        return oidcSecurityProperties.isLocalLoginEnabled();
    }

    /**
     * 設定の tenant（{@code OIDC_TENANT_ID}）の利用者か。local login の主体の tenant は設定値で束縛するため、行の tenant が違う
     * 利用者を通すと、別 tenant の利用者が設定の tenant として扱われる（OIDC の主体は行の tenant を持ち、
     * {@link InternalTenantContextFilter} が設定値との不一致を拒否する）。{@code sys_user.tenant_id} は {@code NOT NULL}（V163。
     * 既定 {@code default}）のため、空の行は無い。設定が無い構成（prod は起動しない）では照合できないので従来どおり進める。
     */
    private boolean isConfiguredTenant(SysUser sysUser) {
        String configured = oidcSecurityProperties.getTenantId();
        if (!StringUtils.hasText(configured)) {
            return true;
        }
        return StringUtils.hasText(sysUser.getTenantId()) && configured.trim().equals(sysUser.getTenantId().trim());
    }
}
