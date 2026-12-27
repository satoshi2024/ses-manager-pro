package com.ses.controller.page;

import com.ses.service.security.AuthenticationSubjects;
import com.ses.service.security.MfaRequirementPolicy;
import com.ses.service.security.MfaService;
import com.ses.service.security.RememberedDevicePolicy;
import com.ses.service.security.SecondFactorAccess;
import com.ses.service.security.SecondFactorPending;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/** 認証アプリの登録と、確認コードの入力の画面。 */
@Controller
@RequiredArgsConstructor
public class MfaPageController {

    private final ObjectProvider<Clock> clock;
    private final ObjectProvider<SecondFactorAccess> secondFactorAccess;
    private final ObjectProvider<RememberedDevicePolicy> rememberedDevicePolicy;
    private final ObjectProvider<MfaService> mfaService;

    @GetMapping("/mfa/setup")
    public String setup(Authentication authentication, HttpServletRequest request, Model model) {
        model.addAttribute("setupMinutes", setupMinutes(authentication, request));
        SecondFactorAccess access = secondFactorAccess.getIfAvailable();
        // 設定コードで管理する利用者の初めての登録は、設定コードの画面でだけ行う（この画面は案内だけを出す）
        model.addAttribute("activationRequired", access != null && !access.isEnrolled(authentication)
                && access.requirementFor(authentication) == MfaRequirementPolicy.Requirement.LOCAL_USER);
        return "mfa/setup";
    }

    @GetMapping("/mfa/challenge")
    public String challenge(Authentication authentication, HttpServletRequest request, Model model) {
        model.addAttribute("rememberDays", rememberDays(authentication, request));
        return "mfa/challenge";
    }

    /** 「この端末では省略する」を出す時の日数（選べない人・login の途中でない session・確かめられない時は null で、出さない。#1527）。 */
    private Integer rememberDays(Authentication authentication, HttpServletRequest request) {
        RememberedDevicePolicy policy = rememberedDevicePolicy.getIfAvailable();
        MfaService mfa = mfaService.getIfAvailable();
        Long userId = AuthenticationSubjects.userId(authentication);
        if (policy == null || mfa == null || SecondFactorPending.of(request.getSession(false), userId) == null
                || !policy.targets(authentication) || mfa.restrictedUntil(userId) != null) {
            return null;
        }
        return policy.days();
    }

    /**
     * この画面の登録に使える分数。QR は30分で無効になるが、第二要素の前の login はそれより早く切れる（残りを切り捨てで示し、実際より長く
     * 見せない）。
     */
    private long setupMinutes(Authentication authentication, HttpServletRequest request) {
        SecondFactorPending pending = SecondFactorPending.of(request.getSession(false),
                AuthenticationSubjects.userId(authentication));
        Duration remaining = MfaService.SETUP_LIFETIME;
        if (pending != null) {
            Clock available = clock.getIfAvailable(Clock::systemUTC);
            Duration login = Duration.between(Instant.now(available), pending.deadline());
            remaining = login.compareTo(remaining) < 0 ? login : remaining;
        }
        return Math.max(1, remaining.toMinutes());
    }
}
