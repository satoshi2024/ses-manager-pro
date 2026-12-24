package com.ses.controller;

import com.ses.test.ProductionHttpMessageConverters;
import jakarta.servlet.RequestDispatcher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.view.InternalResourceViewResolver;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 統一エラーコントローラーの挙動を検証する。
 * 画面遷移(HTML)には error ビュー、API/AJAXには ApiResult(JSON) を返すことを確認する。
 */
class CustomErrorControllerTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        // ダミーのViewResolverを設定し、論理ビュー名"error"が/errorに再ディスパッチ
        // されて循環参照とみなされるのを防ぐ（実アプリではThymeleafがerror.htmlを解決する）
        InternalResourceViewResolver viewResolver = new InternalResourceViewResolver();
        viewResolver.setPrefix("/WEB-INF/views/");
        viewResolver.setSuffix(".html");
        mockMvc = MockMvcBuilders.standaloneSetup(new CustomErrorController())
                .setMessageConverters(ProductionHttpMessageConverters.server())
                .setViewResolvers(viewResolver)
                .build();
    }

    @Test
    void htmlRequest_rendersUnifiedErrorView() throws Exception {
        mockMvc.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/engineer/unknown")
                        .header("Accept", "text/html"))
                .andExpect(status().isOk())
                .andExpect(view().name("error"))
                .andExpect(model().attribute("status", 404))
                .andExpect(model().attribute("title", "ページが見つかりません"));
    }

    @Test
    void apiRequest_returnsApiResultJson() throws Exception {
        mockMvc.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 500)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/api/engineers"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").exists())
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void ajaxRequest_returnsApiResultJson() throws Exception {
        mockMvc.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 403)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/user/list")
                        .header("X-Requested-With", "XMLHttpRequest"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
    }

    /** RB-QUIESCE BWQ-005: backup の書込み静止で 503 にした画面は、静止中の文言と icon を利用者の locale で出す。 */
    @Test
    void 静止中に503にした画面は静止の文言とiconをlocaleに従って描く() throws Exception {
        org.springframework.context.support.ResourceBundleMessageSource source =
                new org.springframework.context.support.ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(true);
        org.springframework.beans.factory.support.StaticListableBeanFactory beans =
                new org.springframework.beans.factory.support.StaticListableBeanFactory();
        beans.addBean("messageSource", source);
        InternalResourceViewResolver viewResolver = new InternalResourceViewResolver();
        viewResolver.setPrefix("/WEB-INF/views/");
        viewResolver.setSuffix(".html");
        MockMvc localized = MockMvcBuilders.standaloneSetup(
                        new CustomErrorController(beans.getBeanProvider(org.springframework.context.MessageSource.class)))
                .setMessageConverters(ProductionHttpMessageConverters.server())
                .setViewResolvers(viewResolver)
                .build();

        localized.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 503)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/engineer/save")
                        .requestAttr(com.ses.backup.quiesce.BackupWriteGate.REJECTED_ATTRIBUTE, Boolean.TRUE)
                        .locale(java.util.Locale.ENGLISH)
                        .header("Accept", "text/html"))
                .andExpect(status().isOk())
                .andExpect(view().name("error"))
                .andExpect(model().attribute("status", 503))
                .andExpect(model().attribute("title", "Updates are temporarily paused"))
                .andExpect(model().attribute("message",
                        "Updates are paused while a backup is taken. Please wait a moment and try again."))
                .andExpect(model().attribute("icon", "bi-hourglass-split"));
        localized.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 503)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/engineer/save")
                        .requestAttr(com.ses.backup.quiesce.BackupWriteGate.REJECTED_ATTRIBUTE, Boolean.TRUE)
                        .locale(java.util.Locale.JAPANESE)
                        .header("Accept", "text/html"))
                .andExpect(model().attribute("title", "一時的に更新を停止しています"));
        // 属性の無い 503（外部サービスの障害等）は静止の文言ではなく通常のエラー文言（#754 で表示言語化）
        localized.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 503)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/engineer/list")
                        .locale(java.util.Locale.JAPANESE)
                        .header("Accept", "text/html"))
                .andExpect(model().attribute("title", "サーバーエラーが発生しました"))
                .andExpect(model().attribute("icon", "bi-exclamation-octagon"));
    }

    /** #754: 統一エラー画面の見出し・本文・htmlLang が表示言語（en/zh-CN/ko）に追従すること。 */
    @Test
    void エラー画面は表示言語で描かれる() throws Exception {
        MockMvc localized = localizedMockMvc();

        localized.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/engineer/unknown")
                        .locale(java.util.Locale.ENGLISH)
                        .header("Accept", "text/html"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("title", "Page Not Found"))
                .andExpect(model().attribute("message",
                        "The page you are looking for does not exist or may have been moved."))
                .andExpect(model().attribute("errorLabel", "Error"))
                .andExpect(model().attribute("htmlLang", "en"));
        localized.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/engineer/unknown")
                        .locale(java.util.Locale.SIMPLIFIED_CHINESE)
                        .header("Accept", "text/html"))
                .andExpect(model().attribute("title", "页面未找到"))
                .andExpect(model().attribute("htmlLang", "zh-CN"));
        localized.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 403)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/user/list")
                        .locale(java.util.Locale.KOREAN)
                        .header("Accept", "text/html"))
                .andExpect(model().attribute("title", "접근 권한이 없습니다"))
                .andExpect(model().attribute("htmlLang", "ko"));
        // API/AJAX 向け JSON の文言も同じ言語で返す
        localized.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/api/engineers/unknown")
                        .locale(java.util.Locale.ENGLISH))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value(
                        "The page you are looking for does not exist or may have been moved."));
    }

    private MockMvc localizedMockMvc() {
        org.springframework.context.support.ResourceBundleMessageSource source =
                new org.springframework.context.support.ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(true);
        org.springframework.beans.factory.support.StaticListableBeanFactory beans =
                new org.springframework.beans.factory.support.StaticListableBeanFactory();
        beans.addBean("messageSource", source);
        InternalResourceViewResolver viewResolver = new InternalResourceViewResolver();
        viewResolver.setPrefix("/WEB-INF/views/");
        viewResolver.setSuffix(".html");
        return MockMvcBuilders.standaloneSetup(
                        new CustomErrorController(beans.getBeanProvider(org.springframework.context.MessageSource.class)))
                .setMessageConverters(ProductionHttpMessageConverters.server())
                .setViewResolvers(viewResolver)
                .build();
    }

    /** #1211: 自己フェンス（DB 障害等）の 503 はバックアップ中ではなく障害の文言・icon にする。 */
    @Test
    void 自己フェンスの503は障害の文言で描かれる() throws Exception {
        MockMvc localized = localizedMockMvc();
        localized.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 503)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/login")
                        .requestAttr(com.ses.backup.quiesce.BackupWriteGate.REJECTED_ATTRIBUTE, Boolean.TRUE)
                        .requestAttr(com.ses.backup.quiesce.BackupWriteGate.REJECTED_FENCED_ATTRIBUTE, Boolean.TRUE)
                        .locale(java.util.Locale.JAPANESE)
                        .header("Accept", "text/html"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("title", "システムでエラーが発生しました"))
                .andExpect(model().attribute("message",
                        "システムでエラーが発生したため、操作を受け付けられません。しばらく時間をおいて、もう一度操作してください。"
                                + "問題が続く場合は管理者にお問い合わせください。"))
                .andExpect(model().attribute("icon", "bi-exclamation-octagon"));
        localized.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 503)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/api/engineers")
                        .requestAttr(com.ses.backup.quiesce.BackupWriteGate.REJECTED_ATTRIBUTE, Boolean.TRUE)
                        .requestAttr(com.ses.backup.quiesce.BackupWriteGate.REJECTED_FENCED_ATTRIBUTE, Boolean.TRUE)
                        .locale(java.util.Locale.ENGLISH))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value(
                        "A system error has occurred. Please wait a moment and try again. "
                                + "If the problem continues, please contact your administrator."));
    }

    @Test
    void 静止の属性があっても単体の構成では日本語の固定文言にする() throws Exception {
        mockMvc.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 503)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/engineer/save")
                        .requestAttr(com.ses.backup.quiesce.BackupWriteGate.REJECTED_ATTRIBUTE, Boolean.TRUE)
                        .header("Accept", "text/html"))
                .andExpect(model().attribute("title", "一時的に更新を停止しています"))
                .andExpect(model().attribute("icon", "bi-hourglass-split"));
    }
}
