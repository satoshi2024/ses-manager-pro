package com.ses.migrator;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.PasswordPolicyValidator;
import com.ses.config.ProductionAdminInitialPasswordFlywayCallback;
import org.flywaydb.core.api.FlywayException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 初期管理者の password。BCrypt の hash（環境変数 {@link MigratorEnvironment#ADMIN_HASH}）か、平文（Secrets Manager から渡す
 * {@link MigratorEnvironment#ADMIN_PASSWORD}。process の中で BCrypt にする）の、どちらか一方だけを受け付ける。両方・使えない値は
 * {@link MigratorExit#PASSWORD_REJECTED}。値・長さを message に出さない。
 *
 * <p>{@code upgrade} では、どちらも無くてよい（初回の login で変えた後の secret を残し続けなくてよい）。その時は、初期管理者の設定が
 * 既に一度適用され、今の password が初期の状態でないことを DB で確かめ、使い捨ての乱数の hash を渡す。初期の状態でなければ
 * {@code R__update_admin_password_bcrypt.sql} は何も変えない。確かめられない時は拒む。</p>
 */
final class AdminInitialPassword {

    static final int MIN_LENGTH = 12;
    /** BCrypt が使う長さの上限。超えた部分は無視され、別の password でも一致してしまう。 */
    static final int MAX_BYTES = 72;

    /** 初期管理者の設定の変更（成功の記録があることを確かめる）。 */
    static final String SCRIPT = "R__update_admin_password_bcrypt.sql";
    /** {@link #SCRIPT} が書き換える条件（初期の状態）と同じ条件。一致は試験が確かめる。 */
    static final String INITIAL_STATE_SQL = "SELECT COUNT(*) FROM sys_user WHERE username = 'admin' AND (password IS NULL"
            + " OR password = 'admin123'"
            + " OR password = '$2a$10$b4R.5YvbxFPJ5C39IEFE/ua.G9F82I11lOAyGGNBvWJuLSVFUl41y'"
            + " OR password = '$2a$10$wT1B/7j/c1oY76N.zT1sC.H9a6n8R7E4m5h6i7j8k9l0m1n2o3p4q')";

    /** 含んでいれば拒む、広く知られた語（小文字で比べる）。 */
    private static final List<String> WEAK = List.of("admin123", "password", "passw0rd", "p@ssw0rd", "p@ssword", "changeme",
            "change-me", "change_me", "qwerty", "12345678", "letmein", "welcome1", "initialpassword", "sesmanager", "ses-manager",
            "ses_manager", "administrator");
    private static final int MIN_DISTINCT = 6;

    private final String hash;
    private final String source;

    private AdminInitialPassword(String hash, String source) {
        this.hash = hash;
        this.source = source;
    }

    /** Flyway へ渡す BCrypt の hash。 */
    String hash() {
        return hash;
    }

    /** 渡し方（証拠に出す。値ではない）。 */
    String source() {
        return source;
    }

    /** 環境変数で渡された password（渡されていなければ {@code null}）。 */
    static AdminInitialPassword fromEnvironment(MigratorEnvironment environment, SecretRedactor redactor) throws MigratorException {
        String hash = environment.optional(MigratorEnvironment.ADMIN_HASH);
        String plain = environment.optional(MigratorEnvironment.ADMIN_PASSWORD);
        if (hash != null && plain != null) {
            throw rejected("初期管理者の password は、" + MigratorEnvironment.ADMIN_PASSWORD + "（平文）と "
                    + MigratorEnvironment.ADMIN_HASH + "（hash）のどちらか一方だけを渡します。両方が渡されています");
        }
        if (hash != null) {
            try {
                ProductionAdminInitialPasswordFlywayCallback.validate(hash);
            } catch (FlywayException invalid) {
                // この callback の message は値を含まない
                throw rejected(invalid.getMessage());
            }
            return new AdminInitialPassword(hash, "hash を渡した");
        }
        if (plain == null) {
            return null;
        }
        String problem = problem(plain);
        if (problem != null) {
            throw rejected(MigratorEnvironment.ADMIN_PASSWORD + " は使えません: " + problem + "（値は出力しません）");
        }
        return new AdminInitialPassword(encode(plain, redactor), "平文を渡し、process の中で hash にした");
    }

    /** {@code fresh} で、どちらも渡されていない時。 */
    static MigratorException missing() {
        return rejected("初期管理者の password がありません。" + MigratorEnvironment.ADMIN_PASSWORD + "（平文）か "
                + MigratorEnvironment.ADMIN_HASH + "（hash）のどちらか一方を渡してください");
    }

    /** {@code upgrade} で、どちらも渡されていない時。初期の状態でないと確かめられた時だけ、使い捨ての乱数の hash にする。 */
    static AdminInitialPassword forUpgrade(Connection connection, SecretRedactor redactor) throws MigratorException {
        try {
            long applied = MigratorConnections.count(connection,
                    "SELECT COUNT(*) FROM flyway_schema_history WHERE script = '" + SCRIPT + "' AND success = 1");
            long initial = MigratorConnections.count(connection, INITIAL_STATE_SQL);
            if (applied < 1 || initial != 0) {
                throw rejected("初期管理者の password が初期の状態のままです。" + MigratorEnvironment.ADMIN_PASSWORD + "（平文）か "
                        + MigratorEnvironment.ADMIN_HASH + "（hash）のどちらか一方を渡してください");
            }
        } catch (SQLException failure) {
            throw rejected("初期管理者の状態を確かめられません（" + SafeFailure.describe(failure) + "）");
        }
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        return new AdminInitialPassword(encode(Base64.getUrlEncoder().withoutPadding().encodeToString(random), redactor),
                "渡していない（初期管理者は設定済みで、この更新では変えない）");
    }

    /**
     * 初期管理者の password の列の指紋（SHA-256）。password を渡さない更新の前後で比べ、更新が初期管理者を変えていないことを確かめる。
     * 値も指紋も出力しない。
     */
    static String fingerprint(Connection connection) throws SQLException {
        String stored = MigratorConnections.scalar(connection, "SELECT password FROM sys_user WHERE username = 'admin'");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(String.valueOf(stored).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256");
        }
    }

    /** 使えない理由（使えるなら {@code null}）。 */
    static String problem(String plain) {
        if (plain.length() < MIN_LENGTH) {
            return MIN_LENGTH + " 文字以上にしてください";
        }
        if (plain.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            return MAX_BYTES + " byte 以下にしてください";
        }
        if (!plain.chars().allMatch(character -> character > 0x20 && character < 0x7f)) {
            return "半角の英数字と記号だけにしてください（空白・改行・全角は使えません）";
        }
        try {
            PasswordPolicyValidator.validate(plain);
        } catch (BusinessException policy) {
            return "英字と数字の両方を含めてください";
        }
        String lower = plain.toLowerCase(Locale.ROOT);
        if (WEAK.stream().anyMatch(lower::contains)) {
            return "広く知られた語を含んでいます。無作為に生成した値にしてください";
        }
        if (plain.chars().distinct().count() < MIN_DISTINCT) {
            return "同じ文字の繰返しです。無作為に生成した値にしてください";
        }
        return null;
    }

    private static String encode(String plain, SecretRedactor redactor) {
        String hash = new BCryptPasswordEncoder().encode(plain);
        redactor.register(hash);
        return hash;
    }

    private static MigratorException rejected(String message) {
        return new MigratorException(MigratorExit.PASSWORD_REJECTED, message);
    }
}
