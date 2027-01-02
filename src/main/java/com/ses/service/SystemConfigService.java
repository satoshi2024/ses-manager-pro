package com.ses.service;

import com.ses.entity.SystemConfig;

import java.math.BigDecimal;
import java.util.List;

/**
 * システム設定サービス。型付きアクセサとキャッシュを提供する。
 */
public interface SystemConfigService {

    String getString(String key, String defaultValue);

    int getInt(String key, int defaultValue);

    BigDecimal getDecimal(String key, BigDecimal defaultValue);

    /** 設定を登録・更新し、キャッシュを更新する。認可キー（AuthorizationConfigKeys）は拒否する（updateAllだけが書ける）。 */
    void put(String key, String value, String description);

    /** 全設定を返す。 */
    List<SystemConfig> all();

    /**
     * 画面からの一括更新。マスキング維持・Webhook検証・scope世代更新を含む。
     * 複数キーを1トランザクションで更新する。
     */
    void updateAll(List<SystemConfig> configs);

    /** 設定キーの入力の規則（type・min・max・allowed）。数値・選択以外は null（#1844）。 */
    default java.util.Map<String, Object> inputRule(String key) {
        return null;
    }

    /**
     * 伏せ字項目の値のfingerprint（PR #1702 review 低2）。値そのものを画面へ出さず、
     * 開いた時の値と現在のDB値が同じかだけを比べる。NULLと空文字は同じ「未設定」として扱う。
     * 用途を固定した接頭辞を付けて、他のhashと混同しない。
     */
    static String maskedValueFingerprint(String value) {
        return com.ses.common.util.SecurityHashUtil.sha256(
                "system-config-masked-value:v1:" + (value == null ? "" : value));
    }
}
