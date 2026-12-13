package com.ses.importcenter.metadata;

import com.ses.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** #381: 識別用の鍵が未設定・形式不正でも500にせず、不足を固定コードで示して503で拒否する。 */
class EnvironmentImportIdentityKeyProviderTest {

    private static String key(int seed) {
        byte[] bytes = new byte[32];
        java.util.Arrays.fill(bytes, (byte) seed);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @Test
    void 未設定なら不足コードを全て返し操作は503になる() {
        EnvironmentImportIdentityKeyProvider provider =
                new EnvironmentImportIdentityKeyProvider(new MockEnvironment());
        assertThat(provider.configurationProblems())
                .containsExactly("lookupVersion.missing", "encryptionVersion.missing");
        assertThatThrownBy(provider::currentLookupKeyVersion)
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(503);
                    assertThat(e.getMessageKey()).isEqualTo("error.import.identityKeyUnavailable");
                });
    }

    @Test
    void 版だけあって鍵が無いか形式不正ならその不足を返す() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("import-center.identity-crypto.lookup-current-key-version", "v1")
                .withProperty("import-center.identity-crypto.encryption-current-key-version", "v1")
                .withProperty("import-center.identity-crypto.encryption.keys.v1", "not-a-key");
        EnvironmentImportIdentityKeyProvider provider = new EnvironmentImportIdentityKeyProvider(env);
        assertThat(provider.configurationProblems())
                .containsExactly("lookupKey.missing", "encryptionKey.invalid");
        assertThatThrownBy(() -> provider.lookupKey("v1"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(503));
    }

    @Test
    void 環境変数名でも設定でき使える鍵は不足なしになる() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("IMPORT_IDENTITY_LOOKUP_CURRENT_KEY_VERSION", "v1")
                .withProperty("IMPORT_IDENTITY_LOOKUP_KEYS_V1", key(1))
                .withProperty("IMPORT_IDENTITY_ENCRYPTION_CURRENT_KEY_VERSION", "v2")
                .withProperty("IMPORT_IDENTITY_ENCRYPTION_KEYS_V2", key(2));
        EnvironmentImportIdentityKeyProvider provider = new EnvironmentImportIdentityKeyProvider(env);
        assertThat(provider.configurationProblems()).isEmpty();
        assertThat(provider.currentLookupKeyVersion()).isEqualTo("v1");
        assertThat(provider.lookupKey("v1")).hasSize(32);
        assertThat(provider.encryptionKey("v2")).hasSize(32);
        // 旧版の鍵が無ければ503（鍵の値は例外へ出さない）
        assertThatThrownBy(() -> provider.lookupKey("v9"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(503));
    }
}
