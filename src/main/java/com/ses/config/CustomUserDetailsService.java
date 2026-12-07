package com.ses.config;

import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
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
    private final LocalPasswordLoginPolicy localPasswordLoginPolicy;
    private final PasswordEncoder passwordEncoder;
    /** 照合の前に拒否する時の、時間合わせの照合に使うhash（どの利用者のものでもない。encoderと同じ強度）。 */
    private final String timingGuardHash;

    /**
     * コンストラクタインジェクション
     *
     * @param sysUserMapper ユーザーマッパー
     * @param oidcSecurityProperties OIDC/local login設定
     * @param localPasswordLoginPolicy パスワードの照合へ進んでよいかの判定
     * @param passwordEncoder 時間合わせの照合に使うencoder（照合そのものは DaoAuthenticationProvider が行う）
     */
    public CustomUserDetailsService(SysUserMapper sysUserMapper,
                                    OidcSecurityProperties oidcSecurityProperties,
                                    com.ses.service.security.BreakGlassService breakGlassService,
                                    LocalPasswordLoginPolicy localPasswordLoginPolicy,
                                    PasswordEncoder passwordEncoder) {
        this.sysUserMapper = sysUserMapper;
        this.oidcSecurityProperties = oidcSecurityProperties;
        this.breakGlassService = breakGlassService;
        this.localPasswordLoginPolicy = localPasswordLoginPolicy;
        this.passwordEncoder = passwordEncoder;
        this.timingGuardHash = passwordEncoder.encode(TIMING_GUARD_INPUT);
    }

    /** 知っている送信元の判定。未配線（単体の生成）なら、停止を常に見る。 */
    private com.ses.service.security.LoginThrottle loginThrottle;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLoginThrottle(com.ses.service.security.LoginThrottle loginThrottle) {
        this.loginThrottle = loginThrottle;
    }

    private static final String TIMING_GUARD_INPUT = "ses-login-timing-guard";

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

        // DB の照合順序は、アクセントや見えない文字の違いを区別しない。それだけで一致した行は、入力された名前の利用者ではない（節流の枠を
        // 表記ごとに分けて、1つの口座への推測を増やせないように。ENT-AUTH-E2 P2-3）
        if (sysUser == null || !com.ses.service.security.LoginThrottle.sameAccountName(username, sysUser.getUsername())) {
            throw new UsernameNotFoundException("ユーザーが見つかりません: " + username);
        }
        boolean breakGlassAllowed = breakGlassService.isLoginAllowed(username);
        if (!isConfiguredTenant(sysUser)
                || !localPasswordLoginPolicy.isLoginPermitted(username, sysUser, breakGlassAllowed)) {
            equalizeTiming();
            // パスワード照合前の拒否なので、LoginFailureHandler は失敗回数に数えない（D-P3-1）。
            throw new LocalLoginDisabledException();
        }

        // 他の送信元からの誤りによる停止に、以前にログインに成功した送信元の本人を巻き込まない（ENT-AUTH-E B11）。この送信元からの誤りは
        // 送信元×口座の節流が数える。緊急の口座と初期管理者の停止は今のまま
        if (sysUser.getLockedUntil() != null && loginThrottle != null
                && !LocalPasswordLoginPolicy.isReservedAccount(oidcSecurityProperties, sysUser.getUsername())
                && loginThrottle.isKnownSource(sysUser.getId())) {
            sysUser.setLockedUntil(null);
        }

        // ロールをSpring SecurityのGrantedAuthorityにマッピング（ROLE_プレフィックス付き）
        SimpleGrantedAuthority authority = new SimpleGrantedAuthority("ROLE_" + sysUser.getRole());

        LoginUser loginUser = LoginUser.forPasswordLogin(
            sysUser,
            Collections.singletonList(authority),
            oidcSecurityProperties.getTenantId()
        );
        // 無効・lock中の利用者は、DaoAuthenticationProvider が照合の前の検査で拒否する（isEnabled・isAccountNonLocked）。
        // Spring Security 6.5 から、その拒否でも provider が利用者の hash との照合を1回行う（alwaysPerformAdditionalChecksOnUser の
        // 既定が true）。ここでも照合すると2回になり、時間で見分けられるため、encoder の照合はせず lock の照会だけを合わせる
        if (!loginUser.isEnabled() || !loginUser.isAccountNonLocked()) {
            equalizeLockQuery();
        }
        return loginUser;
    }

    /**
     * 照合の前に拒否する経路でも、照合する経路と同じ回数（1回）だけ encoder の照合を行う（review P2-5）。しないと、BCrypt の時間の
     * 有無だけで、break-glass の名前・初期管理者・別 tenant の口座を外から見分けられる。未知の利用者と、無効・lock 中の口座は
     * {@code DaoAuthenticationProvider} が同じ目的の照合を1回行うため、ここでは行わない。
     */
    private void equalizeTiming() {
        passwordEncoder.matches(TIMING_GUARD_INPUT, timingGuardHash);
        equalizeLockQuery();
    }

    /**
     * 数える失敗が行う利用者行の lock の照会を1回行い、数えない拒否（停止中・local login を許していない口座）との往復の差を縮める
     * （ENT-AUTH-E C3。空の名前の行は無い）。
     */
    private void equalizeLockQuery() {
        sysUserMapper.selectByUsernameForUpdate("");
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
