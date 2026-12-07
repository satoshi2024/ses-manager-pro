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
 * 二人で行う確認の冷却（ENT-AUTH-E D2、E2 P2-5）。資格情報・role・権限 group・外部 ID を別の管理者に変えられた管理者は、24時間は確認に
 * 加われない（変えた人が、その口座で自分の申請を承認する・その口座で申請して自分で承認する、のどちらも止める。通知を見た本人が気付く時間に
 * する）。
 *
 * <p>呼ぶ側は、<b>関わる全員</b>（申請者・先に承認した人・承認する人・実行する人）を渡す。break-glass の起票と承認、修理権限、保全 hold の
 * 解除、保存期間の規則の登録と有効化、DSAR の草案の審査と承認、NF01 の二者確認の提出と確認、文書の廃棄の承認が呼ぶ（ENT-AUTH-F1 裁定9）。
 * 機能の開放は呼ばない（裁定9）。本番初回の bootstrap の間の操作は数えない（全ての管理者を作る手順そのもののため。完了の後の再開は
 * 数える）。</p>
 */
@Component
@RequiredArgsConstructor
public class SensitiveActorPolicy {

    public static final Duration COOLING = Duration.ofHours(24);

    private final AccountSecurityEventMapper eventMapper;
    private final OidcSecurityProperties oidcProperties;
    private final Clock clock;

    /**
     * @param actor  確認に関わる人（必ず居る人）
     * @param others 関わる他の人（まだ居なければ null でよい）
     * @throws BusinessException 403 冷却の間の人が居る（照会できない時は例外のまま＝拒否）
     */
    public void requireSettled(Long actor, Long... others) {
        requireOne(actor);
        for (Long other : others) {
            if (other != null) {
                requireOne(other);
            }
        }
    }

    private void requireOne(Long actorId) {
        String tenantId = StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
        if (actorId == null || eventMapper.countChangesByOthers(tenantId, actorId, LocalDateTime.now(clock).minus(COOLING),
                AccountSecurityEventType.coolingTypes()) > 0) {
            throw BusinessException.of(403, "error.sensitiveActor.cooling");
        }
    }
}
