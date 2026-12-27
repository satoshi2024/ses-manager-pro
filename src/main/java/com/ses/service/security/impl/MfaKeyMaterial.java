package com.ses.service.security.impl;

import com.ses.config.MfaSecurityProperties;
import org.springframework.util.StringUtils;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * MFA の鍵（{@code MFA_ENCRYPTION_KEY} と keyring）で行う暗号と hash（ENT-AUTH-D B2・B3）。
 *
 * <ul>
 *   <li>TOTP の secret は AES-256-GCM。新しい形式 {@code a1:<鍵の版>:<IV>:<暗号文>} は、tenant・本人・用途・鍵の版を AAD に束縛し、
 *       別の利用者・別の用途（登録の途中と本番）の値に置き換えられた行を復号できない。</li>
 *   <li>旧い形式 {@code <鍵の版>:<IV>:<暗号文>}（AAD なし）は読める。検証に成功した時に新しい形式へ書き直す
 *       （{@link MfaServiceImpl}。登録の途中の値には旧い形式を認めない）。{@code legacy-formats-readable=false}（prod の既定）では読まない
 *       （ENT-AUTH-E B12）。</li>
 *   <li>回復コードの hash は、同じ鍵から導出した別の鍵による HMAC（新しい必須の設定を増やさない）。</li>
 * </ul>
 * 設定値・secret・code を log と例外の文言に出さない。
 */
final class MfaKeyMaterial {

    /** secret の用途（AAD に入る）。 */
    enum Purpose {
        ACTIVE("totp-active"), PENDING("totp-pending");

        private final String label;

        Purpose(String label) {
            this.label = label;
        }
    }

    /** 暗号文と、使った鍵の版。 */
    record Encrypted(String value, String keyVersion) {
    }

    static final String BOUND_FORMAT = "a1";
    static final String RECOVERY_CODE_ALGORITHM = "HMAC-SHA256";

    private static final String AES_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_TAG_BITS = 128;
    private static final String DEFAULT_KEY_VERSION = "v1";
    private static final String TOTP_KEY_LABEL = "ses-manager-pro:mfa:totp-aes-gcm:a1";
    private static final String RECOVERY_KEY_LABEL = "ses-manager-pro:mfa:recovery-code-hmac:1";
    private static final String DEVICE_KEY_LABEL = "ses-manager-pro:account:device-cookie-hmac:1";
    private static final String DEVICE_FORMAT_2_KEY_LABEL = "ses-manager-pro:account:device-cookie-hmac:2";
    private static final String ACTIVATION_KEY_LABEL = "ses-manager-pro:account:activation-code-hmac:1";

    private final MfaSecurityProperties properties;
    private final SecureRandom secureRandom = new SecureRandom();

    MfaKeyMaterial(MfaSecurityProperties properties) {
        this.properties = properties;
    }

    String currentKeyVersion() {
        return StringUtils.hasText(properties.getCurrentKeyVersion()) ? properties.getCurrentKeyVersion()
                : DEFAULT_KEY_VERSION;
    }

    Encrypted encrypt(String secret, String tenantId, Long userId, Purpose purpose) {
        try {
            String keyVersion = currentKeyVersion();
            byte[] iv = new byte[12];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(AES_TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(derive(keyVersion, TOTP_KEY_LABEL), "AES"),
                    new GCMParameterSpec(GCM_TAG_BITS, iv));
            cipher.updateAAD(associatedData(tenantId, userId, purpose, keyVersion));
            byte[] encrypted = cipher.doFinal(secret.getBytes(StandardCharsets.UTF_8));
            Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
            return new Encrypted(BOUND_FORMAT + ":" + keyVersion + ":" + encoder.encodeToString(iv) + ":"
                    + encoder.encodeToString(encrypted), keyVersion);
        } catch (Exception e) {
            throw new IllegalStateException("MFA secretの暗号化に失敗しました", e);
        }
    }

