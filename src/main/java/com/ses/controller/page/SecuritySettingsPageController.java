package com.ses.controller.page;

import com.ses.service.security.RememberedDevicePolicy;
import com.ses.service.security.SecondFactorAccess;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.server.ResponseStatusException;

/**
 * 自分の安全の設定（ENT-AUTH-D D3）。今、認証アプリを使える主体（緊急の口座・bootstrap と、bootstrap の間に事前に登録する管理者）だけが
 * 開ける。それ以外の人には 404（画面があることも示さない）。
 */
@Controller
@RequiredArgsConstructor
public class SecuritySettingsPageController {

    private final ObjectProvider<SecondFactorAccess> secondFactorAccess;
    private final ObjectProvider<RememberedDevicePolicy> rememberedDevicePolicy;

    @GetMapping("/security/settings")
    public String settings(Authentication authentication, HttpServletRequest request, Model model) {
        SecondFactorAccess access = secondFactorAccess.getIfAvailable();
        if (access == null || !access.mayUseTotp(authentication, request)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        // 確認コードの省略を終える方法の案内は、省略を選べる人にだけ出す（#1527）
        RememberedDevicePolicy policy = rememberedDevicePolicy.getIfAvailable();
        model.addAttribute("rememberedDeviceAvailable", policy != null && policy.targets(authentication));
        return "security/settings";
    }
}
