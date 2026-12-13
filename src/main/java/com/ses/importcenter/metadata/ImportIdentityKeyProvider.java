package com.ses.importcenter.metadata;

import java.util.List;

/** source identity用途別の鍵versionと鍵bytesを解決する境界。鍵欠落時にfallbackしない。 */
public interface ImportIdentityKeyProvider {
    String currentLookupKeyVersion();

    byte[] lookupKey(String keyVersion);

    String currentEncryptionKeyVersion();

    byte[] encryptionKey(String keyVersion);

    /**
     * 現在の版の鍵が使えるか（NF-06の開放の条件と起動時の確認用。#381）。
     * 返り値は固定の不足コードだけ（例: {@code lookupKey.missing}）で、鍵の値・版の値は含めない。
     * 空なら使える。既定は「使える」で、test用の差し替えはそのまま使える扱いになる。
     */
    default List<String> configurationProblems() {
        return List.of();
    }
}
