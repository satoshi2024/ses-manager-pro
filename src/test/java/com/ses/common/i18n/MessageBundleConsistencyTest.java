package com.ses.common.i18n;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;

public class MessageBundleConsistencyTest {

    /** 出荷する唯一のバンドル構成。messages.properties 自体が日本語（基底）である。 */
    private static final Set<String> EXPECTED_BUNDLES = new TreeSet<>(List.of(
            "messages.properties", "messages_en.properties",
            "messages_zh_CN.properties", "messages_ko.properties"));

    /**
     * 想定外のバンドルファイルが存在しないことを検証する。
     *
     * <p>他のテストは対象ファイルをハードコードしていたため、リストに無いバンドルは
     * 完全に検査の外に居た。実際 {@code messages_ja.properties} と
     * {@code messages_vi.properties} がそこに紛れ込み、次の不具合を起こしていた。
     *
     * <p><b>messages_ja が基底を上書きしていた問題</b>: Spring の MessageSource は
     * 日本語ロケールに対し {@code messages_ja} → {@code messages} の順で解決するため、
     * {@code messages_ja} に書かれたキーは基底より優先される。一方
     * {@link I18nMessagesLoader} は {@code lang.equals("ja")} のとき locale 別ファイルを
     * 読まない実装なので、JS 側（{@code SES.i18n.t}）には基底の値が渡る。
     * 結果、同じキーがサーバレンダリング（Thymeleaf の {@code #{...}}）と
     * クライアントレンダリングで別の文字列になっていた——案件一覧では
     * 絞り込みの選択肢が「終了」、同じ画面の状態バッジが「クローズ」と表示されていた。
     * 基底が日本語である以上 {@code messages_ja} は存在してはならない。
     *
     * <p>言語を追加するときは、4バンドル全てにキーを揃えた上でこの定数を更新すること。
     */
    @Test
    public void testNoUnexpectedBundleFiles() throws Exception {
        Set<String> found = new TreeSet<>();
        for (org.springframework.core.io.Resource r : new org.springframework.core.io.support
                .PathMatchingResourcePatternResolver().getResources("classpath*:messages*.properties")) {
            found.add(String.valueOf(r.getFilename()));
        }

        Set<String> unexpected = new TreeSet<>(found);
        unexpected.removeAll(EXPECTED_BUNDLES);
        assertTrue(unexpected.isEmpty(),
                "想定外のメッセージバンドルがあります。ロケール別ファイルは基底(messages.properties)より"
                        + "優先されるため、Thymeleaf と JS で表示文言が食い違う原因になります: " + unexpected);

        Set<String> absent = new TreeSet<>(EXPECTED_BUNDLES);
        absent.removeAll(found);
        assertTrue(absent.isEmpty(), "必要なメッセージバンドルが見つかりません: " + absent);
    }

