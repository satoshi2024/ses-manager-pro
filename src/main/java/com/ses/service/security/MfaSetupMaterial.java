package com.ses.service.security;

/**
 * 登録の途中の secret（まだどこにも保存していない）。{@link #toString()} に secret・URI・暗号文を出さない。
 *
 * @param secret     手入力の key
 * @param otpauthUri QR にする URI
 * @param encrypted  保存する暗号文（登録の途中の用途に束縛）
 * @param keyVersion 暗号の鍵の版
 */
public record MfaSetupMaterial(String secret, String otpauthUri, String encrypted, String keyVersion) {

    @Override
    public String toString() {
        return "MfaSetupMaterial[keyVersion=" + keyVersion + "]";
    }
}
