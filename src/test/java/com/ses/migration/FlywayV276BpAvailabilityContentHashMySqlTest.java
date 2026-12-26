package com.ses.migration;

import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import db.migration.V74_3__crm_lead_search_key_nfkc;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V276（#1447）: 既存の貼付行への content_hash 回填を実MySQLで検証する。
 * 空白の多い本文（空白80個を含む行が100行／空白800個が1か所）があると、
 * 末尾空白を除く式が本文途中の空白の並びでも開始位置を1文字ずつずらして
 * 試し、regexp_time_limit 超過（ERROR 3699）で migration が失敗していた
 * （第5回レビュー高1）。末尾側の式に否定の後読みを付けた形で、回填が
 * 成功し、hash がアプリ側（改行コード統一＋String.strip()）と一致すること。
 * 空のDBに流すだけの migration テストでは見つからないため、V275 の時点で
 * 本文を入れてから V276 を流す。
 * <p>
 * 後読みだけでは空白の並びの数が多い長文（空白80個を含む行が1000行）を
 * 防げず、同じく ERROR 3699 になっていた（第6回レビュー低1）。20000文字を
 * 超える貼付行は回填されず content_hash が NULL のまま残り、その行だけ
 * 重複の検知から外れる形で、適用自体は成功すること。ちょうど20000文字の
 * 行は回填され、20001文字の行は回填されないこともあわせて確かめる。
 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class FlywayV276BpAvailabilityContentHashMySqlTest {

    @Container
    @SuppressWarnings("resource") // ライフサイクルは Testcontainers Extension が管理する。
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v276")
            .withUsername("root")
            .withPassword("ses");

    @Test
    void 空白の多い既存貼付行があってもV276の回填が成功しhashがJavaと一致する() throws Exception {
        flyway().target("275").load().migrate();

        // 空白800個が本文途中に1か所＋前後に全角空白・タブ・改行（CRLF含む）。
        String longRunBody = "　\t A.Z Java\r\n" + " ".repeat(800) + "70万円 \t\n　";
        String longRunNormalized = "A.Z Java\n" + " ".repeat(800) + "70万円";
        // U+00A0 は strip() の対象外なので前後とも残る。
        String nbspBody = "\u00A0\u00A0A.Z\u00A0\u00A0";
        // 空白80個を含む行が1000行（第6回レビュー低1で ERROR 3699 になった形）。
        // 20000文字を超えるため回填されず、content_hash は NULL のまま残る。
        String longBody = ("要員 Java" + " ".repeat(80) + "60万円\n").repeat(1000);
        assertTrue(longBody.length() > 20000, "長文ケースは20000文字超であること");
        // ちょうど20000文字は回填対象、20001文字は対象外（境界の確認）。
        // 前後に空白が無いので正規化後も本文そのまま。
        String boundaryPrefix = "A.Z Java" + " ".repeat(80) + "70万円";
        String boundaryBody = boundaryPrefix + "あ".repeat(20000 - boundaryPrefix.length());
        assertEquals(20000, boundaryBody.length());
        String overBoundaryBody = boundaryBody + "あ";
        assertEquals(20001, overBoundaryBody.length());
        long longRunId;
        long nbspId;
        long blankId;
        long fileId;
        long longId;
        long boundaryId;
        long overBoundaryId;
        try (Connection connection = MYSQL.createConnection("")) {
            longRunId = insert(connection, "PASTE", longRunBody);
            nbspId = insert(connection, "PASTE", nbspBody);
            blankId = insert(connection, "PASTE", " \t\n　");
            fileId = insert(connection, "eml", "A.Z Java" + " ".repeat(800) + "70万円");
            longId = insert(connection, "PASTE", longBody);
            boundaryId = insert(connection, "PASTE", boundaryBody);
            overBoundaryId = insert(connection, "PASTE", overBoundaryBody);
            // 空白80個を含む行が100行（レビューで ERROR 3699 になった形）。
            for (int i = 0; i < 100; i++) {
                insert(connection, "PASTE", "要員" + i + " Java" + " ".repeat(80) + "60万円");
            }
        }

        flyway().target("276").load().migrate();

        try (Connection connection = MYSQL.createConnection("");
             Statement statement = connection.createStatement()) {
            assertEquals(pasteContentHash(longRunNormalized), contentHash(statement, longRunId));
            assertEquals(pasteContentHash(nbspBody), contentHash(statement, nbspId));
            // 空白だけの貼付行とファイル取込行は回填しない。
            assertNull(contentHash(statement, blankId));
            assertNull(contentHash(statement, fileId));
            // 20000文字を超える貼付行は、ERROR 3699 にならず適用が成功した上で
            // 回填されず NULL のまま残る（その行だけ重複の検知から外れる）。
            assertNull(contentHash(statement, longId));
            assertNull(contentHash(statement, overBoundaryId));
            // ちょうど20000文字の行は通常どおり回填される。
            assertEquals(pasteContentHash(boundaryBody), contentHash(statement, boundaryId));
            // 空白80個×100行の全てに、Java側と同じhashが入っている。
            for (int i = 0; i < 100; i++) {
                String expected = pasteContentHash("要員" + i + " Java" + " ".repeat(80) + "60万円");
                try (ResultSet rs = statement.executeQuery(
                        "SELECT COUNT(*) FROM t_bp_availability_ingestion"
                                + " WHERE content_hash = '" + expected + "'")) {
                    assertTrue(rs.next());
                    assertEquals(1, rs.getLong(1), "要員" + i + " の回填hash");
                }
            }
        }
    }

    private static long insert(Connection connection, String fileExt, String extractedText)
            throws Exception {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO t_bp_availability_ingestion (file_ext, status, extracted_text, deleted_flag)"
                        + " VALUES (?, '要確認', ?, 0)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, fileExt);
            ps.setString(2, extractedText);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                assertTrue(keys.next());
                return keys.getLong(1);
            }
        }
    }

    private static String contentHash(Statement statement, long id) throws Exception {
        try (ResultSet rs = statement.executeQuery(
                "SELECT content_hash FROM t_bp_availability_ingestion WHERE id = " + id)) {
            assertTrue(rs.next(), "id=" + id);
            return rs.getString(1);
        }
    }

    /** アプリ側 BpAvailabilityIngestionServiceImpl.pasteContentHash と同じ計算。 */
    private static String pasteContentHash(String normalizedText) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(("PASTE\n" + normalizedText).getBytes(StandardCharsets.UTF_8)));
    }

    private static FluentConfiguration flyway() {
        return Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .javaMigrations(new V74_3__crm_lead_search_key_nfkc());
    }
}
