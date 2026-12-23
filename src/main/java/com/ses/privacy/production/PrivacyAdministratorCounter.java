package com.ses.privacy.production;

import com.ses.config.AdministratorConditionCheck;

/**
 * 個人情報の機能を使える有効な管理者（privacy-admin・role-admin。#1017）の人数を、個人情報の機能の開閉に関わらず数える。
 *
 * <p>実装は機能の開放の条件・起動時検査と同じ部品（{@code PrivacyProductionConfigurationValidator}。本番だけ）で、数え方の写しを
 * 作らない。権限グループの割当の画面が「あと何人要るか」を出すために使う。</p>
 */
public interface PrivacyAdministratorCounter {

    /**
     * 今の人数と、要る人数。照会に失敗したら {@code verifiable=false}、シングルサインオンの接続が未登録で数えられない時は
     * {@code evaluated=false}（0 名ではない）。DB へは書かない。
     */
    AdministratorConditionCheck currentPrivacyAdministrators();
}
