package com.ses.config;

import com.ses.common.util.CorrelationContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * APIリクエストへ相関IDを付与し、パスに含まれる業務IDを安全な診断コンテキストへ登録する。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

    /** 請求書の送付（{@code /api/digital-invoices/preview|dispatch/{請求書の ID}}）。 */
    private static final Pattern INVOICE_DELIVERY_PATH = Pattern.compile(
            "^/api/digital-invoices/(?:preview|dispatch)/(\\d+)$");
    private static final Pattern JOB_PATH = Pattern.compile("^/api/accounting/jobs/(\\d+)(?:/.*)?$");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String correlationId = CorrelationContext.begin(request.getHeader("X-Correlation-ID"));
        response.setHeader("X-Correlation-ID", correlationId);
        registerPathIds(request.getRequestURI());
        request.setAttribute(CorrelationContext.CORRELATION_ID, correlationId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            CorrelationContext.clear();
        }
    }

    private static void registerPathIds(String uri) {
        if (uri == null) {
            return;
        }
        Matcher delivery = INVOICE_DELIVERY_PATH.matcher(uri);
        if (delivery.matches()) {
            CorrelationContext.put(CorrelationContext.INVOICE_ID, delivery.group(1));
            return;
        }
        Matcher job = JOB_PATH.matcher(uri);
        if (job.matches()) {
            CorrelationContext.put(CorrelationContext.JOB_ID, job.group(1));
        }
    }
}
