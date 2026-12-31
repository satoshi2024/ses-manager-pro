package com.ses.controller;

import com.ses.config.GlobalControllerAdvice;
import com.ses.test.ProductionHttpMessageConverters;
import jakarta.servlet.RequestDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.view.InternalResourceViewResolver;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * #935: 403・404 等のエラー画面は、ログイン中の社内利用者には普段のレイアウト
 * （ヘッダー・左ナビ）で出し、未ログイン・ポータル・制限セッション・
 * レイアウト情報が取れないときは単独カードへ落とす。ログイン中に
 * 「ログイン画面へ」を出さないこと、ボタン高さがそろうことも固定する。
 */
class Issue935ErrorPageLayoutTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    /** メニュー取得だけ差し替えた GlobalControllerAdvice（他は実物の判定を使う）。 */
    private static GlobalControllerAdvice adviceWithMenus(List<String> menus) {
        return new GlobalControllerAdvice(null, null, null) {
            @Override
            public List<String> allowedMenus(Authentication authentication, jakarta.servlet.http.HttpServletRequest request) {
                return menus;
            }
        };
    }

    private static MockMvc mockMvc(GlobalControllerAdvice advice) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        if (advice != null) {
            beans.addBean("globalControllerAdvice", advice);
        }
        InternalResourceViewResolver viewResolver = new InternalResourceViewResolver();
        viewResolver.setPrefix("/WEB-INF/views/");
        viewResolver.setSuffix(".html");
        return MockMvcBuilders.standaloneSetup(new CustomErrorController(
                        beans.getBeanProvider(org.springframework.context.MessageSource.class),
                        beans.getBeanProvider(GlobalControllerAdvice.class)))
                .setMessageConverters(ProductionHttpMessageConverters.server())
                .setViewResolvers(viewResolver)
                .build();
    }

    private static void loginAs(String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("user1", null,
                        List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    @Test
    void ログイン中の社内利用者は普段のレイアウトで出る() throws Exception {
        loginAs("要員");
        mockMvc(adviceWithMenus(List.of("myDashboard", "my-timesheet")))
                .perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 403)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/system-config")
                        // CsrfFilter を通った要求には _csrf 属性がある（レイアウト描画の前提）
                        .requestAttr("_csrf", new Object())
                        .header("Accept", "text/html"))
                .andExpect(status().isOk())
                .andExpect(view().name("error-layout"))
                .andExpect(model().attribute("errorAuthenticated", true))
                .andExpect(model().attribute("portalError", false))
                .andExpect(model().attribute("allowedMenus", List.of("myDashboard", "my-timesheet")))
                // 左ナビの現在位置と言語切替は /error ではなく元の画面基準
                .andExpect(model().attribute("currentNavKey", "/system-config"))
                .andExpect(model().attribute("langSwitchBase", "/system-config?lang="))
                // #1536: レイアウト版エラー画面にもヘッダー判定用属性が供給される
                .andExpect(model().attribute("globalSearchAvailable", true))
                .andExpect(model().attribute("profileHealthAvailable", true))
                .andExpect(model().attribute("profileCalendarAvailable", true))
                .andExpect(model().attribute("passwordChangeAvailable", true))
                .andExpect(model().attributeExists("quickAddMenus"));
    }

    @Test
    void 会計閲覧だけの利用者の403画面にも会計メニューの入口が出る() throws Exception {
        // #1683: 左ナビの会計帳簿の節は generalLedgerEnabled で出すため、エラー画面でも供給する。
        // 供給が無いと allowedMenus に general-ledger があっても左メニューが空になる。
        loginAs("マネージャー");
        GlobalControllerAdvice advice = new GlobalControllerAdvice(null, null, null) {
            @Override
            public List<String> allowedMenus(Authentication authentication, jakarta.servlet.http.HttpServletRequest request) {
                return List.of("general-ledger");
            }

            @Override
            public boolean generalLedgerEnabled() {
                return true;
            }
        };
        mockMvc(advice)
                .perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 403)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/dashboard")
                        .requestAttr("_csrf", new Object())
                        .header("Accept", "text/html"))
                .andExpect(view().name("error-layout"))
                .andExpect(model().attribute("allowedMenus", List.of("general-ledger")))
                .andExpect(model().attribute("generalLedgerEnabled", true));
    }

    @Test
    void CsrfFilter前のフィルタ段エラーは単独カードへ落とす() throws Exception {
        // 機能スイッチOFFの404等、CsrfFilter より前で止まった要求は _csrf 属性が無く、
        // レイアウトのヘッダーが描画途中で落ちて応答が途中で切れていた。
        // ログイン中でも単独カードへ落とし、エラー画面自体は必ず出し切る。
        loginAs("管理者");
        mockMvc(adviceWithMenus(List.of("dashboard")))
                .perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/lifecycle")
                        .header("Accept", "text/html"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorAuthenticated", true))
                .andExpect(model().attributeDoesNotExist("allowedMenus"));
        // ヘッダー側も _csrf が無ければログアウトの hidden 欄を出さず描画を落とさない
        String header = Files.readString(
                RESOURCES.resolve("templates/layout/header.html"), StandardCharsets.UTF_8);
        assertThat(header).contains("th:if=\"${_csrf != null}\"")
                .contains("th:name=\"${_csrf.parameterName}\"");
    }

    @Test
    void 言語切替は元のクエリをlang以外保持する() throws Exception {
        loginAs("管理者");
        mockMvc(adviceWithMenus(List.of("dashboard")))
                .perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 403)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/engineer/list")
                        .requestAttr(RequestDispatcher.ERROR_QUERY_STRING,
                                "keyword=abc&lang=en&page=2")
                        .requestAttr("_csrf", new Object())
                        .header("Accept", "text/html"))
                .andExpect(view().name("error-layout"))
                // 通常画面の langSwitchBase と同じく lang だけ除去して他は保持する
                .andExpect(model().attribute("langSwitchBase",
                        "/engineer/list?keyword=abc&page=2&lang="));
    }

    @Test
    void 未ログインは単独カードでログイン導線だけになる() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymousUser", List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
        mockMvc(adviceWithMenus(List.of("dashboard")))
                .perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/uil-no-such-page")
                        .header("Accept", "text/html"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorAuthenticated", false))
                .andExpect(model().attributeDoesNotExist("allowedMenus"));
    }

    @Test
    void メニューが取れないときは単独カードへ落とす() throws Exception {
        loginAs("管理者");
        // DB 障害等でメニューが空になった場合（左ナビが空のレイアウトを出さない）
        mockMvc(adviceWithMenus(List.of()))
                .perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 500)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/dashboard")
                        .header("Accept", "text/html"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorAuthenticated", true));
        // レイアウト情報の供給部品自体が無い構成でも単独カード
        mockMvc(null)
                .perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/uil-no-such-page")
                        .header("Accept", "text/html"))
                .andExpect(view().name("error"));
    }

    @Test
    void ポータルと制限セッションには社内レイアウトを出さない() throws Exception {
        loginAs("管理者");
        mockMvc(adviceWithMenus(List.of("dashboard")))
                .perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/portal/no-such-page")
                        .header("Accept", "text/html"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("portalError", true))
                .andExpect(model().attributeDoesNotExist("allowedMenus"));
        mockMvc(adviceWithMenus(List.of("dashboard")))
                .perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 403)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/user/list")
                        .sessionAttr(com.ses.config.ProductionBootstrapMode.SESSION_ATTRIBUTE, Boolean.TRUE)
                        .header("Accept", "text/html"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("restrictedSessionError", true))
                .andExpect(model().attributeDoesNotExist("allowedMenus"));
    }

    @Test
    void 社内ロールでない認証には左ナビを漏らさない() throws Exception {
        loginAs("PORTAL_CUSTOMER");
        mockMvc(adviceWithMenus(List.of("dashboard")))
                .perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 403)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/dashboard")
                        .header("Accept", "text/html"))
                .andExpect(view().name("error"))
                .andExpect(model().attributeDoesNotExist("allowedMenus"));
    }

    @Test
    void レイアウト版は普段のレイアウトでログイン導線が無い() throws Exception {
        String html = Files.readString(RESOURCES.resolve("templates/error-layout.html"), StandardCharsets.UTF_8);
        assertThat(html).contains("layout:decorate=\"~{layout/base}\"")
                .contains("layout:fragment=\"content\"")
                .contains("#{errorPage.toDashboard}")
                .contains("#{errorPage.back}")
                .contains("history.back()")
                .doesNotContain("#{errorPage.toLogin}")
                .doesNotContain("@{/login}");
        // 要員はマイダッシュボードへ（#456 の分岐をレイアウト版でも保つ）
        assertThat(html).contains("sec:authorize=\"hasRole('要員')\"").contains("@{/my/dashboard}");
    }

    @Test
    void 単独カードはログイン状態で導線を出し分けボタン高さがそろう() throws Exception {
        String html = Files.readString(RESOURCES.resolve("templates/error.html"), StandardCharsets.UTF_8);
        // ログイン中: ダッシュボード＋前の画面へ戻る／未ログイン: ログイン画面へ
        assertThat(html).contains("th:if=\"${errorAuthenticated}\"")
                .contains("th:unless=\"${errorAuthenticated}\"")
                .contains("#{errorPage.back}")
                .contains("#{errorPage.toLogin}")
                // ポータルはポータル内へ戻す
                .contains("@{/portal}")
                .contains("@{/portal/login}")
                // 主・副ボタンの高さ・余白をそろえる
                .contains(".error-action-btn")
                .contains("min-height: 44px")
                .contains("padding: 0.65rem 1.5rem");
        // 全ボタンに共通クラスが付く（高さのばらつき防止）
        assertThat(html.split("error-action-btn rounded-sm", -1)).hasSize(8);
        // 見出しはテーマ変数で出す（ライトテーマで白文字にならない）
        assertThat(html).doesNotContain("fw-bold text-white");
    }
}
