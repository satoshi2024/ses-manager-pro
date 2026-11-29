package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.config.OidcSecurityProperties;
import com.ses.mapper.AccountSecurityEventMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 二人の確認の2人目になれるか（ENT-AUTH-E D2）。資格情報・role・権限 group・停止を別の管理者が変えた管理者は、24時間は2人目になれない
 * （1人の管理者が、もう1人の管理者の口座を作り替えて自分で承認することを止め、本人と他の管理者が通知で気付く時間を作る）。
 *
 * <p>この batch では break-glass の承認だけに使う。機能の開放・保全 hold の解除の承認・保存期間の規則の有効化・DSAR の承認・NF01 の
 * 二者確認は、別の branch との合流の後に同じ {@link #requireSettled} を呼ぶ。本番初回の bootstrap の間の操作は数えない（全ての管理者を
 * 作る手順そのもののため）。</p>
 */
@Component
@RequiredArgsConstructor
public class SensitiveActorPolicy {

    public static final Duration COOLING = Duration.ofHours(24);

    private final AccountSecurityEventMapper eventMapper;
    private final OidcSecurityProperties oidcProperties;
    private final Clock clock;

    /** @throws BusinessException 403 冷却の間（照会できない時は例外のまま＝拒否） */
    public void requireSettled(Long actorId) {
        String tenantId = StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
        if (actorId == null || eventMapper.countChangesByOthers(tenantId, actorId, LocalDateTime.now(clock).minus(COOLING),
                AccountSecurityEventType.coolingTypes()) > 0) {
            throw BusinessException.of(403, "error.sensitiveActor.cooling");
        }
    }
}
