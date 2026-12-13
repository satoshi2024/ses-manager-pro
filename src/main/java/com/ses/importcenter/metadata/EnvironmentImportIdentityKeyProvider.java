package com.ses.importcenter.metadata;

import com.ses.common.exception.BusinessException;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;

/**
 * import identity専用鍵namespace。未設定・不明versionは操作時に503で拒否する（#381。以前は500になっていた）。
 *
 * <p>設定は {@code import-center.identity-crypto.lookup-current-key-version} /
 * {@code lookup.keys.<版>} / {@code encryption-current-key-version} / {@code encryption.keys.<版>}
 * （鍵は32 byteを {@code =} 無しのbase64urlで書く）。prodでは secret store から環境変数
 * {@code IMPORT_IDENTITY_LOOKUP_CURRENT_KEY_VERSION}・{@code IMPORT_IDENTITY_LOOKUP_KEYS_<版>}・
 * {@code IMPORT_IDENTITY_ENCRYPTION_CURRENT_KEY_VERSION}・{@code IMPORT_IDENTITY_ENCRYPTION_KEYS_<版>}
 * （版は大文字化し、英数字以外を {@code _} にしたもの）で注入する（deploy-runbook §1.0）。使えるかどうかは {@link #configurationProblems()} が固定コードだけで返し、
 * NF-06の開放の条件（{@code ImportCenterEnablementConditions}）とprod起動時のlog
 * （{@code ImportIdentityKeyStartupValidator}）が見る。鍵の値・版の値はlog・例外へ出さない。</p>
 */
@Component
public final class EnvironmentImportIdentityKeyProvider implements ImportIdentityKeyProvider {
    static final String UNAVAILABLE_MESSAGE_KEY = "error.import.identityKeyUnavailable";
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    private final Environment environment;

    public EnvironmentImportIdentityKeyProvider(Environment environment) {
        this.environment = environment;
    }

    @Override
    public String currentLookupKeyVersion() {
        return requireVersion("lookup");
    }

    @Override
    public byte[] lookupKey(String keyVersion) {
        return requireKey("lookup", validateVersion(keyVersion));
    }

    @Override
    public String currentEncryptionKeyVersion() {
        return requireVersion("encryption");
    }

    @Override
    public byte[] encryptionKey(String keyVersion) {
        return requireKey("encryption", validateVersion(keyVersion));
    }

    /** 現在の版（照合用・暗号用）の両方の鍵が使えるか。不足は固定コードで全て返す。 */
    @Override
    public List<String> configurationProblems() {
        List<String> problems = new ArrayList<>();
        checkCurrent(problems, "lookup");
        checkCurrent(problems, "encryption");
        return List.copyOf(problems);
    }

    private void checkCurrent(List<String> problems, String kind) {
        String version = versionValue(kind);
        if (version == null || version.isBlank()) {
            problems.add(kind + "Version.missing");
            return;
        }
        if (!VERSION.matcher(version).matches()) {
            problems.add(kind + "Version.invalid");
            return;
        }
        String value = keyValue(kind, version);
        if (value == null || value.isBlank()) {
            problems.add(kind + "Key.missing");
            return;
        }
        if (!decodable(value)) {
            problems.add(kind + "Key.invalid");
        }
    }

    private static boolean decodable(String value) {
        if (value.contains("=") || value.contains(" ") || value.contains("\n") || value.contains("\r")) {
            return false;
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(value);
            boolean ok = decoded.length == 32;
            java.util.Arrays.fill(decoded, (byte) 0);
            return ok;
        } catch (IllegalArgumentException failure) {
            return false;
        }
    }

    private String versionValue(String kind) {
        String value = environment.getProperty(
                "import-center.identity-crypto." + kind + "-current-key-version");
        if (value == null || value.isBlank()) {
            value = environment.getProperty(
                    "IMPORT_IDENTITY_" + kind.toUpperCase(java.util.Locale.ROOT) + "_CURRENT_KEY_VERSION");
        }
        return value;
    }

    private String keyValue(String kind, String version) {
        String value = environment.getProperty(
                "import-center.identity-crypto." + kind + ".keys." + version);
        if (value == null || value.isBlank()) {
            String envVersion = version.toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "_");
            value = environment.getProperty("IMPORT_IDENTITY_"
                    + kind.toUpperCase(java.util.Locale.ROOT) + "_KEYS_" + envVersion);
        }
        return value;
    }

    private String requireVersion(String kind) {
        String value = versionValue(kind);
        if (value == null || !VERSION.matcher(value).matches()) {
            throw BusinessException.of(503, UNAVAILABLE_MESSAGE_KEY);
        }
        return value;
    }

    private byte[] requireKey(String kind, String version) {
        String value = keyValue(kind, version);
        if (value == null || value.isBlank() || !decodable(value)) {
            throw BusinessException.of(503, UNAVAILABLE_MESSAGE_KEY);
        }
        return Base64.getUrlDecoder().decode(value);
    }

    private String validateVersion(String version) {
        if (version == null || !VERSION.matcher(version).matches()) {
            throw BusinessException.of(503, UNAVAILABLE_MESSAGE_KEY);
        }
        return version;
    }
}
