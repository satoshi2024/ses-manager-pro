package com.ses.config.feature;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.result.ApiResult;
import com.ses.controller.CustomErrorController;
import jakarta.servlet.RequestDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.ui.ExtendedModelMap;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.ses.config.feature.FeatureSwitchTestSupport.allOff;
import static com.ses.config.feature.FeatureSwitchTestSupport.allOn;
import static com.ses.config.feature.FeatureSwitchTestSupport.disabledOnly;
import static com.ses.config.feature.FeatureSwitchTestSupport.enabledOnly;
import static com.ses.config.feature.FeatureSwitchTestSupport.isSelfOrDescendant;
import static com.ses.config.feature.FeatureSwitchTestSupport.lineage;
import static com.ses.config.feature.FeatureSwitchTestSupport.provider;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 機能スイッチfilterの遮断・素通し・独立性をServlet単体で検証する（DB・Docker不要）。
 */
class FeatureSwitchFilterTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** 顧客ポータルの問い合わせAPI（{@code PortalCustomerServiceDeskApiController} の全入口の代表）。 */
    private static final List<String> PORTAL_SERVICE_DESK_APIS = List.of(
            "/api/portal/customer/service-desk/requests",
            "/api/portal/customer/service-desk/requests/5",
            "/api/portal/customer/service-desk/requests/5/comments",
            "/api/portal/customer/service-desk/requests/5/csat",
            "/api/portal/customer/service-desk/requests/5/attachments",
            "/api/portal/customer/service-desk/requests/5/attachments/8/download");

    /** 各機能の代表的なAPI入口（内部・本人・portal・管理者専用を含む）。11機能を超えるため Map.ofEntries にする。 */
    private static final Map<Feature, List<String>> API_SAMPLES = Map.ofEntries(
            // 二者確認のAPIも親のNF-01に属する（親OFFで404。子だけOFFならfilterは通し、service層が400にする）
            Map.entry(Feature.NF01, List.of("/api/lifecycle/cases", "/api/lifecycle/templates/3",
                    "/api/my/lifecycle/tasks/pending", "/api/lifecycle/tasks/5/dual-confirmation/submissions",
                    "/api/my/lifecycle/tasks/5/dual-confirmation")),
            // 二者確認の子スイッチはURLを遮断しない
            Map.entry(Feature.NF01_DUAL_CONFIRMATION, List.of()),
            Map.entry(Feature.NF02, List.of("/api/service-desk/requests", "/api/service-desk/health/snapshots",
                    "/api/customer-success/health/9", "/api/customer-success/qbrs")),
            // 顧客ポータルの問い合わせ（起票・一覧・返信・CSAT・添付）はNF-02の子スイッチで遮断する
            Map.entry(Feature.NF02_CUSTOMER_PORTAL, PORTAL_SERVICE_DESK_APIS),
            Map.entry(Feature.NF03, List.of("/api/certification-learning-gap/count",
                    "/api/certification-learning-gap/export",
                    "/api/my/certification-learning-gap/learning-plans")),
            // 資格番号の子スイッチはURLを遮断しない（service層で資格番号の入力だけを拒否する）
            Map.entry(Feature.NF03_CERTIFICATION_PII, List.of()),
            // NF-04はAPIを遮断しない（日次入力queueと下書き復元は常時有効）
            Map.entry(Feature.NF04, List.of()),
            // NF-05 は FeatureSwitchFilter で遮断しない（inbound の 404 は ExternalApiDisabledFilter。機能の開放の開放単位。design §3.4）
            Map.entry(Feature.NF05_INBOUND, List.of()),
            Map.entry(Feature.NF05_OUTBOUND, List.of()),
            // NF-06は取込センターAPI（upload・検証・preview・error export・source/mapping管理）
            Map.entry(Feature.NF06, List.of("/api/import-center/uploads", "/api/import-center/jobs/5/validations",
                    "/api/import-center/jobs/5/preview", "/api/import-center/sources/2/mappings")),
            // NF-07 保持・保全は policy説明API（W3-14）、catalog API（F2）、hold API（A1H-1）を持つ
            Map.entry(Feature.NF07_RETENTION, List.of("/api/privacy/policies", "/api/privacy/policies/3",
                    "/api/privacy/policies/evaluate", "/api/privacy/catalog", "/api/privacy/holds",
                    "/api/privacy/holds/x/release")),
            // NF-07 DSAR（A2a の受付〜SCOPED。A2b の承認・package の入口も同じ prefix の配下で遮断する）
            Map.entry(Feature.NF07_DSAR, List.of("/api/privacy/dsar", "/api/privacy/dsar/3",
                    "/api/privacy/dsar/3/identity", "/api/privacy/dsar/3/candidates/5", "/api/privacy/dsar/3/scope",
                    "/api/privacy/dsar/3/package/download")),
            Map.entry(Feature.NF10, List.of("/api/management-reports/runs",
                    "/api/management-reports/schedules/7/enable")));

    /**
     * 画面を持たずAPIだけを遮断する最上位の機能（API先行。画面prefixは画面を追加するbatchで登録する）。
     * NF07_RETENTION は A1H-1 で hold 画面（{@code /privacy/holds}）を登録したため外した（{@code /privacy} 自体は登録しない）。
     * NF-05 の2件（機能の開放の開放単位）は画面も API も遮断表に持たない（既存の画面・API を巻き込まないことだけを確かめる）。
     */
    private static final Set<Feature> API_ONLY_TOP_LEVEL = Set.of(Feature.NF05_INBOUND, Feature.NF05_OUTBOUND);

    /** 各機能の代表的な画面・静的入口。 */
    private static final Map<Feature, List<String>> PAGE_SAMPLES = Map.ofEntries(
            Map.entry(Feature.NF01, List.of("/lifecycle", "/lifecycle/12", "/lifecycle/templates", "/my/lifecycle")),
            Map.entry(Feature.NF01_DUAL_CONFIRMATION, List.of()),
            Map.entry(Feature.NF02, List.of("/service-desk/requests", "/service-desk/requests/4",
                    "/customer-success/health", "/service-desk/health")),
            // portal画面（/portal/customer）は検収・請求等と共用のため遮断せず、問い合わせタブだけをtemplateで隠す
            Map.entry(Feature.NF02_CUSTOMER_PORTAL, List.of()),
            Map.entry(Feature.NF03, List.of("/certification-learning-skill-gap", "/my/certification-learning-skill-gap")),
            Map.entry(Feature.NF03_CERTIFICATION_PII, List.of()),
            Map.entry(Feature.NF04, List.of("/service-worker.js", "/manifest.webmanifest")),
            Map.entry(Feature.NF05_INBOUND, List.of()),
            Map.entry(Feature.NF05_OUTBOUND, List.of()),
            // NF-06の画面（取込センター、W3-12）
            Map.entry(Feature.NF06, List.of("/import-center")),
            // NF-07 の hold 画面（A1H-1）
            Map.entry(Feature.NF07_RETENTION, List.of("/privacy/holds")),
            // NF-07 の DSAR 画面（A2a: 一覧・受付と詳細）
            Map.entry(Feature.NF07_DSAR, List.of("/privacy/dsar", "/privacy/dsar/3")),
            Map.entry(Feature.NF10, List.of("/management-reports")));

    /** 画面URLを持たない子スイッチ → 子をOFFにしても遮断してはならない埋込み先の画面。 */
    private static final Map<Feature, List<String>> CHILD_HOST_PAGES = Map.of(
            Feature.NF01_DUAL_CONFIRMATION, List.of("/lifecycle/12", "/my/lifecycle"),
            Feature.NF02_CUSTOMER_PORTAL, List.of("/portal/customer", "/service-desk/requests"),
            Feature.NF03_CERTIFICATION_PII, List.of("/my/certification-learning-skill-gap",
                    "/certification-learning-skill-gap"));

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @EnumSource(value = Feature.class, names = {"NF04", "NF03_CERTIFICATION_PII", "NF01_DUAL_CONFIRMATION",
            "NF05_INBOUND", "NF05_OUTBOUND"},
            mode = EnumSource.Mode.EXCLUDE)
    void OFFの機能のAPIはCustomErrorControllerと同じApiResult形式の404になる(Feature feature) throws Exception {
        assertThat(API_SAMPLES.get(feature)).as("代表APIが空振りしないこと").isNotEmpty();
        FeatureSwitchFilter filter = filter(disabledOnly(feature));

        for (String uri : API_SAMPLES.get(feature)) {
            for (String method : List.of("GET", "POST", "DELETE")) {
                MockHttpServletResponse response = new MockHttpServletResponse();
                MockFilterChain chain = new MockFilterChain();

                filter.doFilter(new MockHttpServletRequest(method, uri), response, chain);

                assertThat(chain.getRequest()).as("%s %s はcontrollerへ到達しない", method, uri).isNull();
                assertThat(response.getStatus()).as(uri).isEqualTo(404);
                assertThat(response.getContentType()).startsWith("application/json");
                assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
                JsonNode body = JSON.readTree(response.getContentAsString());
                assertThat(body.get("code").asInt()).isEqualTo(404);
                assertThat(body.get("message").asText()).isEqualTo(FeatureSwitchFilter.NOT_FOUND_MESSAGE);
                assertThat(body.get("data").isNull()).isTrue();
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Feature.class)
    void OFFの機能の画面と静的入口は統一エラーページへ委ねる404になる(Feature feature) throws Exception {
        FeatureSwitchFilter filter = filter(disabledOnly(feature));

        if (API_ONLY_TOP_LEVEL.contains(feature)) {
            // API先行・APIだけの最上位機能は画面・静的入口を遮断表に持たない（/privacy 自体も登録しない）。
            // 既存画面を巻き込んで遮断しないことだけを確認する。
            assertThat(PAGE_SAMPLES.get(feature)).isEmpty();
            assertThat(feature.pagePrefixes()).as("%s の画面prefix", feature).isEmpty();
            assertThat(feature.exactPaths()).as("%s の静的入口", feature).isEmpty();
            assertPassesThrough(filter, "GET", "/dashboard");
            assertPassesThrough(filter, "GET", "/import-center-like");
            assertPassesThrough(filter, "GET", "/privacy");
            return;
        }
        if (PAGE_SAMPLES.get(feature).isEmpty()) {
            // 画面URLを持たないのは子スイッチだけ。子をOFFにしても、子が埋め込まれた画面のURLは遮断しない
            // （portal画面は他のタブと共用、本人画面は非PII部分を使う。表示制御はtemplate側）。
            assertThat(feature.isTopLevel()).as("%s は画面入口を持つべき最上位の機能", feature).isFalse();
            assertThat(CHILD_HOST_PAGES.get(feature)).as("%s の埋込み先画面", feature).isNotEmpty();
            for (String uri : CHILD_HOST_PAGES.get(feature)) {
                assertPassesThrough(filter, "GET", uri);
            }
            return;
        }
        for (String uri : PAGE_SAMPLES.get(feature)) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            filter.doFilter(new MockHttpServletRequest("GET", uri), response, chain);

            assertThat(chain.getRequest()).as(uri).isNull();
            assertThat(response.getStatus()).as(uri).isEqualTo(404);
            // sendErrorのためbodyは書かず、error dispatch（CustomErrorController）に描画を任せる。
            assertThat(response.isCommitted()).isTrue();
            assertThat(response.getContentAsString()).isEmpty();
            assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        }
    }

    @ParameterizedTest
    @EnumSource(Feature.class)
    void 機能スイッチは互いに独立しOFFにした機能とその子だけを遮断する(Feature disabled) throws Exception {
        FeatureSwitchFilter filter = filter(disabledOnly(disabled));

        for (Feature other : Feature.values()) {
            for (String uri : samples(other)) {
                if (isSelfOrDescendant(other, disabled)) {
                    // 親をOFFにすると子の入口も遮断される（子の設定値がONでも迂回できない）。
                    assertBlocked(filter, uri);
                } else {
                    assertPassesThrough(filter, "GET", uri);
                }
            }
        }
        // 逆に、この機能（子なら親も）だけONにすると、それ以外は全て遮断され、この機能と親だけ通る。
        Set<Feature> lineage = lineage(disabled);
        FeatureSwitchFilter onlyThis = filter(enabledOnly(lineage.toArray(Feature[]::new)));
        for (Feature other : Feature.values()) {
            for (String uri : samples(other)) {
                if (lineage.contains(other)) {
                    assertPassesThrough(onlyThis, "GET", uri);
                } else {
                    assertBlocked(onlyThis, uri);
                }
            }
        }
    }

    @Test
    void NF02がONでも顧客ポータルの子スイッチがOFFならportalの問い合わせAPIだけを遮断する() throws Exception {
        FeatureSwitches switches = disabledOnly(Feature.NF02_CUSTOMER_PORTAL);
        FeatureSwitchFilter filter = filter(switches);

        assertThat(switches.isEnabled(Feature.NF02)).isTrue();
        assertThat(switches.isEnabled(Feature.NF02_CUSTOMER_PORTAL)).isFalse();
        assertThat(switches.disabledKeys()).containsExactly("nf02-customer-portal");
        for (String uri : PORTAL_SERVICE_DESK_APIS) {
            for (String method : List.of("GET", "POST")) {
                MockHttpServletResponse response = new MockHttpServletResponse();
                MockFilterChain chain = new MockFilterChain();

                filter.doFilter(new MockHttpServletRequest(method, uri), response, chain);

                assertThat(chain.getRequest()).as("%s %s はcontrollerへ到達しない", method, uri).isNull();
                assertThat(response.getStatus()).as(uri).isEqualTo(404);
                assertThat(response.getContentType()).startsWith("application/json");
                assertThat(JSON.readTree(response.getContentAsString()).get("message").asText())
                        .isEqualTo(FeatureSwitchFilter.NOT_FOUND_MESSAGE);
            }
        }
        // 表記ゆれでも子スイッチの遮断を迂回できない。
        for (String uri : List.of("/api/portal/customer/service%2Ddesk/requests",
                "/api/portal/customer//service-desk/requests", "/api/portal/customer/service-desk;x=1/requests",
                "/api/portal/customer/service-desk")) {
            assertBlocked(filter, uri);
        }
        // 内部サービスデスク・顧客ヘルス・QBRと、portalの他タブ（検収・請求等）は従来どおり通す。
        for (String uri : List.of("/api/service-desk/requests", "/api/service-desk/requests/5/comments",
                "/service-desk/requests", "/customer-success/health", "/api/customer-success/qbrs",
                "/portal/customer", "/api/portal/customer/invoices", "/api/portal/customer/service-desk-guide")) {
            assertPassesThrough(filter, "POST", uri);
        }
    }

    @Test
    void NF02がOFFなら顧客ポータルの子スイッチをONにしても問い合わせAPIは遮断される() throws Exception {
        FeatureSwitches childOnly = enabledOnly(Feature.NF02_CUSTOMER_PORTAL);
        FeatureSwitchFilter filter = filter(childOnly);

        assertThat(childOnly.isEnabled(Feature.NF02_CUSTOMER_PORTAL)).isFalse();
        for (String uri : PORTAL_SERVICE_DESK_APIS) {
            assertBlocked(filter, uri);
        }
        assertBlocked(filter, "/api/service-desk/requests");
        // 両方ONにして初めてportalの問い合わせAPIが通る。
        FeatureSwitchFilter both = filter(enabledOnly(Feature.NF02, Feature.NF02_CUSTOMER_PORTAL));
        for (String uri : PORTAL_SERVICE_DESK_APIS) {
            assertPassesThrough(both, "POST", uri);
        }
    }

    @Test
    void 資格番号の子スイッチはURLを遮断せずNF03の入口はNF03本体のスイッチだけに従う() throws Exception {
        FeatureSwitchFilter piiOff = filter(disabledOnly(Feature.NF03_CERTIFICATION_PII));

        for (String uri : samples(Feature.NF03)) {
            assertPassesThrough(piiOff, "POST", uri);
        }
        assertPassesThrough(piiOff, "POST", "/api/my/certification-learning-gap/certifications");
        assertPassesThrough(piiOff, "POST", "/api/my/certification-learning-gap/certifications/3/resubmit");
    }

    @Test
    void 全機能ONでは全ての入口が素通しになる() throws Exception {
        FeatureSwitchFilter filter = filter(allOn());

        for (Feature feature : Feature.values()) {
            for (String uri : samples(feature)) {
                assertPassesThrough(filter, "POST", uri);
            }
        }
    }

    @Test
    void 管理者でも未認証でもOFFの機能は同じ404になり迂回できない() throws Exception {
        FeatureSwitchFilter filter = filter(allOff());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "admin", null, List.of(new SimpleGrantedAuthority("ROLE_管理者"))));

        MockHttpServletResponse asAdmin = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", "/api/lifecycle/cases"), asAdmin, new MockFilterChain());
        SecurityContextHolder.clearContext();
        MockHttpServletResponse anonymous = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", "/api/lifecycle/cases"), anonymous, new MockFilterChain());

        assertThat(asAdmin.getStatus()).isEqualTo(404);
        assertThat(anonymous.getStatus()).isEqualTo(404);
        assertThat(asAdmin.getContentAsString()).isEqualTo(anonymous.getContentAsString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // NF-04でも既存セルフサービスの保存経路・user scope bootstrapは常時有効
            "/api/my/pwa/timesheet/daily", "/api/my/pwa/attendance/daily", "/api/my/pwa/expenses/drafts",
            "/api/my/pwa/change-requests/drafts", "/api/my/session-context", "/js/pwa-queue.js",
            // NF-04でもロック済み下書きの復元経路（再認証必須）は常時有効
            "/offline.html", "/api/my/pwa/restore/reauthenticate", "/api/my/pwa/restore/confirm",
            // NF配下ではない既存機能
            "/api/engineers", "/my/timesheet", "/my/expenses", "/portal/customer", "/api/portal/customer/invoices",
            "/api/admin/nf02-nf03/ownership-repair", "/api/contracts/renewal-calendar", "/dashboard", "/",
            // パス区切り境界（前方一致だけで誤遮断しない）
            "/lifecycle-report", "/api/lifecycles", "/api/management-reports-archive", "/service-desk-guide"
    })
    void 機能外のpathと常時有効な保存経路は全機能OFFでも遮断しない(String uri) throws Exception {
        assertPassesThrough(filter(allOff()), "POST", uri);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/lif%65cycle/cases", "/lif%65cycle", "/api/lifecycle;jsessionid=abc/cases",
            "//api//lifecycle/cases", "/api/management-reports/", "/service-worker.js;x=1",
            // Windows開発機のfile system classpathでは大文字小文字・末尾/の違いでも静的ファイルが解決され得る
            "/Service-Worker.js", "/manifest.webmanifest/"
    })
    void 表記ゆれやセミコロンでは迂回できない(String uri) throws Exception {
        assertBlocked(filter(allOff()), uri);
    }

    @Test
    void context配下に配置しても機能入口を照合できる() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ses/api/service-desk/requests");
        request.setContextPath("/ses");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter(allOff()).doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getContentType()).startsWith("application/json");
    }

    @Test
    void 遮断応答はSecurity_chainを通らなくてもSpring_Security既定と同じ安全headerを持つ() throws Exception {
        MockHttpServletResponse plain = new MockHttpServletResponse();
        filter(allOff()).doFilter(new MockHttpServletRequest("GET", "/api/lifecycle/cases"), plain,
                new MockFilterChain());
        MockHttpServletRequest secureRequest = new MockHttpServletRequest("GET", "/service-worker.js");
        secureRequest.setSecure(true);
        MockHttpServletResponse secure = new MockHttpServletResponse();
        filter(allOff()).doFilter(secureRequest, secure, new MockFilterChain());

        for (MockHttpServletResponse response : List.of(plain, secure)) {
            assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
            assertThat(response.getHeader("Pragma")).isEqualTo("no-cache");
            assertThat(response.getHeader("Expires")).isEqualTo("0");
            assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
            assertThat(response.getHeader("X-Frame-Options")).isEqualTo("DENY");
            assertThat(response.getHeader("X-XSS-Protection")).isEqualTo("0");
        }
        assertThat(plain.getHeader("Strict-Transport-Security")).isNull();
        assertThat(secure.getHeader("Strict-Transport-Security")).isEqualTo("max-age=31536000 ; includeSubDomains");
    }

    @Test
    void FeatureSwitchesを持たないテストスライスでは素通しにする() throws Exception {
        FeatureSwitchFilter filter = new FeatureSwitchFilter(provider(null));

        assertPassesThrough(filter, "GET", "/api/lifecycle/cases");
        assertPassesThrough(filter, "GET", "/service-worker.js");
    }

    @Test
    void filterはSpringSecurityより前に動くServletFilterとして登録される() {
        Order order = AnnotationUtils.findAnnotation(FeatureSwitchFilter.class, Order.class);

        assertThat(AnnotationUtils.findAnnotation(FeatureSwitchFilter.class, Component.class)).isNotNull();
        assertThat(order).isNotNull();
        assertThat(order.value()).isEqualTo(FeatureSwitchFilter.ORDER);
        assertThat(FeatureSwitchFilter.ORDER).isLessThan(SecurityFilterProperties.DEFAULT_FILTER_ORDER);
        // CorrelationIdFilter（HIGHEST_PRECEDENCE）・PwaNoStoreFilter（+20）より後ろ。
        assertThat(FeatureSwitchFilter.ORDER).isGreaterThan(org.springframework.core.Ordered.HIGHEST_PRECEDENCE + 20);
    }

    @Test
    void 遮断時の404本文はCustomErrorControllerの404と区別できない() throws Exception {
        MockHttpServletRequest errorRequest = new MockHttpServletRequest("GET", "/error");
        errorRequest.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 404);
        errorRequest.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/api/does-not-exist");
        Object handled = new CustomErrorController().handleError(errorRequest, new ExtendedModelMap());
        ApiResult<?> genuine = (ApiResult<?>) ((ResponseEntity<?>) handled).getBody();

        MockHttpServletResponse blocked = new MockHttpServletResponse();
        filter(allOff()).doFilter(new MockHttpServletRequest("GET", "/api/lifecycle/cases"), blocked,
                new MockFilterChain());
        JsonNode body = JSON.readTree(blocked.getContentAsString());

        assertThat(genuine).isNotNull();
        assertThat(body.get("code").asInt()).isEqualTo(genuine.getCode());
        assertThat(body.get("message").asText()).isEqualTo(genuine.getMessage());
    }

    /**
     * FE-A04（FE-AC-006-04）: DB の源（開放状態の snapshot）で閉じた機能の応答は、property の源の OFF と同じ（遮断する入口・status・
     * body・header）。閉じた機能とその子だけを遮断し、他の機能は通す。
     */
    @ParameterizedTest
    @EnumSource(Feature.class)
    void DBの源で閉じた機能の応答はpropertyの源のOFFと同じ(Feature disabled) throws Exception {
        FeatureSwitchFilter property = filter(disabledOnly(disabled));
        FeatureSwitchFilter database = filter(FeatureSwitchTestSupport.databaseDisabledOnly(disabled));

        for (Feature other : Feature.values()) {
            for (String uri : samples(other)) {
                MockHttpServletResponse expected = new MockHttpServletResponse();
                MockHttpServletResponse actual = new MockHttpServletResponse();
                property.doFilter(new MockHttpServletRequest("GET", uri), expected, new MockFilterChain());
                database.doFilter(new MockHttpServletRequest("GET", uri), actual, new MockFilterChain());
                assertThat(actual.getStatus()).as(uri).isEqualTo(expected.getStatus());
                assertThat(actual.getContentAsString()).as(uri).isEqualTo(expected.getContentAsString());
                assertThat(actual.getHeader("Cache-Control")).as(uri).isEqualTo(expected.getHeader("Cache-Control"));
            }
        }
    }

    private static List<String> samples(Feature feature) {
        return java.util.stream.Stream.concat(API_SAMPLES.get(feature).stream(), PAGE_SAMPLES.get(feature).stream())
                .toList();
    }

    private static FeatureSwitchFilter filter(FeatureSwitches switches) {
        return new FeatureSwitchFilter(provider(switches));
    }

    private static void assertPassesThrough(FeatureSwitchFilter filter, String method, String uri) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(new MockHttpServletRequest(method, uri), response, chain);

        assertThat(chain.getRequest()).as("%s %s は素通しになる", method, uri).isNotNull();
        assertThat(response.getStatus()).as(uri).isEqualTo(200);
        assertThat(response.getHeader("Cache-Control")).as(uri).isNull();
    }

    private static void assertBlocked(FeatureSwitchFilter filter, String uri) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(new MockHttpServletRequest("GET", uri), response, chain);

        assertThat(chain.getRequest()).as("%s は遮断される", uri).isNull();
        assertThat(response.getStatus()).as(uri).isEqualTo(404);
    }
}
