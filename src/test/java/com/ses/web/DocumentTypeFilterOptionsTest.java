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
 *
 * <p>例外は {@link #台帳に出さない種別} だけ。健康の文書（V272・#1260）は文書台帳の
 * 一覧・検索・CSVには出さず、健康APIだけが開く仕様のため、絞り込みの選択肢にも出さない。
 * {@code DocumentServiceImpl#applyDataScopeFilter} が管理者を含め無条件に母集団から外し、
 * 台帳の詳細・downloadも403にする。ここへ種別を足す時は、その除外が実装にあることも確かめること。</p>
 */
class DocumentTypeFilterOptionsTest {

    /** 台帳に出さない種別（健康の文書。理由はクラスの説明を参照）。選択肢へ足してはいけない。 */
    private static final Set<String> 台帳に出さない種別 = Set.of(
            "HEALTH_POLICY", "HEALTH_CHECKUP_RECORD", "HEALTH_DOCTOR_REPORT",
            "HEALTH_STRESS_GROUP", "HEALTH_STRESS_RULE");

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
        Set<String> masterCodes = masterDocumentTypeCodes();
        assertTrue(masterCodes.containsAll(台帳に出さない種別),
                "除外する健康の種別が m_document_type に実在すること（除外が空振りしていない）");
        assertTrue(optionCodes.stream().noneMatch(台帳に出さない種別::contains),
                "健康の文書種別が台帳の絞り込みの選択肢に出ないこと");
        masterCodes.removeAll(台帳に出さない種別);
        assertEquals(masterCodes, optionCodes,
                "文書種別の選択肢が m_document_type の全種別（台帳に出さない健康の種別を除く）と一致すること");

        // 除外の前提: 台帳の一覧・検索・CSVの母集団（applyDataScopeFilter）が健康の種別を外すこと。
        String documentService = Files.readString(
                Paths.get("src/main/java/com/ses/service/impl/DocumentServiceImpl.java"),
                StandardCharsets.UTF_8);
        int scopeFilter = documentService.indexOf("public void applyDataScopeFilter");
        assertTrue(scopeFilter >= 0, "applyDataScopeFilter が実在すること");
        String scopeFilterBody = documentService.substring(scopeFilter,
                Math.min(documentService.length(), scopeFilter + 2000));
        assertTrue(scopeFilterBody.contains("wrapper.notIn(Document::getDocumentType"),
                "applyDataScopeFilter が文書種別で母集団から外すこと");
        for (String excluded : 台帳に出さない種別) {
            assertTrue(scopeFilterBody.contains("\"" + excluded + "\""),
                    "applyDataScopeFilter が " + excluded + " を台帳の母集団から外すこと");
        }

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