    /**
     * Thymeleafテンプレートが参照している {@code #{...}} のキーが、実際に messages.properties に
     * 存在することを検証する。
     *
     * <p>{@code spring.messages.use-code-as-default-message: true} のため、キーが欠落しても例外にはならず
     * 画面にキー文字列（例: {@code menu.bpAvailability}）がそのまま表示されるだけで、テストも通ってしまう。
     * 「欠落はテストで検出」という application.yml のコメントどおりの検査を、ここで担保する。
     */
    @Test
    public void testTemplateMessageKeysExist() throws Exception {
        Properties ja = PropertiesLoaderUtils.loadProperties(new ClassPathResource("messages.properties"));
        Set<String> definedKeys = ja.stringPropertyNames();

        // 連結（#{a} + ${b}）や式内の動的キーは静的解析できないため、単純キーのみを対象にする
        Pattern keyPattern = Pattern.compile("#\\{([a-zA-Z0-9_.\\-]+)\\}");
        Map<String, Set<String>> missingByTemplate = new TreeMap<>();

        for (org.springframework.core.io.Resource resource : new org.springframework.core.io.support
                .PathMatchingResourcePatternResolver().getResources("classpath:templates/**/*.html")) {
            String content;
            try (InputStream in = resource.getInputStream()) {
                content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            Matcher m = keyPattern.matcher(content);
            Set<String> missing = new TreeSet<>();
            while (m.find()) {
                if (!definedKeys.contains(m.group(1))) {
                    missing.add(m.group(1));
                }
            }
            if (!missing.isEmpty()) {
                missingByTemplate.put(String.valueOf(resource.getFilename()), missing);
            }
        }

        assertTrue(missingByTemplate.isEmpty(),
                "テンプレートが参照しているメッセージキーが messages.properties にありません"
                        + "（画面にキー名がそのまま表示されます）: " + missingByTemplate);
    }

    /**
     * 各プロパティファイルにキーの重複が無いことを検証する。
     * java.util.Properties は重複キーを黙って後勝ちで畳むため上のテストでは検出できない。
     * 並行ブランチのマージで同一キーが二重追記された不具合の再発防止用。
     */
    @Test
    public void testNoDuplicateKeys() throws Exception {
        for (String file : List.of("messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties")) {
            Set<String> seen = new HashSet<>();
            List<String> dups = new ArrayList<>();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(
                    new ClassPathResource(file).getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String t = line.trim();
                    if (t.isEmpty() || t.startsWith("#") || !t.contains("=")) {
                        continue;
                    }
                    String key = t.substring(0, t.indexOf('=')).trim();
                    if (key.isEmpty()) {
                        dups.add("(空キー行) " + t);
                    } else if (!seen.add(key)) {
                        dups.add(key);
                    }
                }
            }
            assertTrue(dups.isEmpty(), file + " に重複/不正キーがあります: " + dups);
        }
    }

