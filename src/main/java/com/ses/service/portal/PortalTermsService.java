package com.ses.service.portal;

import com.ses.dto.portal.PortalTermsAdminDto;
import com.ses.entity.PortalTermsVersion;

import java.util.List;

/**
 * ポータル利用規約の版と本文（#1204）。
 * 現行版の指針は m_system_config の portal.terms.current-version、
 * 本文は t_portal_terms_version の当該版の行が正（append-only）。
 * 行が無い旧版はプログラム既定の本文（messages の portal.terms.body.*）で表示し、
 * 同意記録の本文hashは既定本文（日本語）のhashで残す。
 */
public interface PortalTermsService {

    /** 現行の版（system config）。 */
    String currentVersion();

    /** 現行版の本文。t_portal_terms_version に行が無い旧版はnull（画面は既定本文を表示）。 */
    String currentBody();

    /** 本文未登録の版で編集・同意hashの起点にする既定本文（日本語）。 */
    String defaultBody();

    /** 現行本文のSHA-256 hash（同意記録用。未登録の版は既定本文のhash）。 */
    String currentBodyHash();

    /** 管理画面向け: 現行版・本文・既定本文・発行履歴。 */
    PortalTermsAdminDto adminView();

    /** 発行履歴（新しい順）。 */
    List<PortalTermsVersion> history();

    /**
     * 本文を編集して新しい版として発行する。現行より新しい版番号・本文必須で、
     * 現行本文と同一の本文は再同意だけを強制するため拒否する。
     * 発行後は未同意userへ再同意が要求される（従来どおり）。
     */
    PortalTermsVersion publish(String version, String body, Long publishedBy);
}
