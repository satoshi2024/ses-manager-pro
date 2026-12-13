package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #311: 法定文書台帳の文書種別絞り込みが m_document_type の全種別を選べることの回帰テスト。
 * 種別マスタへ新しい種別を追加したときは、画面の選択肢と4言語の表示名も追加すること。
 */
class DocumentTypeFilterOptionsTest {

    /** migration の m_document_type seed 行（code, name, direction の並び）から種別コードを抽出する。 */
    private static Set<String> masterDocumentTypeCodes() throws Exception {
        Pattern seed = Pattern.compile(
                "(?:\\('|SELECT ')([A-Z_]+)',\\s*'[^']*',\\s*'(?:OUTGOING|INCOMING|INTERNAL)'");
        Set<String> codes = new TreeSet<>();
        try (Stream<Path> files = Files.list(Paths.get("src/main/resources/db/migration"))) {
            for (Path file : files.filter(f -> f.getFileName().toString().endsWith(".sql")).toList()) {
                Matcher m = seed.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (m.find()) {
                    codes.add(m.group(1));
                }
            }
        }
        return codes;
    }

    @Test
    void 文書種別絞り込みはマスタ全種別を選べる() throws Exception {
        String html = Files.readString(
                Paths.get("src/main/resources/templates/document/list.html"), StandardCharsets.UTF_8);
        Matcher options = Pattern.compile("<option value=\"([A-Z_]+)\" th:text=\"#\\{(document\\.type\\.[A-Za-z]+)\\}\"")
                .matcher(html);
        Set<String> optionCodes = new TreeSet<>();
        Set<String> messageKeys = new TreeSet<>();
        while (options.find()) {
            optionCodes.add(options.group(1));
            messageKeys.add(options.group(2));
        }
        assertEquals(masterDocumentTypeCodes(), optionCodes,
                "文書種別の選択肢が m_document_type の全種別と一致すること");

        // 表示名は4言語すべてに定義されていること
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            String properties = Files.readString(
                    Paths.get("src/main/resources", bundle), StandardCharsets.UTF_8);
            for (String key : messageKeys) {
                assertTrue(properties.contains("\n" + key + "=") || properties.startsWith(key + "="),
                        bundle + " に " + key + " が定義されていること");
            }
        }
    }
}
