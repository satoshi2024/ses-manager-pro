package com.ses.service.security;

import com.ses.config.ProductionBootstrapMode;
import com.ses.service.security.MfaRequirementPolicy.Requirement;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * {@link MfaRequirementPolicy} の答えの使い方（ENT-AUTH-D2 B1・B2・B8）。login・filter・API・画面は、判定の部品を直接読まずにこれを使う。
 *
 * <ul>
 *   <li>確かめられない時は「必須」にする: 本番で、local の主体が分からない（{@code LoginUser} でない・利用者や tenant が無い）、判定の
 *       部品が無い、部品が答えない時。本番でない構成（slice の試験）では、部品が無い時だけ「必須でない」とする。</li>
 *   <li>順序と「入口を使ってよいか」を、部品の答えと登録の有無から決める。部品の側に、順序と食い違う答えを書かせない。</li>
 * </ul>
 */
@Slf4j
@Component
public class SecondFactorAccess {

    private final Supplier<MfaRequirementPolicy> policy;
    private final Supplier<MfaService> mfaService;
    private final Supplier<ProductionBootstrapMode> bootstrapMode;
    private final boolean production;

    @Autowired
    public SecondFactorAccess(ObjectProvider<MfaRequirementPolicy> policy, ObjectProvider<MfaService> mfaService,
                              ObjectProvider<ProductionBootstrapMode> bootstrapMode, Environment environment) {
        this.policy = policy::getIfAvailable;
        this.mfaService = mfaService::getIfAvailable;
        this.bootstrapMode = bootstrapMode::getIfAvailable;
        this.production = environment.acceptsProfiles(Profiles.of("prod"));
    }

    /** bean の無い所（{@code LoginSuccessHandler} の単体の生成等）で、手元の協力者から同じ判定を作る。 */
    public SecondFactorAccess(MfaRequirementPolicy policy, MfaService mfaService, ProductionBootstrapMode bootstrapMode,
                              boolean production) {
        this.policy = () -> policy;
        this.mfaService = () -> mfaService;
        this.bootstrapMode = () -> bootstrapMode;
        this.production = production;
    }

    /** この主体に第二要素が必須か（確かめられない時は必須）。 */
    public Requirement requirementFor(Authentication authentication) {
        if (!isLocalSubject(authentication)) {
            return Requirement.NONE;
        }
        MfaRequirementPolicy available = policy.get();
        if (available == null) {
            return withoutPolicy(authentication, production);
        }
        if (production && AuthenticationSubjects.loginUser(authentication) == null) {
            return Requirement.BREAK_GLASS;
        }
        Requirement requirement = available.requirementFor(authentication);
        return requirement == null ? Requirement.BREAK_GLASS : requirement;
    }

    /** 判定の部品が無い時の答え（本番の local の主体は必須。本番でない slice の試験は必須でない）。 */
    public static Requirement withoutPolicy(Authentication authentication, boolean production) {
        return production && isLocalSubject(authentication) ? Requirement.BREAK_GLASS : Requirement.NONE;
    }

    /**
     * 第二要素を、初回のパスワードの変更より先に済ませるか。一般の利用者は登録済みなら先（登録の有無を確かめられない時も先＝変更を
     * 許さない側）、未登録なら変更の後。
     */
    public boolean isSecondFactorFirst(Requirement requirement, Authentication authentication) {
        return switch (requirement) {
            case NONE, BOOTSTRAP -> false;
            case BREAK_GLASS -> true;
            case LOCAL_USER -> !Boolean.FALSE.equals(enrolled(authentication));
        };
    }

    /** 登録済みか（案内する画面を選ぶだけで、通すかどうかには使わない）。 */
    public boolean isEnrolled(Authentication authentication) {
        return Boolean.TRUE.equals(enrolled(authentication));
    }

    /** TOTP の登録・検証の入口を使ってよいか（必須の主体、緊急の口座、bootstrap の間に事前に登録する管理者）。 */
    public boolean mayUseTotp(Authentication authentication, HttpServletRequest request) {
        if (!AuthenticationSubjects.isAuthenticated(authentication)) {
            return false;
        }
        MfaService service = mfaService.get();
        if (service != null && service.isRequired(authentication)) {
            return true;
        }
        return switch (requirementFor(authentication)) {
            case BREAK_GLASS, LOCAL_USER -> true;
            case BOOTSTRAP, NONE -> {
                // bootstrap は、印が本人に結び付いた期限内の session だけ。必須でない主体は、bootstrap の間の管理者だけ
                ProductionBootstrapMode mode = bootstrapMode.get();
                yield mode != null && mode.allowsMfaEnrollment(authentication, request);
            }
        };
    }

    private static boolean isLocalSubject(Authentication authentication) {
        return AuthenticationSubjects.isAuthenticated(authentication) && !AuthenticationSubjects.isFederated(authentication);
    }

    /** 登録済みか（確かめられない時は null）。 */
    private Boolean enrolled(Authentication authentication) {
        MfaService service = mfaService.get();
        Long userId = AuthenticationSubjects.userId(authentication);
        if (service == null || userId == null) {
            return null;
        }
        try {
            return service.isConfigured(userId);
        } catch (RuntimeException e) {
            log.warn("第二要素の登録の状態を確認できません", e);
            return null;
        }
    }
}
