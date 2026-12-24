package com.ses.backup.quiesce;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #1211: DB へ heartbeat を書けない自己フェンス（FENCED）の 503 は、本当のバックアップ静止（CLOSING・CLOSED）と違い
 * 「バックアップを取得しているため」ではなく障害と分かる文言にする。画面は属性で {@code CustomErrorController} へ伝える。
 */
class BackupQuiesceFencedRejectionTest {

    @Test
    void 自己フェンスの画面とAPIは障害の文言で503になりバックアップの文言にしない() throws Exception {
        AtomicLong nano = new AtomicLong();
        BackupWriteGate gate = BackupQuiesceTestSupport.openGate(true, nano::get, Clock.systemUTC());
        // heartbeat を fence-after（20 秒）より長く書けない状態 = DB 障害による自己フェンス
        nano.addAndGet(Duration.ofSeconds(21).toNanos());
        assertThat(gate.state()).isEqualTo(BackupWriteGate.State.FENCED);
        assertThat(BackupQuiesceRejections.isSelfFenced(gate)).isTrue();
        BackupWriteGateFilter filter = filter(gate);

        MockHttpServletRequest page = new MockHttpServletRequest("POST", "/login");
        MockHttpServletResponse pageResponse = new MockHttpServletResponse();
        filter.doFilter(page, pageResponse, (request, response) -> {
            throw new AssertionError("自己フェンス中は chain へ通さない");
        });
        assertThat(pageResponse.getStatus()).isEqualTo(503);
        assertThat(page.getAttribute(BackupWriteGate.REJECTED_ATTRIBUTE)).isEqualTo(Boolean.TRUE);
        assertThat(page.getAttribute(BackupWriteGate.REJECTED_FENCED_ATTRIBUTE)).isEqualTo(Boolean.TRUE);
        assertThat(pageResponse.getHeader("Referrer-Policy")).isEqualTo("no-referrer");

        MockHttpServletRequest api = new MockHttpServletRequest("POST", "/api/engineers");
        MockHttpServletResponse apiResponse = new MockHttpServletResponse();
        filter.doFilter(api, apiResponse, (request, response) -> {
            throw new AssertionError("自己フェンス中は chain へ通さない");
        });
        assertThat(apiResponse.getStatus()).isEqualTo(503);
        assertThat(apiResponse.getContentAsString())
                .contains("システムでエラーが発生しました")
                .doesNotContain("バックアップ");
        assertThat(apiResponse.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
    }

    @Test
    void 本当のバックアップ静止は従来どおりバックアップ中の文言にする() throws Exception {
        AtomicLong nano = new AtomicLong();
        BackupWriteGate gate = BackupQuiesceTestSupport.openGate(true, nano::get, Clock.systemUTC());
        BackupQuiesceTestSupport.beginClosing(gate, 1);
        assertThat(BackupQuiesceRejections.isSelfFenced(gate)).isFalse();
        BackupWriteGateFilter filter = filter(gate);

        MockHttpServletRequest page = new MockHttpServletRequest("POST", "/login");
        MockHttpServletResponse pageResponse = new MockHttpServletResponse();
        filter.doFilter(page, pageResponse, (request, response) -> {
            throw new AssertionError("静止中は chain へ通さない");
        });
        assertThat(pageResponse.getStatus()).isEqualTo(503);
        assertThat(page.getAttribute(BackupWriteGate.REJECTED_ATTRIBUTE)).isEqualTo(Boolean.TRUE);
        assertThat(page.getAttribute(BackupWriteGate.REJECTED_FENCED_ATTRIBUTE)).isNull();

        MockHttpServletRequest api = new MockHttpServletRequest("POST", "/api/engineers");
        MockHttpServletResponse apiResponse = new MockHttpServletResponse();
        filter.doFilter(api, apiResponse, (request, response) -> {
            throw new AssertionError("静止中は chain へ通さない");
        });
        assertThat(apiResponse.getContentAsString()).contains("バックアップを取得しているため");
    }

    @Test
    void 文言の選択はgateの有無と状態で決まる() {
        assertThat(BackupQuiesceRejections.writeUnavailableMessage((BackupWriteGate) null, null, Locale.JAPANESE))
                .contains("バックアップを取得しているため");
        assertThat(BackupQuiesceRejections.writeUnavailableMessage(true, null, Locale.JAPANESE))
                .contains("システムでエラーが発生しました")
                .doesNotContain("バックアップ");
        assertThat(BackupQuiesceRejections.isSelfFenced(null)).isFalse();
    }

    private static BackupWriteGateFilter filter(BackupWriteGate gate) {
        return new BackupWriteGateFilter(provider(gate), provider(null), provider(null),
                provider(null), provider(null), provider(null));
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        when(provider.getIfUnique()).thenReturn(value);
        return provider;
    }
}
