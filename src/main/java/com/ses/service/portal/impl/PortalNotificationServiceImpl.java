package com.ses.service.portal.impl;

import com.ses.entity.PortalOrganization;
import com.ses.entity.PortalUser;
import com.ses.mapper.PortalOrganizationMapper;
import com.ses.mapper.PortalUserMapper;
import com.ses.service.portal.PortalMailService;
import com.ses.service.portal.PortalNotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;

/**
 * portal通知の実装。通知は呼出元の状態遷移ごとに1回送る（#1203）。
 * 以前は同一組織×種別×日で重複を抑止していたが、対象（契約・月・請求書）が
 * 違っても同日の2件目が送られず、差戻しの出し直しも届かなかったため撤廃した。
 * 二重送信の防止は呼出元の状態機械（同じ遷移を2回実行できない）が担う。
 * 通知送信失敗は業務を妨げない。公開host未設定で送信時の503（#1705）になっても
 * 同じくWARNだけ残して送らず、呼出元の業務処理・画面は成功のままにする
 * （招待・管理者の再設定送信のように503で止める入口とは意図的に分ける）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PortalNotificationServiceImpl implements PortalNotificationService {

    private final PortalOrganizationMapper organizationMapper;
    private final PortalUserMapper userMapper;
    private final PortalMailService mailService;
    private final MessageSource messageSource;

    @Override
    public void notifyCustomerOrganization(Long customerId, String type, String subjectKey, String bodyKey,
                                           Object[] args, String relativeLink) {
        PortalOrganization org = organizationMapper.selectByCustomerId(customerId);
        if (org == null) {
            return;
        }
        notifyOrg(org, type, subjectKey, bodyKey, args, relativeLink);
    }

    @Override
    public void notifyBpOrganization(Long bpCompanyId, String type, String subjectKey, String bodyKey,
                                     Object[] args, String relativeLink) {
        PortalOrganization org = organizationMapper.selectByBpCompanyId(bpCompanyId);
        if (org == null) {
            return;
        }
        notifyOrg(org, type, subjectKey, bodyKey, args, relativeLink);
    }

    private void notifyOrg(PortalOrganization org, String type, String subjectKey, String bodyKey,
                           Object[] args, String relativeLink) {
        List<PortalUser> users = userMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<PortalUser>()
                        .eq(PortalUser::getPortalOrgId, org.getId())
                        .eq(PortalUser::getStatus, "ACTIVE")
                        .ne(PortalUser::getNotifyEmail, 0));
        String subject = messageSource.getMessage(subjectKey, args, Locale.JAPANESE);
        String body = messageSource.getMessage(bodyKey, args, Locale.JAPANESE);
        for (PortalUser user : users) {
            try {
                mailService.sendNotification(user.getEmail(), subject, body, relativeLink);
            } catch (RuntimeException e) {
                log.warn("portal通知メール送信に失敗しました: to={} type={} errorType={}",
                        com.ses.common.util.LogRedaction.maskEmail(user.getEmail()), type,
                        com.ses.common.util.LogRedaction.exceptionType(e));
            }
        }
    }
}