    /**
     * #752: 改行欠落で次の定義が値へ連結されていないことを検証する。
     * {@code error.invoice.legacyPaidData} の末尾に
     * {@code error.workRecord.concurrentModified=...} が同一行で連結され、
     * Properties 読み込みでは後続の重複定義が勝つ一方、連結文字列が利用者へ露出していた。
     * 重複キー検査（行頭のキーだけを見る）では検出できないため、値の中に
     * {@code key=} 形式（ドット区切りのキー＋{@code =}）が埋め込まれていないことを見る。
     */
    @Test
    public void testNoEmbeddedKeyAssignmentInValue() throws Exception {
        Pattern embedded = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_-]+)+=");
        for (String file : EXPECTED_BUNDLES) {
            List<String> violations = new ArrayList<>();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(
                    new ClassPathResource(file).getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                int lineNo = 0;
                while ((line = br.readLine()) != null) {
                    lineNo++;
                    String t = line.trim();
                    if (t.isEmpty() || t.startsWith("#") || !t.contains("=")) {
                        continue;
                    }
                    String value = t.substring(t.indexOf('=') + 1);
                    Matcher m = embedded.matcher(value);
                    if (m.find()) {
                        violations.add(file + ":" + lineNo + " 値に埋め込まれたキー定義 " + m.group());
                    }
                }
            }
            assertTrue(violations.isEmpty(),
                    "改行欠落で次のキー定義が値へ連結されています: " + violations);

            Properties bundle = PropertiesLoaderUtils.loadProperties(new ClassPathResource(file));
            String legacy = bundle.getProperty("error.invoice.legacyPaidData");
            assertNotNull(legacy, file + " に error.invoice.legacyPaidData がありません");
            assertFalse(legacy.contains("error.workRecord.concurrentModified"),
                    file + " の error.invoice.legacyPaidData に連結文字列が残っています: " + legacy);
            assertNotNull(bundle.getProperty("error.workRecord.concurrentModified"),
                    file + " に error.workRecord.concurrentModified がありません");
        }
    }

    @Test
    public void testMessageBundleConsistency() throws Exception {
        Properties ja = PropertiesLoaderUtils.loadProperties(new ClassPathResource("messages.properties"));
        Properties en = PropertiesLoaderUtils.loadProperties(new ClassPathResource("messages_en.properties"));
        Properties zh = PropertiesLoaderUtils.loadProperties(new ClassPathResource("messages_zh_CN.properties"));
        Properties ko = PropertiesLoaderUtils.loadProperties(new ClassPathResource("messages_ko.properties"));

        Set<String> jaKeys = ja.stringPropertyNames();
        
        Set<String> missingInEn = new HashSet<>(jaKeys); missingInEn.removeAll(en.stringPropertyNames());
        Set<String> missingInZh = new HashSet<>(jaKeys); missingInZh.removeAll(zh.stringPropertyNames());
        Set<String> missingInKo = new HashSet<>(jaKeys); missingInKo.removeAll(ko.stringPropertyNames());
        
        Set<String> extraInEn = new HashSet<>(en.stringPropertyNames()); extraInEn.removeAll(jaKeys);
        Set<String> extraInZh = new HashSet<>(zh.stringPropertyNames()); extraInZh.removeAll(jaKeys);
        Set<String> extraInKo = new HashSet<>(ko.stringPropertyNames()); extraInKo.removeAll(jaKeys);
        
        assertTrue(missingInEn.isEmpty() && extraInEn.isEmpty(), "EN keys mismatch. Missing: " + missingInEn + ", Extra: " + extraInEn);
        assertTrue(missingInZh.isEmpty() && extraInZh.isEmpty(), "ZH keys mismatch. Missing: " + missingInZh + ", Extra: " + extraInZh);
        assertTrue(missingInKo.isEmpty() && extraInKo.isEmpty(), "KO keys mismatch. Missing: " + missingInKo + ", Extra: " + extraInKo);

        Pattern p = Pattern.compile("\\{\\d+\\}");

        for (String key : jaKeys) {
            String jaVal = ja.getProperty(key);
            String enVal = en.getProperty(key);
            String zhVal = zh.getProperty(key);
            String koVal = ko.getProperty(key);

            assertFalse(jaVal.trim().isEmpty(), "Empty value in JA for key: " + key);
            assertFalse(enVal.trim().isEmpty(), "Empty value in EN for key: " + key);
            assertFalse(zhVal.trim().isEmpty(), "Empty value in ZH for key: " + key);
            assertFalse(koVal.trim().isEmpty(), "Empty value in KO for key: " + key);

            Set<String> jaArgs = extractArgs(p, jaVal);
            assertEquals(jaArgs, extractArgs(p, enVal), "EN args mismatch for key: " + key);
            assertEquals(jaArgs, extractArgs(p, zhVal), "ZH args mismatch for key: " + key);
            assertEquals(jaArgs, extractArgs(p, koVal), "KO args mismatch for key: " + key);
        }

        for (Map.Entry<String, Map<String, String>> entry : EnumMappings.GROUPS.entrySet()) {
            String group = entry.getKey();
            for (String code : entry.getValue().values()) {
                String enumKey = "enum." + group + "." + code;
                assertTrue(jaKeys.contains(enumKey), "Missing enum key in properties: " + enumKey);
            }
        }
    }

    /**
     * #307: 組織管理の JS が使う文言キーが4言語すべてに定義されていること。
     * 未定義だと SES.i18n.t がキー文字列をそのまま返し、トーストに
     * {@code common.saveSuccess} と表示される。同型の {@code js.common.saveSuccess}
     * （コンプライアンス画面）も合わせて固定する。
     */
    @Test
    public void testOrganizationJsMessageKeysExistInAllBundles() throws Exception {
        String js = java.nio.file.Files.readString(
                java.nio.file.Path.of("src/main/resources/static/js/modules/organization.js"),
                StandardCharsets.UTF_8);
        Set<String> usedKeys = new TreeSet<>();
        Matcher matcher = Pattern.compile(
                "(?:message|SES\\.i18n\\.t|errorText\\(xhr,)\\s*\\(?\\s*'([a-zA-Z0-9_.]+)'").matcher(js);
        while (matcher.find()) {
            usedKeys.add(matcher.group(1));
        }
        usedKeys.add("common.saveSuccess");
        usedKeys.add("js.common.saveSuccess");
        assertTrue(usedKeys.size() > 30, "organization.js のキーを拾えていること: " + usedKeys.size());

        for (String bundle : EXPECTED_BUNDLES) {
            Properties properties = PropertiesLoaderUtils.loadProperties(new ClassPathResource(bundle));
            Set<String> missing = new TreeSet<>(usedKeys);
            missing.removeAll(properties.stringPropertyNames());
            assertTrue(missing.isEmpty(), bundle + " に未定義の文言キー: " + missing);
        }
    }

    /**
     * #740: コードが {@code BusinessException.of(..., "error.*")} で参照する文言キーが
     * 4言語すべてに定義されていること。未定義だと SafeErrorPolicy がstatus別の汎用文言
     * （「入力内容を確認してください。」等）に置き換え、理由が利用者に伝わらない
     * （error.closing.hardLocked がこの形で漏れていた）。動的に組み立てるキーは対象外。
     */
    @Test
    public void testBusinessExceptionMessageKeysExistInAllBundles() throws Exception {
        Pattern keyPattern = Pattern.compile(
                "BusinessException\\.of\\(\\s*(?:\\d+\\s*,\\s*)?\"(error\\.[A-Za-z0-9_.\\-]+)\"");
        Set<String> usedKeys = new TreeSet<>();
        try (var stream = java.nio.file.Files.walk(java.nio.file.Path.of("src/main/java"))) {
            for (java.nio.file.Path source : stream
                    .filter(path -> path.toString().endsWith(".java")).toList()) {
                Matcher matcher = keyPattern.matcher(
                        java.nio.file.Files.readString(source, StandardCharsets.UTF_8));
                while (matcher.find()) {
                    usedKeys.add(matcher.group(1));
                }
            }
        }
        assertTrue(usedKeys.size() > 500, "BusinessExceptionのキーを拾えていること: " + usedKeys.size());
        assertTrue(usedKeys.contains("error.closing.hardLocked"), usedKeys.toString());

        for (String bundle : EXPECTED_BUNDLES) {
            Properties properties = PropertiesLoaderUtils.loadProperties(new ClassPathResource(bundle));
            Set<String> missing = new TreeSet<>(usedKeys);
            missing.removeAll(properties.stringPropertyNames());
            assertTrue(missing.isEmpty(),
                    bundle + " に未定義のBusinessException文言キー（汎用文言に置き換わる）: " + missing);
        }
    }

    /**
     * PR #1607 第3回レビュー低1: 古いBP仕入送信ジョブの案内は、会計帳簿OFFで
     * 税確認ボタンが表示されない環境でも実行できる手順でなければならない。
     * 税確認画面への案内を含めず、金額・税情報の確認とジョブ取消後の再登録を案内する。
     */
    @Test
    public void testBpPurchaseStaleSnapshotGuidanceDoesNotRequireTaxCheckScreen() throws Exception {
        Map<String, List<String>> forbiddenByBundle = Map.of(
                "messages.properties", List.of("税確認で", "税確認画面"),
                "messages_en.properties", List.of("tax check"),
                "messages_zh_CN.properties", List.of("税务确认中", "税务确认画面"),
                "messages_ko.properties", List.of("세무 확인에서", "세무 확인 화면"));
        Map<String, List<String>> requiredByBundle = Map.of(
                "messages.properties", List.of("金額と税情報を確認", "取消してから送信を登録し直して"),
                "messages_en.properties", List.of("amount and tax details", "cancel this job, and register the send again"),
                "messages_zh_CN.properties", List.of("金额与税务信息", "取消此任务后再重新登记发送"),
                "messages_ko.properties", List.of("금액과 세무 정보", "취소한 후 전송을 다시 등록"));
        for (String bundle : EXPECTED_BUNDLES) {
            // PropertiesLoaderUtils は ISO-8859-1 で読むため、文言そのものは UTF-8 の生行で確認する
            String value = null;
            try (BufferedReader br = new BufferedReader(new InputStreamReader(
                    new ClassPathResource(bundle).getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.startsWith("error.accounting.bpPurchaseStaleSnapshot=")) {
                        value = line.substring(line.indexOf('=') + 1);
                    }
                }
            }
            assertNotNull(value, bundle + " に bpPurchaseStaleSnapshot がありません");
            for (String forbidden : forbiddenByBundle.get(bundle)) {
                assertFalse(value.contains(forbidden),
                        bundle + " の案内が税確認画面の存在を前提にしています: " + value);
            }
            for (String required : requiredByBundle.get(bundle)) {
                assertTrue(value.contains(required),
                        bundle + " の案内に取消・再登録の手順がありません: " + value);
            }
        }
    }

    /**
     * PR #1701 レビュー中1: 請求書の税区分「対象外（不課税）」と「非課税」は
     * 別の税区分なので、どの言語でも同じ文言になってはならない。
     * zh/ko の PDF ラベル（invoice.pdf.exempt / invoice.pdf.nonTaxable）が
     * ともに免税/면세 になっていたため、編集・印刷・PDF の3面すべてで
     * 対象外と非課税の文言を固定し、同義の税区分キー（経費・消費税集計）でも
     * 両者が食い違わないことを実バンドルから読んで確かめる。
     * 「免税/면세/Exempt」は免税事業者・輸出免税の語であり、対象外にも非課税にも使わない。
     */
    @Test
    public void testOutOfScopeAndNonTaxableLabelsDifferInAllBundles() throws Exception {
        // bundle -> {対象外の文言, 非課税の文言}
        Map<String, String[]> expected = Map.of(
                "messages.properties", new String[]{"対象外", "非課税"},
                "messages_en.properties", new String[]{"Out of scope", "Non-taxable"},
                "messages_zh_CN.properties", new String[]{"不征税", "非课税"},
                "messages_ko.properties", new String[]{"대상 외", "비과세"});
        List<String> outOfScopeKeys = List.of(
                "invoice.edit.taxExempt", "invoice.print.exemptAmount", "invoice.pdf.exempt");
        List<String> nonTaxableKeys = List.of(
                "invoice.edit.taxNonTaxable", "invoice.print.nonTaxableAmount", "invoice.pdf.nonTaxable");
        // 同義の税区分キー対（対象外側, 非課税側）。文言の完全一致までは求めず、区別できることだけを見る
        List<String[]> synonymousPairs = List.of(
                new String[]{"expense.taxCode.outOfScope", "expense.taxCode.nonTaxable"},
                new String[]{"gl.ye.js.cat.OUT_OF_SCOPE", "gl.ye.js.cat.NON_TAXABLE"});

        for (String bundle : EXPECTED_BUNDLES) {
            Properties properties = new Properties();
            try (java.io.Reader reader = new InputStreamReader(
                    new ClassPathResource(bundle).getInputStream(), StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            String[] labels = expected.get(bundle);
            assertNotEquals(labels[0], labels[1], bundle + " の期待文言自体が同じです");
            for (String key : outOfScopeKeys) {
                assertEquals(labels[0], properties.getProperty(key),
                        bundle + " の " + key + "（対象外）の文言が想定と違います");
            }
            for (String key : nonTaxableKeys) {
                assertEquals(labels[1], properties.getProperty(key),
                        bundle + " の " + key + "（非課税）の文言が想定と違います");
            }
            for (int i = 0; i < outOfScopeKeys.size(); i++) {
                assertNotEquals(properties.getProperty(outOfScopeKeys.get(i)),
                        properties.getProperty(nonTaxableKeys.get(i)),
                        bundle + " で対象外と非課税が同じ文言です: "
                                + outOfScopeKeys.get(i) + " / " + nonTaxableKeys.get(i));
            }
            for (String[] pair : synonymousPairs) {
                String outOfScope = properties.getProperty(pair[0]);
                String nonTaxable = properties.getProperty(pair[1]);
                assertNotNull(outOfScope, bundle + " に " + pair[0] + " がありません");
                assertNotNull(nonTaxable, bundle + " に " + pair[1] + " がありません");
                assertNotEquals(outOfScope, nonTaxable,
                        bundle + " で対象外と非課税が同じ文言です: " + pair[0] + " / " + pair[1]);
            }
        }
    }

    private Set<String> extractArgs(Pattern p, String val) {
        Set<String> args = new HashSet<>();
        Matcher m = p.matcher(val);
        while (m.find()) {
            args.add(m.group());
        }
        return args;
    }
}
