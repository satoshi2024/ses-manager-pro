package com.ses.config.gl;

import com.ses.common.util.RequestPaths;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 会計帳簿の機能スイッチ（{@code app.general-ledger.enabled}）が OFF の間、
 * {@code /general-ledger/**} と {@code /api/general-ledger/**} を 404 で遮断する。
 */
@RequiredArgsConstructor
public class GeneralLedgerSwitchFilter extends OncePerRequestFilter {

    private static final String PAGE_PREFIX = "/general-ledger";
    private static final String API_PREFIX = "/api/general-ledger";

    private final GeneralLedgerProperties properties;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (!properties.isEnabled()) {
            String path = RequestPaths.pathWithinApplication(request);
            if (isGeneralLedgerPath(path)) {
                if (isSegmentMatch(path, API_PREFIX)) {
                    response.setStatus(HttpServletResponse.SC_NOT_FOUND);
                    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                    response.getWriter().write("{\"code\":404,\"message\":\"会計帳簿機能は無効です\",\"data\":null}");
                } else {
                    response.sendError(HttpServletResponse.SC_NOT_FOUND);
                }
                return;
            }
        }
        filterChain.doFilter(request, response);
    }

    private static boolean isGeneralLedgerPath(String path) {
        return isSegmentMatch(path, PAGE_PREFIX) || isSegmentMatch(path, API_PREFIX);
    }

    private static boolean isSegmentMatch(String path, String prefix) {
        return path != null && (path.equals(prefix) || path.startsWith(prefix + "/"));
    }
}
