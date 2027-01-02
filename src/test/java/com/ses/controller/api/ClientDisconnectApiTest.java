package com.ses.controller.api;

import com.ses.common.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

import java.io.IOException;
import java.io.UncheckedIOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** #1889: 出力の途中で利用者側が切断した時、例外を外へ漏らさず（dispatcherServlet の ERROR を出さず）、本文も書かない。 */
class ClientDisconnectApiTest {

    @Test
    void 包まれた切断の例外は処理済みになり本文を書かない() throws Exception {
        MvcResult result = MockMvcBuilders.standaloneSetup(new ExportController())
                .setControllerAdvice(new GlobalExceptionHandler()).build()
                .perform(get("/export")).andReturn();

        assertInstanceOf(UncheckedIOException.class, result.getResolvedException());
        assertEquals("", result.getResponse().getContentAsString());
    }

    @RestController
    static class ExportController {
        @GetMapping("/export")
        public void export() {
            throw new UncheckedIOException("出力に失敗しました",
                    new IOException(new AsyncRequestNotUsableException("ServletOutputStream failed to write")));
        }
    }
}
