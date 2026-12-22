package com.ses.web;

import com.ses.common.constant.NotificationLinks;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.servlet.HandlerExecutionChain;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 通知リンク⇔ページルートの整合検証（S3）。
 *
 * {@link NotificationLinks} の全 public static String 定数、およびパラメータ付きリンク
 * （要員詳細・顧客詳細）が、実在のページルート（{@code *PageController} のマッピング）へ
 * 解決されることを検証する。リンク切れ（{@code /invoice/list}・{@code /proposal} のような
 * 未定義ルート）が混入するとハンドラが解決されず赤になる。
 *
 * テンプレートの実レンダリングには依存せず、Spring の {@link RequestMappingHandlerMapping} に
 * ハンドラが登録されているか（＝ルートが存在するか）だけを見る。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class NotificationLinkRouteTest {

    /**
     * Actuator 導入後は controllerEndpointHandlerMapping も同型で登録されるため、
     * MVC 本体の requestMappingHandlerMapping を明示する（ACC-OPS-P0-001）。
     */
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    private void assertResolves(String uri) throws Exception {
        String path = uri.contains("?") ? uri.substring(0, uri.indexOf('?')) : uri;
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        HandlerExecutionChain chain = handlerMapping.getHandler(request);
        assertNotNull(chain, "通知リンク " + uri + " が実在のページルートに解決されません");
    }

    @Test
    void 全ての固定通知リンク定数が実在ルートに解決される() throws Exception {
        for (Field f : NotificationLinks.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == String.class) {
                assertResolves((String) f.get(null));
            }
        }
    }

    @Test
    void パラメータ付き通知リンクが実在ルートに解決される() throws Exception {
        int checked = 0;
        for (Method method : NotificationLinks.class.getDeclaredMethods()) {
            if (!Modifier.isPublic(method.getModifiers()) || method.getReturnType() != String.class) {
                continue;
            }
            Object[] args = Arrays.stream(method.getParameterTypes())
                    .map(type -> type == Long.class ? (Object) 1L : "2026-11").toArray();
            String link = (String) method.invoke(null, args);
            assertFalse(link.contains("null"), method.getName() + ": " + link);
            assertResolves(link);
            checked++;
        }
        assertTrue(checked >= 25, "検証した関数が少なすぎます: " + checked);
        for (String kind : List.of("SKILL_SHEET", "PHOTO", "PROJECT_EMAIL", "BP_EMAIL", "IMPORT")) {
            assertResolves(NotificationLinks.fileUpload(kind));
        }
    }

    /** #991: 対象のIDを付けても、移った先の画面がその引数を読まなければ対象は示されない。 */
    @Test
    void 対象を示す引数を移った先の画面が読む() throws Exception {
        Map<String, String> screens = Map.ofEntries(
                Map.entry(NotificationLinks.approvalToHandle(1L), "approval"),
                Map.entry(NotificationLinks.contractRenewal(1L), "contract-renewal-calendar"),
                Map.entry(NotificationLinks.proposal(1L), "proposal-kanban"),
                Map.entry(NotificationLinks.project(1L), "project-detail"),
                Map.entry(NotificationLinks.salesOrder(1L), "sales-order"),
                Map.entry(NotificationLinks.invoice(1L), "invoice"),
                Map.entry(NotificationLinks.bpPayment("2026-11", 1L), "invoice"),
                Map.entry(NotificationLinks.attendance("2026-11", 1L), "attendance-management"),
                Map.entry(NotificationLinks.workRecord("2026-11", 1L), "work-record"),
                Map.entry(NotificationLinks.myTimesheet("2026-11"), "my-timesheet"),
                Map.entry(NotificationLinks.task(1L), "todo"),
                Map.entry(NotificationLinks.bpRisk("UNCHECKED"), "bp-company"),
                Map.entry(NotificationLinks.breakGlassAudit(1L), "audit-log"),
                Map.entry(NotificationLinks.permissionGroupAudit(1L), "audit-log"),
                Map.entry(NotificationLinks.asset(1L), "asset"),
                Map.entry(NotificationLinks.myAsset(1L), "my-assets"),
                Map.entry(NotificationLinks.externalAccount(1L), "asset-accounts"),
                Map.entry(NotificationLinks.certification(1L, 1L), "certification-learning-skill-gap"),
                Map.entry(NotificationLinks.myExpense(1L), "my-expenses"),
                Map.entry(NotificationLinks.myLeave(1L), "leave-my"),
                Map.entry(NotificationLinks.mySurvey(1L), "my-surveys"),
                Map.entry(NotificationLinks.acceptance("2026-11", 1L), "acceptance"));
        for (Map.Entry<String, String> screen : screens.entrySet()) {
            String js = Files.readString(Path.of("src/main/resources/static/js/modules/" + screen.getValue() + ".js"));
            String query = screen.getKey().substring(screen.getKey().indexOf('?') + 1);
            for (String pair : query.split("&")) {
                String name = pair.substring(0, pair.indexOf('='));
                assertTrue(js.contains("'" + name + "'"), screen.getValue() + ".js が引数 " + name + " を読みません");
            }
        }
    }

    /** #991: 生の文字列のリンクは、この検証を通らず気付かれないまま404になる（資格の期限の通知がそうだった）。 */
    @Test
    void 通知を送る所に生の文字列のリンクを書かない() throws Exception {
        Pattern publish = Pattern.compile("(?:publish(?:To[A-Za-z]+)?|sendNotification)\\s*\\([^;]*?\"/[a-z][^;]*;", Pattern.DOTALL);
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java/com/ses/service"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                Matcher matcher = publish.matcher(Files.readString(file));
                while (matcher.find()) {
                    found.add(file.getFileName() + ": " + matcher.group().replaceAll("\\s+", " "));
                }
            }
        }
        assertTrue(found.isEmpty(), "NotificationLinks を使ってください: " + found);
    }
}
