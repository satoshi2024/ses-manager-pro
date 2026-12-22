package com.ses.controller.page;

import com.ses.common.exception.BusinessException;
import com.ses.privacy.production.PrivacyAccessGuard;
import com.ses.privacy.production.retention.policy.PrivacyPolicyExplanationService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.server.ResponseStatusException;

/**
 * NF07 保存ポリシー画面（{@code /privacy/policies}。#987）。表示内容は {@code /api/privacy/policies} から取得する。
 *
 * <p>画面の入口でも service 層の再認可を通す。公開スイッチ OFF は404、{@code privacy.policy.view} が無ければ403。
 */
@Controller
public class PrivacyPolicyPageController {

    private final PrivacyPolicyExplanationService explanationService;

    public PrivacyPolicyPageController(PrivacyPolicyExplanationService explanationService) {
        this.explanationService = explanationService;
    }

    @GetMapping("/privacy/policies")
    public String policies() {
        try {
            explanationService.requirePageAccess();
        } catch (PrivacyAccessGuard.PrivacyEntryNotFoundException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        } catch (BusinessException e) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return "privacy/policies";
    }
}
