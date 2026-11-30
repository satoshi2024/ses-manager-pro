package com.ses.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ses.config.OidcSecurityProperties;
import com.ses.featureenablement.state.FeatureEnablementStateSource;
import com.ses.mapper.IdentityProviderMapper;
import com.ses.mapper.PermissionGroupMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.privacy.production.PrivacyProductionConfigurationValidator;
import com.ses.privacy.production.ProductionPrivacyProviderRegistry;
import com.ses.privacy.production.dsar.PrivacyDsarSettingSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ENT-FE-C1（旧 FE-E05）: 画面「機能の開放」（{@code /feature-enablement}）を実 Chrome（CDP）で一通り操作して確かめる。
 *
 * <ul>
 *   <li>機能の一覧（13 件、初期状態は閉じている、実 Tomcat 上で対象機能 URL は 404、内部の key・code を出さない）</li>
 *   <li>足りない条件のある機能（NF03 の子）は開けず、何が足りないかと誰が何をすればよいかを業務の言葉で出す</li>
 *   <li>管理者 A が1名で開く（内容の確認 → 理由と確認の印が無ければ送らない → 実行。実 Tomcat 上で対象機能 URL の遮断が外れる）</li>
 *   <li>別の管理者 B が閉じる（再び 404・画面と履歴は業務の言葉だけ）</li>
 *   <li>管理者 B が1名で設定を変える（範囲を広げる変更は目立つ警告と確認の印を要する）</li>
 *   <li>個人情報の機能の設定と履歴は、個人情報の管理者でなければ値と理由を出さず、変える button も出さない（ENT-FE-C3）</li>
 *   <li>個人情報の機能の開く確認画面は、条件・設定の値・今の状態を業務の言葉で出し、条件が足りなければ開かせない（ENT-FE-C3b）</li>
 *   <li>足りない条件の案内は、直す画面の名前とシステムの管理担当に伝える番号を出す。開いた・閉じた・設定を変えた理由は履歴に残る（ENT-FE-C1b）</li>
 *   <li>外部システムとの接続の開く確認画面は、接続の内容を項目ごとに出し、内容を確かめた印が無ければ送らない。確かめた内容は履歴に出る
 *       （ENT-FE-C4。c12b P3-12）</li>
 *   <li>375px 幅での開く dialog（理由・確認の印・確定の button が幅に収まり、理由が無ければ送らない。ENT-FE-C1b の P3-16）</li>
 *   <li>375px 幅（スマートフォン相当）での履歴タブ {@code #searchForm} の折りたたみ（{@code SES.filterPanel}）と横はみ出し 0・console error 0</li>
 * </ul>
 */
@Tag("browser")
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.feature-enablement.source=database")
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class FeatureEnablementScreenBrowserTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String ADMIN_A = "fe_browser_admin_a";
    private static final String ADMIN_B = "fe_browser_admin_b";
    private static final String PASSWORD_A = "FeBrowserPassA123";
    private static final String PASSWORD_B = "FeBrowserPassB123";
    private static final String DB_NAME = "fe_browser_" + UUID.randomUUID().toString().replace("-", "");
    private static final Path UPLOAD_DIR = createTempUploadDir();
    /** 画面の文字に出てはいけない内部の代号（開放単位の key・状態と理由の code・条件の code）。 */
    private static final String INTERNAL_WORDS = "/NF0[1-9]|NF10|MANUAL_|MANUALLY_|OPEN_PENDING|SIGN_OFF|parent\\.|master\\./";

    @DynamicPropertySource
    static void registerIsolatedProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> "jdbc:h2:mem:" + DB_NAME + ";DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL");
        registry.add("app.upload.base-path", () -> UPLOAD_DIR.toAbsolutePath().toString());
    }

    /** NF07 の本番の評価器（prod profile の bean）を、この試験の DB で組み立てる（確認画面に条件と今の状態を出すため）。 */
    @TestConfiguration
    static class PrivacyEvaluatorConfiguration {

        @Bean
        PrivacyProductionConfigurationValidator privacyProductionConfigurationValidator(
                FeatureEnablementStateSource stateSource, PrivacyDsarSettingSource dsarSettings,
                PermissionGroupMapper permissionGroupMapper, UserPermissionGroupMapper userPermissionGroupMapper,
                IdentityProviderMapper identityProviderMapper, ProductionPrivacyProviderRegistry providerRegistry) {
            return new PrivacyProductionConfigurationValidator(stateSource, dsarSettings, new OidcSecurityProperties(),
                    permissionGroupMapper, userPermissionGroupMapper, identityProviderMapper, providerRegistry);
        }
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUpUsers() {
        cleanFeatureEnablementTables();
        ensureAdminUser(ADMIN_A, PASSWORD_A, "開放管理者A");
        ensureAdminUser(ADMIN_B, PASSWORD_B, "開放管理者B");
    }

    @AfterEach
    void cleanUp() {
        cleanFeatureEnablementTables();
    }

    @AfterAll
    static void removeTempUploadDir() {
        deleteRecursively(UPLOAD_DIR);
    }

    @Test
    @DisplayName("ENT-FE-C1: 管理者1名で機能を開き、別の管理者が閉じて設定を変え、画面は業務の言葉だけを出す・375px折りたたみ・console errorが0件")
    void openByOneAdministratorCloseChangeSettingAndMobileFilterCollapse() throws Exception {
        Path chrome = CdpBrowser.chromeExecutable();
        assertNotNull(chrome, "Chrome実行ファイルが見つかりません");
        String baseUrl = "http://localhost:" + port;
        Path evidenceDir = Path.of("target", "browser-m-evidence", "feature-enablement");
        Files.createDirectories(evidenceDir);

        HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        assertEquals(404, getStatus(http, baseUrl + "/certification-learning-skill-gap"),
                "初期状態（閉じている）では NF03 の画面は FeatureSwitchFilter により 404");

        Path profileA = Files.createTempDirectory("chrome-profile-fe-admin-a-");
        Path profileB = Files.createTempDirectory("chrome-profile-fe-admin-b-");
        Path profileMobile = Files.createTempDirectory("chrome-profile-fe-mobile-");
        ObjectNode summary = MAPPER.createObjectNode();
        summary.put("baseUrl", baseUrl);

        try (CdpBrowser browserA = CdpBrowser.launch(chrome, profileA, 1440, 900);
             CdpBrowser browserB = CdpBrowser.launch(chrome, profileB, 1440, 900)) {

            login(browserA, baseUrl, ADMIN_A, PASSWORD_A, "adminA");
            login(browserB, baseUrl, ADMIN_B, PASSWORD_B, "adminB");

            // 1. 管理者 A が一覧を開き、全 13 機能が閉じた状態で並ぶことを確認する
            browserA.navigate(baseUrl + "/feature-enablement");
            assertTrue(browserA.waitForStrict(
                    "document.readyState === 'complete'"
                            + " && document.querySelectorAll('#featureEnablementUnits tr').length === 13"
                            + " && document.getElementById('featureEnablementPropertyAlert').classList.contains('d-none')"
                            + " && document.getElementById('featureEnablementMasterAlert').classList.contains('d-none')",
                    Duration.ofSeconds(30)), "[adminA] 機能 13 件が DB 管理で表示される");
            // 初期状態は 13 件とも閉じている（状態の列の badge。CLOSED だけが bg-dark。feature-enablement.js の stateCell）。行数だけでは、
            // 別の状態の行が混じっても通ってしまう（独立再確認 fe-e-code P3-6）
            assertEquals(13, browserA.evaluateStrict(
                    "Array.from(document.querySelectorAll('#featureEnablementUnits tr')).filter(function(tr){"
                            + "var badge=tr.children.length>1?tr.children[1].querySelector('.badge'):null;"
                            + "return badge!==null&&badge.classList.contains('bg-dark');}).length").asInt(-1),
                    "[adminA] 13 件とも初期状態は閉じている");
            assertBusinessWords(browserA, "featureEnablementUnits", "adminA 一覧");
            Files.write(evidenceDir.resolve("01-units-initial.png"), browserA.screenshot());

            // 2. 先に開く機能が閉じている子は開けず、足りない条件を業務の言葉で出す（確定の button を出さない）
            clickAction(browserA, "featureEnablementUnits", "open", "NF03_CERTIFICATION_PII");
            assertTrue(browserA.waitForStrict(popupWith("popup.querySelector('[data-fe-condition=\"parent\"]"
                            + "[data-fe-status=\"UNSATISFIED\"]') !== null"
                            + " && getComputedStyle(popup.querySelector('.swal2-confirm')).display === 'none'"
                            + " && popup.textContent.indexOf('資格・学習・不足スキルの管理') !== -1"
                            + " && popup.textContent.indexOf('画面「機能の開放」の「機能」') !== -1"
                            + " && popup.querySelector('[data-fe-reference]') !== null"
                            + " && popup.querySelector('[data-fe-reference]').textContent.indexOf('corr-') !== -1"),
                    Duration.ofSeconds(20)), "[adminA] 子は足りない条件の案内・直す画面・番号だけが出る");
            Files.write(evidenceDir.resolve("02-missing-condition.png"), browserA.screenshot());
            browserA.evaluateStrict("document.querySelector('.swal2-popup .swal2-cancel').click(); true");
            waitPopupClosed(browserA, "adminA 案内を閉じる");

            // 3. 管理者 A が1名で NF03 を開く（理由と確認の印が無ければ送らない）
            clickAction(browserA, "featureEnablementUnits", "open", "NF03");
            assertTrue(browserA.waitForStrict(popupWith("popup.querySelector('#feOpenReason') !== null"
                            + " && popup.querySelector('#feOpenAck') !== null"),
                    Duration.ofSeconds(20)), "[adminA] 内容の確認の画面が開く");
            browserA.evaluateStrict("document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            assertTrue(browserA.waitForStrict(validationMessageShown(), Duration.ofSeconds(10)),
                    "[adminA] 理由が無ければ送らない");
            browserA.evaluateStrict("document.getElementById('feOpenReason').value='ブラウザ試験での開放'; true");
            browserA.evaluateStrict("document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            assertTrue(browserA.waitForStrict(validationMessageShown()
                            + " && document.querySelector('.swal2-validation-message').textContent.indexOf('印') !== -1",
                    Duration.ofSeconds(10)), "[adminA] 確認の印が無ければ送らない");
            assertEquals(404, getStatus(http, baseUrl + "/certification-learning-skill-gap"),
                    "確認の印を付けるまでは開かない");
            Files.write(evidenceDir.resolve("03-open-dialog.png"), browserA.screenshot());
            browserA.evaluateStrict("document.getElementById('feOpenAck').click();"
                    + "document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            assertTrue(browserA.waitForStrict(popupWith("popup.querySelector('#feOpenReason') === null"
                            + " && popup.textContent.indexOf('資格・学習・不足スキルの管理') !== -1"
                            + " && popup.classList.contains('swal2-icon-success')"),
                    Duration.ofSeconds(30)), "[adminA] 開いたことを知らせる");
            browserA.evaluateStrict("document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            waitPopupClosed(browserA, "adminA 完了の知らせを閉じる");
            assertTrue(browserA.waitForStrict(
                    "document.querySelector('#featureEnablementUnits tr[data-fe-unit=\"NF03\"] [data-fe-state=\"OPEN\"]') !== null"
                            + " && document.querySelector('#featureEnablementUnits [data-fe-action=\"close\"][data-key=\"NF03\"]') !== null",
                    Duration.ofSeconds(30)), "[adminA] 1名の操作で NF03 が使える状態になる");
            Files.write(evidenceDir.resolve("04-unit-opened.png"), browserA.screenshot());
            assertEquals(302, getStatus(http, baseUrl + "/certification-learning-skill-gap"),
                    "NF03 開放後は未認証アクセスが 404 遮断ではなく Spring Security の 302（/login）へ到達する");

            // 4. 別の管理者 B が NF03 を閉じ、即時に 404 へ戻ることを確かめる
            browserB.navigate(baseUrl + "/feature-enablement");
            assertTrue(browserB.waitForStrict(
                    "document.querySelector('#featureEnablementUnits [data-fe-action=\"close\"][data-key=\"NF03\"]') !== null",
                    Duration.ofSeconds(30)), "[adminB] NF03 の閉じる button が表示される");
            clickAction(browserB, "featureEnablementUnits", "close", "NF03");
            assertTrue(browserB.waitForStrict(popupWith("popup.querySelector('#feCloseNote') !== null"),
                    Duration.ofSeconds(20)), "[adminB] 閉じる理由の説明の欄が出る");
            browserB.evaluateStrict("document.getElementById('feCloseNote').value='ブラウザ試験での閉鎖'; true");
            confirmSwal(browserB, ".swal2-select", "MANUAL_VERIFICATION", "adminB close");
            assertTrue(browserB.waitForStrict(
                    "document.querySelector('#featureEnablementUnits tr[data-fe-unit=\"NF03\"] [data-fe-state=\"MANUALLY_CLOSED\"]') !== null"
                            + " && document.querySelector('#featureEnablementUnits tr[data-fe-unit=\"NF03\"]')"
                            + ".textContent.indexOf('管理者が閉じました') !== -1",
                    Duration.ofSeconds(30)), "[adminB] 閉じた理由を業務の言葉で出す");
            assertBusinessWords(browserB, "featureEnablementUnits", "adminB 一覧");
            assertEquals(404, getStatus(http, baseUrl + "/certification-learning-skill-gap"),
                    "NF03 手動閉鎖後は再び 404 に戻る");

            // 5. 管理者 B が1名で公開範囲を変える（未設定 → 日時は範囲を広げる変更。警告と確認の印を要する）
            browserB.evaluateStrict("document.getElementById('fe-settings-tab').click(); true");
            assertTrue(browserB.waitForStrict(
                    "document.getElementById('fe-settings-pane').classList.contains('active')"
                            + " && document.querySelector('#featureEnablementSettings [data-fe-action=\"settingChange\"]') !== null",
                    Duration.ofSeconds(20)), "[adminB] 設定の変える button が表示される");
            clickAction(browserB, "featureEnablementSettings", "settingChange", "nf02-customer-portal.visible-since");
            assertTrue(browserB.waitForStrict(popupWith("popup.querySelector('#feSettingValue') !== null"),
                    Duration.ofSeconds(20)), "[adminB] 設定の入力が開く");
            browserB.evaluateStrict("document.getElementById('feSettingValue').value='2026-11-01T09:00';"
                    + "document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            assertTrue(browserB.waitForStrict(popupWith("popup.querySelector('[data-fe-direction=\"WIDEN\"]') !== null"
                            + " && popup.querySelector('#feSettingAck') !== null"),
                    Duration.ofSeconds(20)), "[adminB] 範囲を広げる変更の警告と、変更前・変更後の値が出る");
            browserB.evaluateStrict("document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            assertTrue(browserB.waitForStrict(validationMessageShown(), Duration.ofSeconds(10)),
                    "[adminB] 理由が無ければ変えない");
            Files.write(evidenceDir.resolve("05-setting-widen.png"), browserB.screenshot());
            browserB.evaluateStrict("document.getElementById('feSettingReason').value='ブラウザ試験での設定の変更'; true");
            browserB.evaluateStrict("document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            assertTrue(browserB.waitForStrict(validationMessageShown()
                            + " && document.querySelector('.swal2-validation-message').textContent.indexOf('印') !== -1",
                    Duration.ofSeconds(10)), "[adminB] 理由だけでは変えない");
            browserB.evaluateStrict("document.getElementById('feSettingAck').click();"
                    + "document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            assertTrue(browserB.waitForStrict(
                    "document.getElementById('featureEnablementSettings').textContent.indexOf('2026-11-01 09:00') !== -1",
                    Duration.ofSeconds(30)), "[adminB] 変えた値が日本時間で表示される");
            waitPopupClosed(browserB, "adminB 設定の確認を閉じる");

            // 5-2. 取り込みを許す元のシステムの名単（1行1コード。追加・削除・形の検査）
            clickAction(browserB, "featureEnablementSettings", "settingChange", "nf06.import-admission.source-codes");
            assertTrue(browserB.waitForStrict(popupWith("popup.querySelector('#feCodeInput') !== null"),
                    Duration.ofSeconds(20)), "[adminB] 名単の入力が開く");
            browserB.evaluateStrict("document.getElementById('feCodeInput').value='9broken';"
                    + "document.getElementById('feCodeAdd').click(); true");
            assertTrue(browserB.waitForStrict(validationMessageShown(), Duration.ofSeconds(10)),
                    "[adminB] 形の違うコードを足さない");
            for (String code : new String[]{"CRM-legacy", "sfa_2"}) {
                browserB.evaluateStrict("document.getElementById('feCodeInput').value='" + code + "';"
                        + "document.getElementById('feCodeAdd').click(); true");
            }
            assertEquals("crm-legacy,sfa_2", browserB.evaluateStrict("Array.from(document.querySelectorAll("
                            + "'#feCodeRows [data-fe-code]')).map(function(e){return e.textContent;}).join(',')").asText(""),
                    "[adminB] 1行1コードで並ぶ");
            browserB.evaluateStrict("document.querySelector('#feCodeRows [data-fe-code-remove=\"sfa_2\"]').click();"
                    + "document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            assertTrue(browserB.waitForStrict(popupWith("popup.querySelector('#feSettingReason') !== null"
                            + " && popup.textContent.indexOf('crm-legacy') !== -1 && popup.textContent.indexOf('sfa_2') === -1"),
                    Duration.ofSeconds(20)), "[adminB] 変更前・変更後の名単を確かめる");
            browserB.evaluateStrict("document.getElementById('feSettingReason').value='ブラウザ試験での名単の登録';"
                    + "document.getElementById('feSettingAck').click();"
                    + "document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            assertTrue(browserB.waitForStrict(
                    "document.getElementById('featureEnablementSettings').textContent.indexOf('crm-legacy') !== -1",
                    Duration.ofSeconds(30)), "[adminB] 登録した名単が表示される");
            waitPopupClosed(browserB, "adminB 名単の確認を閉じる");

            // 5-3. 個人情報の機能の設定は、個人情報の管理者だけが値を見て変えられる（ENT-FE-C3）
            String dueDays = "nf07.dsar.due-days";
            assertTrue(browserB.waitForStrict(
                    "document.getElementById('featureEnablementSettings').textContent.indexOf("
                            + "'未設定（個人情報の管理者だけが設定できます）') !== -1"
                            + " && document.querySelector('#featureEnablementSettings [data-fe-action=\"settingChange\"]"
                            + "[data-key=\"" + dueDays + "\"]') === null",
                    Duration.ofSeconds(20)), "[adminB] 個人情報の管理者でなければ、設定済みか否かだけを出し、変える button を出さない");
            grantPrivacyAdmin(ADMIN_B);
            browserB.navigate(baseUrl + "/feature-enablement");
            assertTrue(browserB.waitForStrict("document.readyState === 'complete'"
                            + " && document.querySelectorAll('#featureEnablementUnits tr').length === 13",
                    Duration.ofSeconds(30)), "[adminB] 画面を開き直す");
            browserB.evaluateStrict("document.getElementById('fe-settings-tab').click(); true");
            assertTrue(browserB.waitForStrict(
                    "document.querySelector('#featureEnablementSettings [data-fe-action=\"settingChange\"][data-key=\""
                            + dueDays + "\"]') !== null", Duration.ofSeconds(20)), "[adminB] 個人情報の管理者は変えられる");
            clickAction(browserB, "featureEnablementSettings", "settingChange", dueDays);
            assertTrue(browserB.waitForStrict(popupWith("popup.querySelector('#feSettingValue') !== null"),
                    Duration.ofSeconds(20)), "[adminB] 日数の入力が開く");
            browserB.evaluateStrict("document.getElementById('feSettingValue').value='30';"
                    + "document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            assertTrue(browserB.waitForStrict(popupWith("popup.querySelector('#feSettingReason') !== null"
                            + " && popup.textContent.indexOf('30 日') !== -1"),
                    Duration.ofSeconds(20)), "[adminB] 変更前・変更後の日数を確かめる");
            browserB.evaluateStrict("document.getElementById('feSettingReason').value='ブラウザ試験での日数の設定';"
                    + "document.getElementById('feSettingAck').click();"
                    + "document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            assertTrue(browserB.waitForStrict(
                    "document.getElementById('featureEnablementSettings').textContent.indexOf('30 日') !== -1",
                    Duration.ofSeconds(30)), "[adminB] 設定した日数が表示される");
            waitPopupClosed(browserB, "adminB 日数の確認を閉じる");
            assertBusinessWords(browserB, "featureEnablementSettings", "adminB 設定");
            Files.write(evidenceDir.resolve("05-setting-privacy.png"), browserB.screenshot());
            browserA.navigate(baseUrl + "/feature-enablement");
            assertTrue(browserA.waitForStrict("document.readyState === 'complete'"
                            + " && document.querySelectorAll('#featureEnablementUnits tr').length === 13",
                    Duration.ofSeconds(30)), "[adminA] 画面を開き直す");
            browserA.evaluateStrict("document.getElementById('fe-settings-tab').click(); true");
            assertTrue(browserA.waitForStrict(
                    "document.getElementById('featureEnablementSettings').textContent.indexOf('設定済み（値は、個人情報の管理者だけが"
                            + "見られます）') !== -1 && document.getElementById('featureEnablementSettings').textContent.indexOf("
                            + "'30 日') === -1",
                    Duration.ofSeconds(20)), "[adminA] 個人情報の管理者でない管理者には値を出さない");
            browserA.evaluateStrict("document.getElementById('fe-events-tab').click();"
                    + "document.getElementById('featureEnablementReload').click(); true");
            assertTrue(browserA.waitForStrict(
                    "document.getElementById('featureEnablementEvents').textContent.indexOf('請求への回答の日数') !== -1"
                            + " && document.getElementById('featureEnablementEvents').textContent.indexOf("
                            + "'内容は、個人情報の管理者だけが見られます') !== -1"
                            + " && document.getElementById('featureEnablementEvents').textContent.indexOf("
                            + "'ブラウザ試験での日数の設定') === -1",
                    Duration.ofSeconds(20)), "[adminA] 履歴も値と理由を出さない");

            // 6. 履歴は機能の名前とできごとを業務の言葉で出す
            browserB.evaluateStrict("document.getElementById('fe-events-tab').click();"
                    + "document.getElementById('featureEnablementReload').click(); true");
            assertTrue(browserB.waitForStrict(
                    "document.getElementById('fe-events-pane').classList.contains('active')"
                            + " && document.getElementById('featureEnablementEvents').textContent.indexOf('資格・学習・不足スキルの管理') !== -1"
                            + " && document.getElementById('featureEnablementEvents').textContent.indexOf('顧客に見せるお問い合わせの範囲') !== -1",
                    Duration.ofSeconds(20)), "[adminB] 履歴タブに開閉と設定の変更が表示される");
            for (String reason : new String[]{"ブラウザ試験での開放", "ブラウザ試験での閉鎖", "ブラウザ試験での設定の変更",
                    "ブラウザ試験での名単の登録"}) {
                assertTrue(browserB.waitForStrict("document.getElementById('featureEnablementEvents').textContent.indexOf('"
                        + reason + "') !== -1", Duration.ofSeconds(20)), "[adminB] 理由が履歴に残る: " + reason);
            }
            assertBusinessWords(browserB, "featureEnablementEvents", "adminB 履歴");
            Files.write(evidenceDir.resolve("06-events-history.png"), browserB.screenshot());

            recordSessionChecks(browserA, evidenceDir, summary, "desktopAdminA", 1440, 900);
            recordSessionChecks(browserB, evidenceDir, summary, "desktopAdminB", 1440, 900);
        } finally {
            deleteRecursively(profileA);
            deleteRecursively(profileB);
        }

        // 7. 375px（スマートフォン幅）で履歴タブの検索パネルが折りたたまれ、開閉できることを確かめる
        try (CdpBrowser mobile = CdpBrowser.launch(chrome, profileMobile, 375, 812)) {
            mobile.setDeviceMetrics(375, 812, true, 2.0);
            login(mobile, baseUrl, ADMIN_B, PASSWORD_B, "mobile375");
            mobile.navigate(baseUrl + "/feature-enablement");
            assertTrue(mobile.waitForStrict(
                    "document.readyState === 'complete'"
                            + " && document.querySelectorAll('#featureEnablementUnits tr').length === 13",
                    Duration.ofSeconds(30)), "[mobile375] 一覧が読み込まれる");
            // 375px の開く dialog: 理由・印・button が幅に収まり、横にはみ出さず、理由が無ければ送らない。開くと一覧が使える状態になる
            clickAction(mobile, "featureEnablementUnits", "open", "NF03");
            assertTrue(mobile.waitForStrict(popupWith("popup.querySelector('#feOpenReason') !== null"
                            + " && popup.querySelector('#feOpenAck') !== null"), Duration.ofSeconds(20)),
                    "[mobile375] 内容の確認の画面が開く");
            assertEquals("", mobile.evaluateStrict("(function(){var popup=document.querySelector('.swal2-popup');"
                    + "var out=[];if(popup.scrollWidth>popup.clientWidth+1){out.push('popup');}"
                    + "['.swal2-confirm','.swal2-cancel','#feOpenReason','#feOpenAck','[data-fe-condition]'].forEach(function(s){"
                    + "popup.querySelectorAll(s).forEach(function(e){var r=e.getBoundingClientRect();"
                    + "if(r.width===0||r.left<0||r.right>window.innerWidth+1){out.push(s);}});});"
                    + "return out.join(',');})()").asText("?"), "[mobile375] 開く dialog が幅に収まる");
            mobile.evaluateStrict("document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            assertTrue(mobile.waitForStrict(validationMessageShown(), Duration.ofSeconds(10)),
                    "[mobile375] 理由が無ければ送らない");
            Files.write(evidenceDir.resolve("07-mobile375-open-dialog.png"), mobile.screenshot());
            mobile.evaluateStrict("document.getElementById('feOpenReason').value='ブラウザ試験での開放（375px）';"
                    + "document.getElementById('feOpenAck').click();"
                    + "document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            assertTrue(mobile.waitForStrict(popupWith("popup.classList.contains('swal2-icon-success')"),
                    Duration.ofSeconds(30)), "[mobile375] 開いたことを知らせる");
            mobile.evaluateStrict("document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            waitPopupClosed(mobile, "mobile375 完了の知らせを閉じる");
            assertTrue(mobile.waitForStrict("document.querySelector('#featureEnablementUnits tr[data-fe-unit=\"NF03\"] "
                    + "[data-fe-state=\"OPEN\"]') !== null", Duration.ofSeconds(30)), "[mobile375] NF03 が使える状態になる");

            mobile.evaluateStrict("document.getElementById('fe-events-tab').click(); true");
            assertTrue(mobile.waitForStrict(
                    "document.getElementById('fe-events-pane').classList.contains('active')",
                    Duration.ofSeconds(15)), "[mobile375] 履歴タブへ切り替わる");

            boolean collapsedInitially = mobile.evaluateStrict("(function(){"
                    + "var card=document.getElementById('searchForm').closest('.card');"
                    + "var body=document.getElementById('filterPanelBody');"
                    + "return card !== null && card.classList.contains('filter-card')"
                    + " && card.getAttribute('data-filter-collapsed') === 'true'"
                    + " && body !== null && window.getComputedStyle(body).display === 'none';"
                    + "})()").asBoolean(false);
            assertTrue(collapsedInitially, "[mobile375] 375px 幅では履歴検索フォーム #searchForm が初期状態で折りたたまれる");
            Files.write(evidenceDir.resolve("05-mobile375-filter-collapsed.png"), mobile.screenshot());

            mobile.evaluateStrict("document.querySelector('#fe-events-pane .filter-toggle').click(); true");
            assertTrue(mobile.waitForStrict("(function(){"
                    + "var card=document.getElementById('searchForm').closest('.card');"
                    + "var body=document.getElementById('filterPanelBody');"
                    + "return card.getAttribute('data-filter-collapsed') === 'false'"
                    + " && window.getComputedStyle(body).display !== 'none';"
                    + "})()", Duration.ofSeconds(10)), "[mobile375] 絞り込みトグルを押すと検索フォームが展開される");

            recordSessionChecks(mobile, evidenceDir, summary, "mobile375", 375, 812);
        } finally {
            deleteRecursively(profileMobile);
        }

        Files.writeString(evidenceDir.resolve("summary.json"),
                MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(summary));
    }

    /**
     * ENT-FE-C3b（P3-13）: NF07 の開く確認画面（個人情報の管理者）。条件（足りないものの案内）・設定の値・今の状態（個人情報の管理者の人数・有効な
     * 保存期間の規則の件数・副入口の状態）を業務の言葉で出し、Journal の無いこの環境では開く button を出さない。375px でも幅に収まる。
     */
    @Test
    @DisplayName("ENT-FE-C3b: 個人情報の機能の開く確認画面は、条件・設定の値・今の状態を業務の言葉で出し、条件が足りなければ開かせない")
    void privacyOpenDialogShowsConditionsSettingsAndCurrentState() throws Exception {
        Path chrome = CdpBrowser.chromeExecutable();
        assertNotNull(chrome, "Chrome実行ファイルが見つかりません");
        String baseUrl = "http://localhost:" + port;
        Path evidenceDir = Path.of("target", "browser-m-evidence", "feature-enablement");
        Files.createDirectories(evidenceDir);
        grantPrivacyAdmin(ADMIN_B);
        Long adminB = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, ADMIN_B);
        jdbc.update("INSERT INTO t_feature_enablement_setting (tenant_id, setting_key, setting_value, version, changed_by, "
                + "changed_at) VALUES ('default', 'nf07.dsar.due-days', '30', 0, ?, TIMESTAMP '2026-11-20 10:00:00')", adminB);

        Path profile = Files.createTempDirectory("chrome-profile-fe-privacy-");
        try (CdpBrowser browser = CdpBrowser.launch(chrome, profile, 1440, 900)) {
            login(browser, baseUrl, ADMIN_B, PASSWORD_B, "privacyAdmin");
            browser.navigate(baseUrl + "/feature-enablement");
            assertTrue(browser.waitForStrict("document.readyState === 'complete'"
                            + " && document.querySelectorAll('#featureEnablementUnits tr').length === 13",
                    Duration.ofSeconds(30)), "[privacyAdmin] 一覧が読み込まれる");

            clickAction(browser, "featureEnablementUnits", "open", "NF07_RETENTION");
            assertTrue(browser.waitForStrict(popupWith("popup.querySelector('[data-fe-information]') !== null"
                            + " && popup.textContent.indexOf('個人情報の保存期間と保全') !== -1"
                            + " && popup.querySelector('[data-fe-condition]') !== null"), Duration.ofSeconds(20)),
                    "[privacyAdmin] 保持・保全の確認画面に条件と今の状態が出る");
            for (String expected : new String[]{"個人情報の管理者", "2 名以上が必要です", "有効な保存期間の規則", "「保全の開始」",
                    "「保全の解除」", "「保存期間の規則の登録」"}) {
                assertTrue(browser.evaluateStrict("document.querySelector('.swal2-popup [data-fe-information]').textContent"
                        + ".indexOf('" + expected + "') !== -1").asBoolean(false), "[privacyAdmin] 今の状態: " + expected);
            }
            assertTrue(browser.evaluateStrict("document.querySelector('.swal2-popup #feOpenReason') === null"
                            + " && document.querySelector('.swal2-popup [data-fe-condition=\"journalNotConfigured\"]') !== null")
                    .asBoolean(false), "[privacyAdmin] Journal の無いこの環境では開けず、足りない条件を出す");
            assertPopupBusinessWords(browser, "保持・保全の確認画面");
            Files.write(evidenceDir.resolve("08-privacy-retention-open.png"), browser.screenshot());
            browser.setDeviceMetrics(375, 812, true, 2.0);
            assertEquals("", browser.evaluateStrict("(function(){var popup=document.querySelector('.swal2-popup');"
                    + "return popup.scrollWidth>popup.clientWidth+1?'popup':'';})()").asText("?"),
                    "[privacyAdmin] 375px でも確認画面が幅に収まる");
            Files.write(evidenceDir.resolve("09-privacy-retention-open-375.png"), browser.screenshot());
            browser.setDeviceMetrics(1440, 900, false, 1.0);
            browser.evaluateStrict("document.querySelector('.swal2-popup .swal2-cancel').click(); true");
            waitPopupClosed(browser, "privacyAdmin 保持・保全の確認を閉じる");

            clickAction(browser, "featureEnablementUnits", "open", "NF07_DSAR");
            assertTrue(browser.waitForStrict(popupWith("popup.querySelector('[data-fe-information]') !== null"
                            + " && popup.textContent.indexOf('本人からの開示・訂正・削除の請求') !== -1"
                            + " && popup.textContent.indexOf('請求への回答の日数: 30 日') !== -1"), Duration.ofSeconds(20)),
                    "[privacyAdmin] 本人の請求の確認画面に設定の値が出る");
            for (String expected : new String[]{"開示する資料を保存する期間", "本人確認の手順書", "画面「機能の開放」の「設定」"}) {
                assertTrue(browser.evaluateStrict("document.querySelector('.swal2-popup').textContent.indexOf('" + expected
                        + "') !== -1").asBoolean(false), "[privacyAdmin] 足りない設定の案内: " + expected);
            }
            assertPopupBusinessWords(browser, "本人の請求の確認画面");
            Files.write(evidenceDir.resolve("10-privacy-dsar-open.png"), browser.screenshot());
        } finally {
            deleteRecursively(profile);
        }
    }

    /**
     * ENT-FE-C4（c12b P3-12）: 外部システムとの接続（送信）の開く確認画面と履歴。条件の成否（鍵・法人・送信の停止の記録）は本 test の対象外の
     * ため、内容の確認と開く操作の応答だけを差し替える（一覧・履歴は本物の API。履歴の行は DB に入れる）。
     */
    @Test
    @DisplayName("ENT-FE-C4: 外部システムとの接続の確認画面は接続の内容を出し、内容を確かめた印が無ければ送らず、確かめた内容は履歴に出る")
    void connectionOpenDialogShowsConfigurationAndHistory() throws Exception {
        Path chrome = CdpBrowser.chromeExecutable();
        assertNotNull(chrome, "Chrome実行ファイルが見つかりません");
        String baseUrl = "http://localhost:" + port;
        Path evidenceDir = Path.of("target", "browser-m-evidence", "feature-enablement");
        Files.createDirectories(evidenceDir);
        ObjectNode summary = MAPPER.createObjectNode();
        Long adminA = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, ADMIN_A);
        for (int part = 1; part <= 2; part++) {
            jdbc.update("INSERT INTO t_feature_enablement_event (tenant_id, subject_type, subject_key, subject_id, event_type, "
                    + "condition_summary, actor_type, actor_user_id, generation, occurred_at) VALUES ('default', 'FEATURE', "
                    + "'NF05_OUTBOUND', 1, 'OPENED_CONFIGURATION', ?, 'USER', ?, 1, TIMESTAMP '2026-11-20 10:00:00')",
                    "{\"part\":" + part + ",\"parts\":2,\"items\":" + (part == 1
                            ? "{\"sendMode\":[\"HTTPS\"],\"destinations\":[\"hooks.partner-a.example:443\"]}"
                            : "{\"destinations\":[\"hooks.partner-b.example:443\"],\"batchSize\":[\"32\"]}") + "}", adminA);
        }
        String preview = "{\"allowed\":true,\"openable\":true,\"restartRequired\":true,\"version\":-1,"
                + "\"operationFingerprint\":\"f\",\"evaluation\":{\"checks\":[]},\"children\":[],\"settings\":[],"
                + "\"information\":[],\"subgates\":[],\"configurationRequired\":true,\"reference\":null,\"configuration\":["
                + "{\"key\":\"environmentId\",\"values\":[\"partner-env-1\"]},{\"key\":\"sendMode\",\"values\":[\"HTTPS\"]},"
                + "{\"key\":\"destinations\",\"values\":[\"hooks.partner-a.example:443\",\"hooks.partner-b.example:443\"]},"
                + "{\"key\":\"certificateDigest\",\"values\":[\"" + "a".repeat(64) + "\"]},"
                + "{\"key\":\"trustedProxies\",\"values\":[]}]}";
        Path profile = Files.createTempDirectory("chrome-profile-fe-connection-");
        try (CdpBrowser browser = CdpBrowser.launch(chrome, profile, 1440, 900)) {
            login(browser, baseUrl, ADMIN_A, PASSWORD_A, "connection");
            browser.navigate(baseUrl + "/feature-enablement");
            assertTrue(browser.waitForStrict("document.readyState === 'complete'"
                            + " && document.querySelectorAll('#featureEnablementUnits tr').length === 13",
                    Duration.ofSeconds(30)), "[connection] 一覧が読み込まれる");
            browser.evaluateStrict("(function(){window.__feOpenBody=null;var real=$.ajax;"
                    + "$.ajax=function(o){var url=o&&o.url?String(o.url):'';"
                    + "if(url.endsWith('/units/NF05_OUTBOUND/open-preview')){"
                    + "return $.Deferred().resolve({code:200,data:" + preview + "}).promise();}"
                    + "if(url.endsWith('/units/NF05_OUTBOUND/open')){window.__feOpenBody=o.data;"
                    + "return $.Deferred().resolve({code:200,data:{state:'OPEN_PENDING_RESTART',version:0}}).promise();}"
                    + "return real.apply($,arguments);};return true;})()");

            browser.setDeviceMetrics(375, 812, true, 2.0);
            clickAction(browser, "featureEnablementUnits", "open", "NF05_OUTBOUND");
            assertTrue(browser.waitForStrict(popupWith("popup.querySelector('#feOpenConfigurationAck') !== null"
                            + " && popup.querySelector('[data-fe-configuration]') !== null"), Duration.ofSeconds(20)),
                    "[connection] 確認画面に接続の内容と確かめた印が出る");
            for (String expected : new String[]{"この環境の識別名", "partner-env-1", "送信先（ホスト名とポート番号）",
                    "hooks.partner-a.example:443", "hooks.partner-b.example:443", "証明書の保管庫の要約（SHA-256）", "（なし）"}) {
                assertTrue(browser.evaluateStrict("document.querySelector('.swal2-popup [data-fe-configuration]').textContent"
                        + ".indexOf('" + expected + "') !== -1").asBoolean(false), "[connection] 接続の内容: " + expected);
            }
            assertEquals("", browser.evaluateStrict("(function(){var popup=document.querySelector('.swal2-popup');"
                    + "return popup.scrollWidth>popup.clientWidth+1?'popup':'';})()").asText("?"),
                    "[connection] 375px でも確認画面が幅に収まる（長い要約は折り返す）");
            assertPopupBusinessWords(browser, "接続の確認画面");
            Files.write(evidenceDir.resolve("11-connection-open-375.png"), browser.screenshot());
            browser.setDeviceMetrics(1440, 900, false, 1.0);

            browser.evaluateStrict("document.getElementById('feOpenReason').value='ブラウザ試験での接続の開放';"
                    + "document.getElementById('feOpenAck').click();"
                    + "document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            assertTrue(browser.waitForStrict(validationMessageShown(), Duration.ofSeconds(10)),
                    "[connection] 内容を確かめた印が無ければ送らない");
            assertTrue(browser.evaluateStrict("window.__feOpenBody === null").asBoolean(false), "[connection] まだ送っていない");
            browser.evaluateStrict("document.getElementById('feOpenConfigurationAck').click();"
                    + "document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            assertTrue(browser.waitForStrict("window.__feOpenBody !== null", Duration.ofSeconds(10)), "[connection] 送る");
            JsonNode body = MAPPER.readTree(browser.evaluateStrict("window.__feOpenBody").asText());
            assertTrue(body.path("acknowledged").asBoolean(false) && body.path("configurationAcknowledged").asBoolean(false),
                    "[connection] 2つの印を送る: " + body);
            assertTrue(browser.waitForStrict(popupWith("popup.classList.contains('swal2-icon-success')"
                    + " && popup.textContent.indexOf('再起動') !== -1"), Duration.ofSeconds(20)),
                    "[connection] 次の再起動で使えるようになることを知らせる");
            browser.evaluateStrict("document.querySelector('.swal2-popup .swal2-confirm').click(); true");
            waitPopupClosed(browser, "connection 完了の知らせを閉じる");

            browser.evaluateStrict("document.getElementById('fe-events-tab').click();"
                    + "document.getElementById('featureEnablementReload').click(); true");
            assertTrue(browser.waitForStrict("(function(){var text=document.getElementById('featureEnablementEvents').textContent;"
                    + "return ['hooks.partner-a.example:443','hooks.partner-b.example:443','送信先（ホスト名とポート番号）',"
                    + "'一度に送る件数'].every(function(s){return text.indexOf(s)!==-1;});})()", Duration.ofSeconds(20)),
                    "[connection] 確かめた接続の内容が、分けた行の両方で履歴に出る");
            assertBusinessWords(browser, "featureEnablementEvents", "connection 履歴");
            Files.write(evidenceDir.resolve("12-connection-history.png"), browser.screenshot());
            recordSessionChecks(browser, evidenceDir, summary, "connection", 1440, 900);
        } finally {
            deleteRecursively(profile);
        }
        Files.writeString(evidenceDir.resolve("connection-summary.json"),
                MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(summary));
    }

    /** dialog の文字に内部の key・code が出ていないこと。 */
    private static void assertPopupBusinessWords(CdpBrowser browser, String step) throws Exception {
        assertEquals("", browser.evaluateStrict("(function(){var m=document.querySelector('.swal2-popup').textContent.match("
                + INTERNAL_WORDS + ");return m===null?'':m[0];})()").asText("?"), "[" + step + "] 内部の key・code を出さない");
    }

    /** 表の行の操作の button を押す。 */
    private static void clickAction(CdpBrowser browser, String bodyId, String action, String key) throws Exception {
        browser.evaluateStrict("document.querySelector('#" + bodyId + " [data-fe-action=\"" + action + "\"][data-key=\"" + key
                + "\"]').click(); true");
    }

    /** 表示中（閉じる animation の最中でない）の dialog が条件を満たすことの式。 */
    private static String popupWith(String condition) {
        return "(function(){var popup=document.querySelector('.swal2-popup');"
                + "if(popup===null||popup.classList.contains('swal2-hide')||popup.classList.contains('swal2-toast')"
                + "||getComputedStyle(popup).display==='none'){return false;}"
                + "return " + condition + ";})()";
    }

    /** dialog の入力の検査の文が出ていることの式。 */
    private static String validationMessageShown() {
        return "(function(){var m=document.querySelector('.swal2-popup .swal2-validation-message');"
                + "return m!==null&&getComputedStyle(m).display!=='none';})()";
    }

    /** dialog が閉じるのを待つ（toast は別の部品か、dialog ではない）。 */
    private static void waitPopupClosed(CdpBrowser browser, String step) throws Exception {
        assertTrue(browser.waitForStrict("document.querySelector('.swal2-popup:not(.swal2-toast)') === null",
                Duration.ofSeconds(15)), "[" + step + "] dialog が閉じる");
    }

    /** 表の文字に内部の key・code が出ていないこと（ENT-FE-C1。requirements §2 の D-13）。 */
    private static void assertBusinessWords(CdpBrowser browser, String elementId, String step) throws Exception {
        assertEquals("", browser.evaluateStrict("(function(){var m=document.getElementById('" + elementId
                + "').textContent.match(" + INTERNAL_WORDS + ");return m===null?'':m[0];})()").asText("?"),
                "[" + step + "] 内部の key・code を出さない");
    }

    /**
     * SweetAlert2 の dialog が開くのを待ち、入力して確定する。
     *
     * <p>待つ条件（独立再確認 fe-e-code P3-6）: popup が表示されていて閉じる animation の最中でなく（{@code swal2-hide}）、対象の入力が
     * 表示されていること。SweetAlert2 の popup は全ての種類の入力要素（{@code .swal2-textarea}・{@code .swal2-select} 等）を常に持ち、
     * 使わないものを {@code display:none} にしているだけなので、要素の有無では dialog の種類を区別できない。直前の dialog が閉じる
     * animation の間に次の dialog を待つと、古い popup で条件が成立してしまう（「閉じる」は GET の後に dialog を開く）。
     */
    private static void confirmSwal(CdpBrowser browser, String inputSelector, String value, String step) throws Exception {
        String waitExpr = "(function(){"
                + "var popup=document.querySelector('.swal2-popup');"
                + "if(popup===null||popup.classList.contains('swal2-hide')||getComputedStyle(popup).display==='none'){return false;}"
                + "if(popup.querySelector('.swal2-confirm')===null){return false;}"
                + (inputSelector != null
                ? "var input=popup.querySelector('" + inputSelector + "');"
                + "return input!==null&&getComputedStyle(input).display!=='none';"
                : "return true;")
                + "})()";
        assertTrue(browser.waitForStrict(waitExpr, Duration.ofSeconds(15)), "[" + step + "] SweetAlert2 ダイアログが開く");
        if (inputSelector != null && value != null) {
            browser.evaluateStrict("(function(){"
                    + "var el=document.querySelector('.swal2-popup " + inputSelector + "');"
                    + "el.value='" + value + "';"
                    + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                    + "el.dispatchEvent(new Event('change',{bubbles:true}));"
                    + "return true;})()");
        }
        browser.evaluateStrict("document.querySelector('.swal2-popup .swal2-confirm').click(); true");
    }

    private static void login(CdpBrowser browser, String baseUrl, String username, String password, String label)
            throws Exception {
        browser.navigate(baseUrl + "/login");
        assertTrue(browser.waitFor(
                "document.querySelector('#username') !== null || document.querySelector('input[name=username]') !== null",
                Duration.ofSeconds(30)), "[" + label + "] login form");
        browser.evaluateStrict("(function(){"
                + "var u=document.querySelector('#username')||document.querySelector('input[name=username]');"
                + "var p=document.querySelector('#password')||document.querySelector('input[name=password]');"
                + "u.value='" + username + "';p.value='" + password + "';"
                + "document.querySelector('form').submit();"
                + "return true;})()");
        assertTrue(browser.waitFor("window.location.pathname !== '/login'", Duration.ofSeconds(30)),
                "[" + label + "] login redirect");
    }

    private static void recordSessionChecks(CdpBrowser browser, Path evidenceDir, ObjectNode summary,
                                            String name, int width, int height) throws Exception {
        boolean horizontalOverflow = browser.evaluateStrict(
                "document.documentElement.scrollWidth > window.innerWidth").asBoolean(true);
        long errors = browser.consoleEvents().stream().filter(FeatureEnablementScreenBrowserTest::isError).count();
        StringBuilder consoleLog = new StringBuilder();
        for (JsonNode event : browser.consoleEvents()) {
            consoleLog.append(event.toString()).append('\n');
        }
        Files.writeString(evidenceDir.resolve(name + "-console.txt"), consoleLog.toString());
        ObjectNode node = MAPPER.createObjectNode();
        node.put("width", width);
        node.put("height", height);
        node.put("consoleErrors", errors);
        node.put("horizontalOverflow", horizontalOverflow);
        summary.set(name, node);
        assertFalse(horizontalOverflow, "[" + name + "] 横方向の overflow が発生しないこと");
        assertEquals(0L, errors, "[" + name + "] ブラウザ console error が 0 件であること: " + consoleLog);
    }

    private static boolean isError(JsonNode event) {
        String type = event.path("params").path("type").asText("");
        String level = event.path("params").path("entry").path("level").asText("");
        return "error".equals(type) || "error".equals(level);
    }

    private static int getStatus(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url))
                        .header("Accept", "text/html")
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private void ensureAdminUser(String username, String password, String realName) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE username = ?", Integer.class, username);
        if (count == null || count == 0) {
            jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                    + "password_change_required, deleted_flag) VALUES ('default', ?, ?, ?, '管理者', 1, 0, 0, 0)",
                    username, password, realName);
        }
    }

    /** 個人情報の管理者のグループに入れる（グループが無ければ作る）。 */
    private void grantPrivacyAdmin(String username) {
        Integer groups = jdbc.queryForObject("SELECT COUNT(*) FROM m_permission_group WHERE tenant_id = 'default' "
                + "AND group_key = 'privacy-admin' AND deleted_flag = 0", Integer.class);
        if (groups == null || groups == 0) {
            jdbc.update("INSERT INTO m_permission_group (tenant_id, group_key, group_name, enabled, deleted_flag) "
                    + "VALUES ('default', 'privacy-admin', 'privacy-admin', 1, 0)");
        }
        jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_by, deleted_flag) "
                + "SELECT 'default', u.id, g.id, 1, 0 FROM sys_user u, m_permission_group g WHERE u.username = ? "
                + "AND g.tenant_id = 'default' AND g.group_key = 'privacy-admin' AND g.deleted_flag = 0", username);
    }

    private void cleanFeatureEnablementTables() {
        jdbc.update("DELETE FROM t_user_permission_group WHERE user_id IN (SELECT id FROM sys_user WHERE username = ?)", ADMIN_B);
        jdbc.update("DELETE FROM t_feature_enablement_state");
        jdbc.update("DELETE FROM t_feature_enablement_setting");
        jdbc.update("DELETE FROM t_feature_enablement_event");
        jdbc.update("DELETE FROM t_feature_enablement_generation");
    }

    private static Path createTempUploadDir() {
        try {
            return Files.createTempDirectory("fe-browser-uploads-");
        } catch (Exception e) {
            throw new IllegalStateException("一時 upload directory を作成できません", e);
        }
    }

    private static void deleteRecursively(Path directory) {
        if (directory == null || !Files.exists(directory)) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception ignored) {
                    // Windows での Chrome プロセス終了直後のロックは best effort で片付ける
                }
            });
        } catch (Exception ignored) {
            // best effort
        }
    }
}
