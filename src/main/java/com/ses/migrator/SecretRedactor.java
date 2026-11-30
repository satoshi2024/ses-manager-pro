package com.ses.migrator;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 出力から秘密の値を消す最後の守り。migrator は秘密を出力へ書かないが、driver・Flyway・JVM が書く行も同じ出力を通るため、全ての行で
 * 登録した値とその符号化の形、BCrypt の hash の形を {@value #MASK} に替える。
 */
final class SecretRedactor {

    static final String MASK = "***";

    /** 値を秘密として扱う環境変数の名前（長さによらず消す）。 */
    static final Set<String> SECRET_NAMES = Set.of(MigratorEnvironment.PASSWORD, MigratorEnvironment.ADMIN_HASH,
            MigratorEnvironment.ADMIN_PASSWORD, MigratorEnvironment.APP_PASSWORD, MigratorEnvironment.MASTER_PASSWORD,
            MigratorEnvironment.MIGRATOR_PASSWORD);

    /** 名前から秘密と見なす他の環境変数。短い値まで消すと log が読めなくなるため、{@value #MIN_GENERIC_LENGTH} 文字以上だけ。 */
    private static final Pattern SECRET_LIKE =
            Pattern.compile(".*(PASSWORD|PASSWD|SECRET|TOKEN|PRIVATE_KEY|API_KEY|_HASH).*");
    private static final int MIN_GENERIC_LENGTH = 8;

    /** BCrypt の hash（途中で切れた形を含む）。 */
    private static final Pattern BCRYPT = Pattern.compile("\\$2[abxy]\\$\\d{2}\\$[./A-Za-z0-9]*");

    private volatile List<String> variants = List.of();

    static SecretRedactor of(Map<String, String> environment) {
        SecretRedactor redactor = new SecretRedactor();
        environment.forEach((name, value) -> {
            String upper = name.toUpperCase(Locale.ROOT);
            boolean known = SECRET_NAMES.contains(upper);
            boolean secretLike = SECRET_LIKE.matcher(upper).matches() && value != null
                    && value.length() >= MIN_GENERIC_LENGTH;
            if (known || secretLike) {
                redactor.register(value);
            }
        });
        return redactor;
    }

    /** 値と、その符号化の形を登録する。 */
    synchronized void register(String secret) {
        if (secret == null || secret.isBlank()) {
            return;
        }
        Set<String> forms = new LinkedHashSet<>(variants);
        addForms(forms, secret);
        addForms(forms, secret.strip());
        forms.remove("");
        List<String> ordered = new ArrayList<>(forms);
        // 長い形を先に替える（短い形が長い形の一部のとき、残りが読めるのを防ぐ）
        ordered.sort(Comparator.comparingInt(String::length).reversed());
        variants = List.copyOf(ordered);
    }

    private static void addForms(Set<String> forms, String secret) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        forms.add(secret);
        // JSON と SQL の文字列の中の形
        String json = secret.replace("\\", "\\\\").replace("\"", "\\\"");
        forms.add(json);
        forms.add(json.replace("/", "\\/"));
        forms.add(secret.replace("'", "''"));
        forms.add(secret.replace("\\", "\\\\").replace("'", "\\'"));
        String url = URLEncoder.encode(secret, StandardCharsets.UTF_8);
        forms.add(url);
        forms.add(url.replace("+", "%20"));
        forms.add(Base64.getEncoder().encodeToString(bytes));
        forms.add(Base64.getEncoder().withoutPadding().encodeToString(bytes));
        forms.add(Base64.getUrlEncoder().encodeToString(bytes));
        forms.add(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
        forms.add(HexFormat.of().formatHex(bytes));
        forms.add(HexFormat.of().withUpperCase().formatHex(bytes));
    }

    String redact(String text) {
        String result = text;
        for (String variant : variants) {
            result = result.replace(variant, MASK);
        }
        return BCRYPT.matcher(result).replaceAll(MASK);
    }
}
