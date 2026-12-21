package com.ses.config;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerExecutionChain;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;
import org.springframework.web.servlet.resource.ResourceHttpRequestHandler;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #884: /manifest.webmanifest は application/octet-stream ではなく
 * application/manifest+json で配信されること。
 */
class WebConfigManifestContentTypeTest {

    @Test
    void manifestはmanifestJsonのContentTypeで配信される() throws Exception {
        SimpleUrlHandlerMapping mapping = initializedMapping();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/manifest.webmanifest");
        MockHttpServletResponse response = new MockHttpServletResponse();

        HandlerExecutionChain chain = mapping.getHandler(request);
        assertThat(chain).isNotNull();
        assertThat(chain.getHandler()).isInstanceOf(ResourceHttpRequestHandler.class);
        ((ResourceHttpRequestHandler) chain.getHandler()).handleRequest(request, response);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).startsWith("application/manifest+json");
        assertThat(response.getContentAsString(StandardCharsets.UTF_8))
                .contains("\"short_name\": \"SESポータル\"");
    }

    /** 実アプリでは ApplicationContextAware のコールバックが registerHandlers を呼ぶ。単体では明示する。 */
    private SimpleUrlHandlerMapping initializedMapping() throws Exception {
        SimpleUrlHandlerMapping mapping = new WebConfig().manifestHandlerMapping();
        GenericApplicationContext context = new GenericApplicationContext();
        context.refresh();
        mapping.setApplicationContext(context);
        return mapping;
    }

    @Test
    void manifest以外のパスは専用マッピングで拾わない() throws Exception {
        SimpleUrlHandlerMapping mapping = initializedMapping();

        assertThat(mapping.getHandler(new MockHttpServletRequest("GET", "/offline.html"))).isNull();
        assertThat(mapping.getHandler(new MockHttpServletRequest("GET", "/js/common.js"))).isNull();
    }
}
