package com.ses.service.impl;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1543: 文書台帳のH2 schemaを流し直すテストが、他のschemaの足した文書種別を消したまま
 * 共有H2へ残さないこと。残すと、後続テストの文書登録が実行順で error.document.invalidType になる。
 */
class DocumentTypeReseedH2ScriptTest {

    private static final Path SQL_DIR = Path.of("src/test/resources/sql");
    private static final String ARCHIVE = "schema-document-archive-h2.sql";
    private static final String RESEED = "document-type-reseed-h2.sql";
    /** 既定の transactionMode ではテストのrollbackで補充が消えるため、ISOLATED まで確かめる。 */
    private static final Pattern RESEED_COMMITTED = Pattern.compile(
            "@Sql\\(scripts = \"/sql/" + Pattern.quote(RESEED) + "\",\\s*config = @SqlConfig\\("
                    + "transactionMode = SqlConfig\\.TransactionMode\\.ISOLATED\\)\\)");
    private static final Pattern INSERT = Pattern.compile(
            "INSERT\\s+(?:IGNORE\\s+)?INTO\\s+m_document_type\\b[^;]*;", Pattern.CASE_INSENSITIVE);
    private static final Pattern CODE = Pattern.compile(
            "'([A-Z_]+)',\\s*'[^']+',\\s*'(?:INTERNAL|INCOMING|OUTGOING)'");

    @Test
    void 流し直しと補充のscriptで全schemaの文書種別がそろう() throws IOException {
        Set<String> all = new TreeSet<>();
        for (Path file : files(SQL_DIR, ".sql")) {
            all.addAll(codes(file));
        }
        Set<String> restored = new TreeSet<>(codes(SQL_DIR.resolve(ARCHIVE)));
        restored.addAll(codes(SQL_DIR.resolve(RESEED)));

        assertTrue(all.contains("HEALTH_POLICY"), "種別を読み取れていること");
        assertEquals(all, restored, RESEED + " に足りない種別がある");
    }

    @Test
    void 文書台帳schemaを流し直すテストは補充のscriptも流す() throws IOException {
        for (Path file : files(Path.of("src/test/java"), ".java")) {
            String source = Files.readString(file);
            if (source.contains("@Sql") && source.contains("\"/sql/" + ARCHIVE + "\"")) {
                assertTrue(RESEED_COMMITTED.matcher(source).find(),
                        file + " は " + RESEED + " も TransactionMode.ISOLATED で流すこと");
            }
        }
    }

    private static Set<String> codes(Path file) throws IOException {
        Set<String> codes = new TreeSet<>();
        Matcher insert = INSERT.matcher(Files.readString(file));
        while (insert.find()) {
            Matcher code = CODE.matcher(insert.group());
            while (code.find()) {
                codes.add(code.group(1));
            }
        }
        return codes;
    }

    private static List<Path> files(Path root, String suffix) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(path -> path.toString().endsWith(suffix)).toList();
        }
    }
}
