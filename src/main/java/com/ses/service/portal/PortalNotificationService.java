package com.ses.service.portal;

/**
 * portal向け通知（R4.1: 文書公開・検収・差戻し・支払状態・BP注文書発行をemail通知）。
 * 宛先はportal組織のACTIVE user全員（通知設定ONのみ）。
 * 同日でも対象が違えば送り、差戻しの出し直しも送る（#1203。呼出元は状態遷移ごとに1回呼ぶこと）。
 */
public interface PortalNotificationService {

    /**
     * 顧客組織（customer_id）へ通知する。
     */
    void notifyCustomerOrganization(Long customerId, String type, String subjectKey, String bodyKey,
                                    Object[] args, String relativeLink);

    /**
     * BP組織（bp_company_id）へ通知する。
     */
    void notifyBpOrganization(Long bpCompanyId, String type, String subjectKey, String bodyKey,
                              Object[] args, String relativeLink);
}
