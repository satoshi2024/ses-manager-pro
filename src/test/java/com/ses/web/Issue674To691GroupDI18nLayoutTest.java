package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #674/#676〜#679/#683/#685/#687〜#691: 英語表示に日本語・内部コードが残る画面と、
 * 狭幅・英語幅ではみ出す画面、BP提出物の古いエラーの回帰テスト。
 */
class Issue674To691GroupDI18nLayoutTest {

    private static final Pattern JAPANESE = Pattern.compile("[\\u3040-\\u30ff\\u4e00-\\u9fff]");

    private static String read(String path) throws Exception {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }

    private static Properties bundle(String name) throws Exception {
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(
                Path.of("src/main/resources/" + name), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }

    /** 指定した接頭辞の英語文言に日本語が無く、4言語すべてにキーがあること。 */
    private static void assertEnglishClean(String... prefixes) throws Exception {
        List<Properties> bundles = List.of(bundle("messages.properties"), bundle("messages_en.properties"),
                bundle("messages_zh_CN.properties"), bundle("messages_ko.properties"));
        for (String prefix : prefixes) {
            Set<String> keys = new TreeSet<>();
            bundles.get(0).stringPropertyNames().forEach(key -> {
                if (key.startsWith(prefix)) {
                    keys.add(key);
                }
            });
            assertFalse(keys.isEmpty(), "キーが無い接頭辞: " + prefix);
            for (String key : keys) {
                for (Properties properties : bundles) {
                    assertTrue(properties.containsKey(key), "4言語に揃っていないキー: " + key);
                }
                assertFalse(JAPANESE.matcher(bundles.get(1).getProperty(key)).find(),
                        "英語文言に日本語が残っている: " + key + "=" + bundles.get(1).getProperty(key));
            }
        }
    }

    @Test
    void issue674ComplianceGateUsesDisplayNames() throws Exception {
        String js = read("src/main/resources/static/js/modules/compliance-gate.js");
        String html = read("src/main/resources/templates/compliance/gate.html");
        // 権限バッジ・状態・確認種別/結果・操作ボタン・各タブの案内文は文言キー経由
        for (String key : List.of("compliance.gate.capability.summary", "compliance.gate.capability.popoverTitle",
                "compliance.gate.status.provisionalReviewed", "compliance.gate.verificationKindOption.identity",
                "compliance.gate.verificationResult.verified", "compliance.gate.mapping.freeze",
                "compliance.gate.mapping.promote", "compliance.gate.approval.heading",
                "compliance.gate.external.heading", "compliance.gate.verification.heading",
                "compliance.gate.active.heading", "compliance.gate.active.condition",
                "compliance.gate.history.externalReviews", "js.common.error_save")) {
            assertTrue(js.contains(key), "compliance-gate.js に無いキー: " + key);
        }
        assertFalse(js.contains("付与権限: ' + names.length"), js);
        assertFalse(js.contains(">凍結</button>"), js);
        assertFalse(js.contains("<th>審査系統</th>"), js);
        assertTrue(html.contains("th:text=\"#{compliance.gate.reviewerType.code}\""), html);
        assertTrue(html.contains("th:text=\"#{compliance.gate.reviewerType.enabledState}\""), html);
        // 内部変数名・内部状態名のままだった英語（と中韓）の表示名
        Properties en = bundle("messages_en.properties");
        assertEquals("Activation", en.getProperty("compliance.gate.tab.active"));
        assertEquals("Mapping code", en.getProperty("compliance.gate.mapping.code"));
        assertEquals("Version", en.getProperty("compliance.gate.mapping.version"));
        assertEquals("Status", en.getProperty("compliance.gate.mapping.status"));
        assertFalse(en.getProperty("compliance.gate.mapping.hash").contains("mappingHash"));
        assertFalse(en.getProperty("compliance.gate.requiredFields").contains("mappingCode"));
        for (String name : List.of("messages_zh_CN.properties", "messages_ko.properties")) {
            Properties other = bundle(name);
            assertFalse("ACTIVE".equals(other.getProperty("compliance.gate.tab.active")), name);
            assertFalse(other.getProperty("compliance.gate.mapping.code").contains("mappingCode"), name);
        }
        assertEnglishClean("compliance.gate.capability.", "compliance.gate.status.",
                "compliance.gate.verification", "compliance.gate.policy.", "compliance.gate.history.");
    }

    @Test
    void issue676RoleMenuLabelsCoverSidebarAndSeededMenus() throws Exception {
        String js = read("src/main/resources/static/js/modules/user.js");
        String html = read("src/main/resources/templates/user/list.html");
        assertTrue(html.contains("th:text=\"#{user.permission.memberFixedNote}\""), html);
        assertTrue(js.contains("roleMenuLabel(menu)"), js);
        // 未知のメニューはDBの名称へ戻す
        assertTrue(js.contains("return key ? SES.i18n.t(key, fallback) : fallback;"), js);

        Set<String> mapped = new TreeSet<>();
        Matcher mapMatcher = Pattern.compile("'([A-Za-z0-9_-]+)': '([a-zA-Z0-9_.]+)'")
                .matcher(js.substring(js.indexOf("ROLE_MENU_LABEL_KEYS"), js.indexOf("function roleMenuLabel")));
        Properties ja = bundle("messages.properties");
        while (mapMatcher.find()) {
            mapped.add(mapMatcher.group(1));
            assertTrue(ja.containsKey(mapMatcher.group(2)),
                    "メニュー " + mapMatcher.group(1) + " の文言キーが無い: " + mapMatcher.group(2));
        }
        // サイドバーに出る全メニューと、サイドバーに無い種まき済みメニューを覆う
        Set<String> required = new TreeSet<>(List.of("batch-operations", "customer-success",
                "digital-invoice", "saved-views", "search", "skill-tag", "tasks"));
        Matcher sidebar = Pattern.compile("allowedMenus\\.contains\\('([^']+)'\\)")
                .matcher(read("src/main/resources/templates/layout/sidebar.html"));
        while (sidebar.find()) {
            required.add(sidebar.group(1));
        }
        try (Stream<Path> migrations = Files.list(Path.of("src/main/resources/db/migration"))) {
            for (Path migration : migrations.toList()) {
                Matcher seeded = Pattern.compile("menu_key\\s*=\\s*'([A-Za-z0-9_-]+)'")
                        .matcher(Files.readString(migration, StandardCharsets.UTF_8));
                while (seeded.find()) {
                    required.add(seeded.group(1));
                }
            }
        }
        // 後の migration が m_menu から消したメニュー（撤去した機能）は画面に出ないため除く
        try (Stream<Path> migrations = Files.list(Path.of("src/main/resources/db/migration"))) {
            for (Path migration : migrations.toList()) {
                Matcher removed = Pattern.compile(
                                "DELETE\\s+FROM\\s+m_menu\\s+WHERE\\s+menu_key\\s*=\\s*'([A-Za-z0-9_-]+)'",
                                Pattern.CASE_INSENSITIVE)
                        .matcher(Files.readString(migration, StandardCharsets.UTF_8));
                while (removed.find()) {
                    required.remove(removed.group(1));
                }
            }
        }
        required.removeAll(mapped);
        assertTrue(required.isEmpty(), "表示名の対応が無いメニュー: " + required);
    }

    @Test
    void issue677SurveyAggregateTextIsLocalized() throws Exception {
        String html = read("src/main/resources/templates/surveys/index.html");
        String js = read("src/main/resources/static/js/modules/survey-management.js");
        assertTrue(html.contains("th:text=\"#{survey.aggregate.hint}\""), html);
        assertTrue(html.contains("th:text=\"#{survey.aggregate.empty}\""), html);
        assertTrue(js.contains("survey.aggregate.respondents"), js);
        assertFalse(js.contains("'（回答要員' + s.answeredEngineers"), js);
        assertEnglishClean("survey.aggregate.");
    }

    @Test
    void issue678LegalHoldButtonIsLocalizedAndStateIsNotText() throws Exception {
        String js = read("src/main/resources/static/js/modules/document.js");
        assertTrue(js.contains("document.button.legalHold"), js);
        assertTrue(js.contains("document.button.releaseLegalHold"), js);
        // 英語表示でも設定/解除を取り違えないよう、状態は文言でなく data 属性で持つ
        assertTrue(js.contains("attr('data-legal-hold'"), js);
        assertFalse(js.contains("text().includes('設定')"), js);
        assertEnglishClean("document.legalHold.", "document.detail.");
    }

    @Test
    void issue679PortalAdminTypeStatusAndMfaAreLocalized() throws Exception {
        String js = read("src/main/resources/static/js/modules/portal-admin.js");
        for (String key : List.of("portalAdmin.orgs.typeCustomer", "portalAdmin.status.active",
                "portalAdmin.status.suspended", "portalAdmin.users.mfaEnabled",
                "portalAdmin.users.mfaNotConfigured", "portalAdmin.users.hint",
                "portalAdmin.orgs.typeSuffix")) {
            assertTrue(js.contains(key), "portal-admin.js に無いキー: " + key);
        }
        assertFalse(js.contains("? 'BP' : '顧客'"), js);
        assertFalse(js.contains("? '有効' : '未設定'"), js);
        assertEnglishClean("portalAdmin.");
    }

    @Test
    void issue683UtilizationCalendarButtonIsLocalized() throws Exception {
        String html = read("src/main/resources/templates/analytics/index.html");
        assertTrue(html.contains("th:text=\"#{availability.calendar.title}\""), html);
        assertFalse(html.contains("</i>稼働率カレンダー\n"), html);
    }

    @Test
    void issue685AssetLedgerAndSidebarAreLocalized() throws Exception {
        String html = read("src/main/resources/templates/asset/list.html");
        String js = read("src/main/resources/static/js/modules/asset.js");
        assertTrue(read("src/main/resources/templates/layout/sidebar.html")
                .contains("th:text=\"#{menu.asset.management}\""), "サイドバー");
        for (String key : List.of("asset.title", "asset.subtitle", "asset.tab.ledger", "asset.tab.inventory",
                "asset.tab.accounts", "asset.allCategories", "asset.allStatuses", "asset.col.tag",
                "asset.col.locationAssignee", "asset.assign.title", "asset.return.title",
                "asset.history.events")) {
            assertTrue(html.contains("#{" + key + "}"), "asset/list.html に無いキー: " + key);
        }
        // 直書きの見出し・選択肢・ボタンが残っていない（th:text の初期表示は除く）
        assertFalse(html.contains("<th>資産名称</th>"), html);
        assertFalse(html.contains("<option value=\"\">全区分</option>"), html);
        assertFalse(html.contains("<title>資産台帳管理</title>"), html);
        for (String key : List.of("asset.category.PC", "asset.status.IN_STOCK", "asset.event.CREATED",
                "asset.assignmentStatus.OVERDUE", "asset.action.assign", "asset.action.dispose",
                "asset.empty", "common.page.infoWithPages")) {
            assertTrue(js.contains(key), "asset.js に無いキー: " + key);
        }
        assertFalse(js.contains("IN_STOCK: '保管中"), js);
        assertFalse(js.contains("\">貸与</button>"), js);
        assertEnglishClean("asset.");
    }

    @Test
    void issue687EngineerListAndSavedViewsAreLocalized() throws Exception {
        assertTrue(read("src/main/resources/templates/engineer/list.html")
                .contains("th:text=\"#{common.searchConditions}\""), "検索条件の見出し");
        String engineer = read("src/main/resources/static/js/modules/engineer.js");
        assertTrue(engineer.contains("SES.i18n.e('employmentType', eng.employmentType)"), engineer);
        String savedView = read("src/main/resources/static/js/modules/saved-view.js");
        assertTrue(savedView.contains("productivity.savedview.title"), savedView);
        assertFalse(savedView.contains("</i>保存ビュー"), savedView);
        assertEnglishClean("productivity.savedview.");
    }

    @Test
    void issue688OrganizationTypeAndStatusAreLocalized() throws Exception {
        String js = read("src/main/resources/static/js/modules/organization.js");
        assertTrue(js.contains("organizationTypeLabel(item.type)"), js);
        assertTrue(js.contains("organizationStatusLabel(item.status)"), js);
        // 種別は自由入力のため未知の値はそのまま出す。DBの値そのものは変えない
        assertTrue(js.contains("return key ? message(key, type) : (type || '');"), js);
        assertTrue(js.contains("item.status === '有効'"), js);
        assertEquals("Active", bundle("messages_en.properties").getProperty("organization.active"));
    }

    @Test
    void issue689CertificationHistoryFitsEnglishDesktopWidth() throws Exception {
        String html = read("src/main/resources/templates/my/certification-learning-skill-gap.html");
        String js = read("src/main/resources/static/js/modules/my-certification-learning-skill-gap.js");
        assertTrue(html.contains("col-12 col-xl-8"), html);
        assertTrue(html.contains("col-12 col-xl-4"), html);
        // #689 実測: 1440px英語で col-xl-7 の表領域638px、必要幅728px。
        // 余白18px（g-3 の左右padding16px＋カード枠2px）を戻すと列幅656pxで、
        // 同じ行幅の col-xl-8 は 656*8/7-18 = 731.7px となり必要幅728pxを上回る。
        double widened = (638 + 18) * 8.0 / 7.0 - 18;
        assertTrue(widened >= 728, "col-xl-8 の表領域 " + widened + "px が必要幅728pxに足りない");
        // さらに操作ボタンはボタン単位で折り返せるので、文言が伸びても横スクロールしない
        assertTrue(html.contains(".my-cert-row-actions { display: flex; flex-wrap: nowrap;"), html);
        assertFalse(html.contains("td:last-child { white-space: nowrap; }"), html);
        assertTrue(js.contains("my-cert-row-actions"), js);
        // #587 の「見出し・日付・状態を単語途中で折らない」は維持する
        assertTrue(html.contains(".my-cert-table th { white-space: nowrap; }"), html);
    }

    @Test
    void issue690LeaveBalanceBadgeWraps() throws Exception {
        String js = read("src/main/resources/static/js/modules/leave-my.js");
        assertTrue(js.contains("badge bg-secondary me-2 text-wrap text-start"), js);
    }

    @Test
    void issue691BpSubmissionErrorIsClearedOnRetryAndSuccess() throws Exception {
        String js = read("src/main/resources/static/portal/js/portal.js");
        String upload = js.substring(js.indexOf("function uploadSubmission(id)"));
        upload = upload.substring(0, upload.indexOf("// ===== 空き要員"));
        String clear = "$('#submissionModalError').addClass('d-none').text('');";
        // 送信開始時（ajax より前）と成功時の2か所で消す
        assertEquals(2, upload.split(Pattern.quote(clear), -1).length - 1, upload);
        assertTrue(upload.indexOf(clear) < upload.indexOf("$.ajax({"), upload);
        assertTrue(upload.lastIndexOf(clear) < upload.indexOf("loadSubmissions(id);"), upload);
        // 未選択・失敗時のエラー表示そのものは残す
        assertTrue(upload.contains("portal.bp.submission.selectFile"), upload);
        assertTrue(upload.contains("removeClass('d-none')"), upload);
    }
}
