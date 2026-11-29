package com.ses.service.security.impl;

import com.ses.config.LoginUser;
import com.ses.config.ProductionBootstrapMode;
import com.ses.service.security.AuthenticationSubjects;
import com.ses.service.security.MfaRequirementPolicy;
import com.ses.service.security.MfaService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/** {@link MfaRequirementPolicy} の実装。緊急の口座は {@link MfaService#isRequired}、bootstrap は初期管理者の local login で決める。 */
@Component
public class DefaultMfaRequirementPolicy implements MfaRequirementPolicy {

    private final Supplier<MfaService> mfaService;
    private final Supplier<ProductionBootstrapMode> bootstrapMode;

    @Autowired
    public DefaultMfaRequirementPolicy(ObjectProvider<MfaService> mfaService,
                                       ObjectProvider<ProductionBootstrapMode> bootstrapMode) {
        this.mfaService = mfaService::getIfAvailable;
        this.bootstrapMode = bootstrapMode::getIfAvailable;
    }

    /** bean の無い所（{@code LoginSuccessHandler} の単体の生成等）で、手元の協力者から同じ判定を作る。 */
    public DefaultMfaRequirementPolicy(MfaService mfaService, ProductionBootstrapMode bootstrapMode) {
        this.mfaService = () -> mfaService;
        this.bootstrapMode = () -> bootstrapMode;
    }

    @Override
    public Requirement requirementFor(Authentication authentication) {
        if (!AuthenticationSubjects.isAuthenticated(authentication) || AuthenticationSubjects.isFederated(authentication)) {
            return Requirement.NONE;
        }
        MfaService service = mfaService.get();
        if (service != null && service.isRequired(authentication)) {
            return Requirement.BEFORE_PASSWORD_CHANGE;
        }
        ProductionBootstrapMode mode = bootstrapMode.get();
        if (mode != null && mode.isRequested() && mode.isBootstrapReservedAccount(authentication.getName(),
                authentication.getPrincipal() instanceof LoginUser principal ? principal.getSysUser() : null)) {
            return Requirement.AFTER_PASSWORD_CHANGE;
        }
        return Requirement.NONE;
    }

    @Override
    public boolean mayUseTotp(Authentication authentication, HttpServletRequest request) {
        if (!AuthenticationSubjects.isAuthenticated(authentication)) {
            return false;
        }
        MfaService service = mfaService.get();
        if (service != null && service.isRequired(authentication)
                || requirementFor(authentication) == Requirement.BEFORE_PASSWORD_CHANGE) {
            return true;
        }
        // 変更の後に必須の主体（bootstrap）は、印が本人に結び付いた期限内の session だけ
        ProductionBootstrapMode mode = bootstrapMode.get();
        return mode != null && mode.allowsMfaEnrollment(authentication, request);
    }
}
