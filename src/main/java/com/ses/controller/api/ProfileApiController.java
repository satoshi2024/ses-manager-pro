package com.ses.controller.api;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.PasswordPolicyValidator;
import com.ses.config.PasswordChangeEnforcementFilter;
import com.ses.config.ProductionBootstrapMode;
import com.ses.dto.profile.PasswordChangeRequest;
import com.ses.entity.SysUser;
import com.ses.service.SysUserService;
import com.ses.service.security.PasswordReauthenticationService;
import com.ses.service.security.PersistentSessionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/profile")
@RequiredArgsConstructor
public class ProfileApiController {
    private final SysUserService sysUserService;
    private final PasswordEncoder passwordEncoder;
    private final PasswordReauthenticationService passwordReauthenticationService;
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.security.LocalAccountPolicy> localAccountPolicy;

    @PutMapping("/password")
    public ApiResult<Boolean> changePassword(@Valid @RequestBody PasswordChangeRequest req,
                                             Authentication authentication,
                                             HttpServletRequest request) {
        SysUser user = sysUserService.getOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getUsername, authentication.getName()));
        if (user == null) throw BusinessException.of("error.user.notFound");
        HttpSession session = request.getSession(false);
        boolean bootstrapSession = ProductionBootstrapMode.isBootstrapSessionOf(session, authentication);
        // 現在のパスワードの誤りはloginと同じ失敗回数・lockに数える（session を奪った者の総当たりの口にしない）。lock中は照合せず、
        // 誤りと同じ応答にする。期限付きの本番初回bootstrap sessionだけは数えず比べるだけにする（打ち間違いで初回の作業を止めない。
        // 入口はLBのアクセス元制限とbootstrapの期限で守る。deploy-runbook §5.1）。
        boolean currentPasswordMatches = bootstrapSession
                ? passwordReauthenticationService.matches(user, req.getCurrentPassword())
                : passwordReauthenticationService.verify(user, req.getCurrentPassword());
        if (!currentPasswordMatches)
            throw BusinessException.of("error.password.currentInvalid");
        if (passwordEncoder.matches(req.getNewPassword(), user.getPassword()))
            throw BusinessException.of("error.password.sameAsCurrent");
        // 設定コードで管理する local の利用者は、自分で替える時も同じ規則（既存のパスワードには遡らない。ENT-AUTH-E A3）
        com.ses.service.security.LocalAccountPolicy policy = localAccountPolicy.getIfAvailable();
        if (policy != null && policy.isManaged(user)) {
            PasswordPolicyValidator.validateLocal(req.getNewPassword(), user.getUsername());
        } else {
            PasswordPolicyValidator.validate(req.getNewPassword());
        }
        // 初回ログイン時のパスワード変更要求（配備時の初期admin）は、本人の変更が成功した時点で解除する。
        // password と変更要求の2列だけを書く専用メソッドを使う（継承した汎用更新をcontrollerから呼ばない。NF01計画 §4.1）。
        // 同じユーザーの他のsession（古いパスワードで入った別端末等）の失効も同じtransactionで行い、失効できなければ変更もしない。
        // 照合に使ったhashを渡し、照合の後に別の要求がパスワードを変えていたら409にする（古いパスワードで照合した要求で上書きさせない）。
        sysUserService.changeOwnPassword(user.getId(), user.getPassword(), passwordEncoder.encode(req.getNewPassword()),
                session == null ? null : (String) session.getAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE),
                bootstrapSession);
        // 更新が成功した後でだけ、このsessionの遮断（PasswordChangeEnforcementFilter）を解除する。
        if (session != null) {
            session.removeAttribute(PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE);
        }
        // login時点の値を持つ認証主体の要求も消す（break-glass sessionの変更経路の許可判定が参照する）。
        if (authentication.getPrincipal() instanceof com.ses.config.LoginUser loginUser
                && loginUser.getSysUser() != null) {
            loginUser.getSysUser().setPasswordChangeRequired(0);
        }
        return ApiResult.success(true);
    }
}