    String decrypt(String value, String tenantId, Long userId, Purpose purpose) {
        try {
            String[] parts = value.split(":", -1);
            if (parts.length == 4 && BOUND_FORMAT.equals(parts[0])) {
                Cipher cipher = Cipher.getInstance(AES_TRANSFORMATION);
                cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(derive(parts[1], TOTP_KEY_LABEL), "AES"),
                        new GCMParameterSpec(GCM_TAG_BITS, Base64.getUrlDecoder().decode(parts[2])));
                cipher.updateAAD(associatedData(tenantId, userId, purpose, parts[1]));
                return new String(cipher.doFinal(Base64.getUrlDecoder().decode(parts[3])), StandardCharsets.UTF_8);
            }
            if (parts.length == 3 && purpose == Purpose.ACTIVE && properties.isLegacyFormatsReadable()) {
                Cipher cipher = Cipher.getInstance(AES_TRANSFORMATION);
                cipher.init(Cipher.DECRYPT_MODE, legacyKey(parts[0]),
                        new GCMParameterSpec(GCM_TAG_BITS, Base64.getUrlDecoder().decode(parts[1])));
                return new String(cipher.doFinal(Base64.getUrlDecoder().decode(parts[2])), StandardCharsets.UTF_8);
            }
            throw new IllegalArgumentException("MFA secretの形式が不正です");
        } catch (Exception e) {
            throw new IllegalStateException("MFA secretの復号に失敗しました", e);
        }
    }

    /** 旧い形式、または今の鍵の版でない暗号文か（検証に成功した時に書き直す）。 */
    boolean needsRewrite(String value) {
        String[] parts = value.split(":", -1);
        return parts.length != 4 || !BOUND_FORMAT.equals(parts[0]) || !currentKeyVersion().equals(parts[1]);
    }

    /** 回復コードの hash（小文字の hex）。tenant と本人を入れ、別の利用者の行へ移した hash を一致させない。 */
    String recoveryCodeHash(String keyVersion, String tenantId, Long userId, String normalizedCode) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) {
                out.writeUTF(tenantId);
                out.writeLong(userId);
                out.writeUTF(normalizedCode);
            }
            return HexFormat.of().formatHex(hmac(derive(keyVersion, RECOVERY_KEY_LABEL), bytes.toByteArray()));
        } catch (IOException e) {
            throw new IllegalStateException("回復コードのhashを計算できません", e);
        }
    }

    /** 設定コードの hash（小文字の hex）。コードは 160 bit の乱数で、本人を入れなくても取り違えない（行を hash で探す）。 */
    String activationCodeHash(String keyVersion, String tenantId, String normalizedCode) {
        return HexFormat.of().formatHex(hmac(derive(keyVersion, ACTIVATION_KEY_LABEL),
                (tenantId + "\n" + normalizedCode).getBytes(StandardCharsets.UTF_8)));
    }

    /** 前の形式（{@code d1}）の端末の cookie の署名（tenant と鍵の版を入れる。形式の版は入っていない）。 */
    byte[] deviceCookieMac(String keyVersion, String tenantId, byte[] payload) {
        return hmac(derive(keyVersion, DEVICE_KEY_LABEL), join(tenantId + "\n" + keyVersion + "\n", payload));
    }

    /** 今の形式の端末の cookie の署名（形式の版も入れ、鍵も分ける。前の形式の署名を付け替えて使えない。#1527）。 */
    byte[] deviceCookieMac(String format, String keyVersion, String tenantId, byte[] payload) {
        return hmac(derive(keyVersion, DEVICE_FORMAT_2_KEY_LABEL),
                join(format + "\n" + tenantId + "\n" + keyVersion + "\n", payload));
    }

    private static byte[] join(String prefix, byte[] payload) {
        byte[] head = prefix.getBytes(StandardCharsets.UTF_8);
        byte[] message = java.util.Arrays.copyOf(head, head.length + payload.length);
        System.arraycopy(payload, 0, message, head.length, payload.length);
        return message;
    }

    /** 設定されている鍵の版（今の版が先頭）。 */
    List<String> keyVersions() {
        LinkedHashSet<String> versions = new LinkedHashSet<>();
        versions.add(currentKeyVersion());
        versions.add(DEFAULT_KEY_VERSION);
        if (properties.getKeyring() != null) {
            versions.addAll(properties.getKeyring().keySet());
        }
        return versions.stream().filter(this::hasKey).toList();
    }

    /** 鍵の版の設定があるか（外された版の hash は照合しない）。 */
    boolean hasKey(String keyVersion) {
        return StringUtils.hasText(configured(keyVersion));
    }

    private static byte[] associatedData(String tenantId, Long userId, Purpose purpose, String keyVersion)
            throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeUTF(BOUND_FORMAT);
            out.writeUTF(tenantId);
            out.writeLong(userId);
            out.writeUTF(purpose.label);
            out.writeUTF(keyVersion);
        }
        return bytes.toByteArray();
    }

    private byte[] derive(String keyVersion, String label) {
        return hmac(requireConfigured(keyVersion).getBytes(StandardCharsets.UTF_8), label.getBytes(StandardCharsets.UTF_8));
    }

    private SecretKeySpec legacyKey(String keyVersion) {
        try {
            return new SecretKeySpec(MessageDigest.getInstance("SHA-256")
                    .digest(requireConfigured(keyVersion).getBytes(StandardCharsets.UTF_8)), "AES");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256が利用できません", e);
        }
    }

    private String requireConfigured(String keyVersion) {
        String configured = configured(keyVersion);
        if (!StringUtils.hasText(configured)) {
            throw new IllegalArgumentException("MFA secretのkey versionが設定されていません");
        }
        return configured;
    }

    private String configured(String keyVersion) {
        if (!StringUtils.hasText(keyVersion)) {
            return null;
        }
        String configured = properties.getKeyring() == null ? null : properties.getKeyring().get(keyVersion);
        return !StringUtils.hasText(configured) && DEFAULT_KEY_VERSION.equals(keyVersion) ? properties.getEncryptionKey()
                : configured;
    }

    private static byte[] hmac(byte[] key, byte[] message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(message);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256が利用できません", e);
        }
    }
}
