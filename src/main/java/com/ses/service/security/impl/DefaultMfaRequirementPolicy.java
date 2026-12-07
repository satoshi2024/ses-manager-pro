package com.ses.service.security.impl;

import com.ses.config.LoginUser;
import com.ses.config.LoginModePolicy;
import com.ses.config.ProductionBootstrapMode;
import com.ses.service.security.AuthenticationSubjects;
import com.ses.service.security.MfaRequirementPolicy;
import com.ses.service.security.MfaService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * {@link MfaRequirementPolicy} の実装。緊急の口座は {@link MfaService#isRequired}、bootstrap は初期管理者の local login で決める。ログインの方式が
 * LOCAL なら、それ以外の全ての local の主体（要員を含む。まだ保存していない利用者も）が {@link Requirement#LOCAL_USER}（ENT-AUTH-F1 裁定2）。
 */
@Component
public class DefaultMfaRequirementPolicy implements MfaRequirementPolicy {

    private final Supplier<MfaService> mfaService;
    private final Supplier<ProductionBootstrapMode> bootstrapMode;
    private final Supplier<LoginModePolicy> loginMode;

    @Autowired
    public DefaultMfaRequirementPolicy(ObjectProvider<MfaService> mfaService,
                                       ObjectProvider<ProductionBootstrapMode> bootstrapMode,
                                       ObjectProvider<LoginModePolicy> loginMode) {
        this.mfaService = mfaService::getIfAvailable;
        this.bootstrapMode = bootstrapMode::getIfAvailable;
        this.loginMode = loginMode::getIfAvailable;
    }

    /** bean の無い所（{@code LoginSuccessHandler} の単体の生成等）で、手元の協力者から同じ判定を作る（方式は読まない）。 */
    public DefaultMfaRequirementPolicy(MfaService mfaService, ProductionBootstrapMode bootstrapMode) {
        this.mfaService = () -> mfaService;
        this.bootstrapMode = () -> bootstrapMode;
        this.loginMode = () -> null;
    }

    @Override
    public Requirement requirementFor(Authentication authentication) {
        if (!AuthenticationSubjects.isAuthenticated(authentication) || AuthenticationSubjects.isFederated(authentication)) {
            return Requirement.NONE;
        }
        MfaService service = mfaService.get();
        if (service == null || service.isRequired(authentication)) {
            // 緊急の口座かを確かめられない時は、必須でないとしない（ENT-AUTH-D2 B8）
            return Requirement.BREAK_GLASS;
        }
        ProductionBootstrapMode mode = bootstrapMode.get();
        if (mode != null && mode.isRequested() && mode.isBootstrapReservedAccount(authentication.getName(),
                authentication.getPrincipal() instanceof LoginUser principal ? principal.getSysUser() : null)) {
            return Requirement.BOOTSTRAP;
        }
        LoginModePolicy loginModePolicy = loginMode.get();
        return loginModePolicy != null && loginModePolicy.isLocal() ? Requirement.LOCAL_USER : Requirement.NONE;
    }
}
