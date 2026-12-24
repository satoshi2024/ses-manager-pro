package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.exception.SafeErrorPolicy;
import com.ses.config.AiConfig;
import com.ses.entity.BpAvailabilityIngestion;
import com.ses.entity.ProjectIngestion;
import com.ses.entity.ResumeIngestion;
import com.ses.mapper.BpAvailabilityIngestionMapper;
import com.ses.mapper.ProjectIngestionMapper;
import com.ses.mapper.ResumeIngestionMapper;
import com.ses.service.DocumentTextExtractor;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #661 モデル不可の文言が画面まで届くこと。同期応答はmodel名を「入力値」に置き換えない。
 * 非同期取込は #1235 で message key と安全な差し込み値（model名）だけを保存し、
 * 表示時に利用者の言語で解決する（key自体は画面に出さない）。
 * 想定外のmodel値はどちらでも出さない。
 */
class IngestionModelUnavailableErrorTest {

    private static MessageSource messages() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return source;
    }

    private static BusinessException modelUnavailable(String model) {
        return BusinessException.of(502, "error.ai.modelUnavailable", model);
    }

    @Test
    void 同期応答はmodel名を出し想定外の値は出さない() {
        MessageSource source = messages();
        String ok = SafeErrorPolicy.resolveBusinessMessage(
                modelUnavailable("gemini-3.5-flash"), source, Locale.JAPANESE);
        assertThat(ok).contains("gemini-3.5-flash", "ai.model").doesNotContain("入力値");
        assertThat(SafeErrorPolicy.resolveBusinessMessage(
                modelUnavailable("meta-llama/Llama-3.1-8B"), source, Locale.ENGLISH))
                .contains("meta-llama/Llama-3.1-8B");

        for (String bad : new String[]{"bad model\nsecret-value", "山田太郎", "<script>alert(1)</script>",
                "a".repeat(200), "key=secret-value", "https://example.invalid/?token=secret-value"}) {
            assertThat(SafeErrorPolicy.resolveBusinessMessage(modelUnavailable(bad), source, Locale.JAPANESE))
                    .as(bad).doesNotContain("secret-value").doesNotContain(bad).contains("入力値");
        }
        // 他のkeyの文字列引数は従来どおり通さない（model用の許可を一般化しない）。
        assertThat(SafeErrorPolicy.resolveBusinessMessage(
                BusinessException.of(400, "error.file.extensionInvalid", "gemini-3.5-flash"), source, Locale.JAPANESE))
                .doesNotContain("gemini-3.5-flash");
    }

    @Test
    void スキルシート取込の失敗理由はkeyとmodel名で保存され表示時に文言になる() {
        ResumeIngestionMapper mapper = mock(ResumeIngestionMapper.class);
        DocumentTextExtractor extractor = mock(DocumentTextExtractor.class);
        var parse = mock(com.ses.service.ai.ResumeParseService.class);
        var service = new ResumeIngestionServiceImpl(null, extractor, parse, null, null, null, null, null,
                new AiConfig(), new ObjectMapper(), null, null, null, messages());
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        ResumeIngestion job = new ResumeIngestion();
        job.setId(10L);
        job.setLegalEntityId(1L);
        job.setStatus("取込待ち");
        job.setStoredFileName("resume.pdf");
        job.setFileExt("pdf");
        job.setVersion(0);
        when(mapper.selectByIdForTenant(10L, "default")).thenReturn(job);
        when(mapper.casStatusForTenant(10L, "default", "取込待ち", "抽出中", 0)).thenReturn(1);
        when(extractor.extract("resume.pdf", "pdf")).thenReturn("経歴");
        when(parse.parse("経歴")).thenThrow(modelUnavailable("retired-model"));

        service.parseAsync(10L, "default", 1L);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(mapper).updateFailedForTenant(eq(10L), eq("default"), message.capture(), eq(1));
        assertModelMessage(message.getValue());
    }

    @Test
    void 案件取込の失敗理由はkeyとmodel名で保存され表示時に文言になる() {
        ProjectIngestionMapper mapper = mock(ProjectIngestionMapper.class);
        var parse = mock(com.ses.service.ai.ProjectParseService.class);
        var service = new ProjectIngestionServiceImpl(null, mock(DocumentTextExtractor.class), parse,
                null, null, null, new AiConfig(), new ObjectMapper(), null, null, null, messages());
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        ProjectIngestion job = new ProjectIngestion();
        job.setId(20L);
        job.setLegalEntityId(1L);
        job.setStatus("取込待ち");
        job.setSourceType("PASTE");
        job.setRawText("案件メール");
        job.setVersion(0);
        when(mapper.selectByIdForTenant(20L, "default")).thenReturn(job);
        when(mapper.casStatusForTenant(20L, "default", "取込待ち", "抽出中", 0)).thenReturn(1);
        when(parse.parse("案件メール")).thenThrow(modelUnavailable("retired-model"));

        service.parseAsync(20L, "default", 1L);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(mapper).updateFailedForTenant(eq(20L), eq("default"), message.capture(), any());
        assertModelMessage(message.getValue());
    }

    @Test
    void bp空き取込の失敗理由はkeyとmodel名で保存され表示時に文言になる() {
        BpAvailabilityIngestionMapper mapper = mock(BpAvailabilityIngestionMapper.class);
        var parse = mock(com.ses.service.skillsheet.BpAvailabilityParseService.class);
        var service = new BpAvailabilityIngestionServiceImpl(null, mock(DocumentTextExtractor.class), parse,
                null, new AiConfig(), new ObjectMapper(), null, null, messages());
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setId(30L);
        job.setLegalEntityId(1L);
        job.setStatus("取込待ち");
        job.setFileExt("PASTE");
        job.setExtractedText("空き要員");
        when(mapper.selectByIdForTenant(30L, "default")).thenReturn(job);
        when(mapper.updateStatusForTenant(30L, "default", "取込待ち", "抽出中")).thenReturn(1);
        when(parse.parse(anyString())).thenThrow(modelUnavailable("retired-model"));

        service.parseAsync(30L, "default", 1L);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(mapper).updateFailedForTenant(eq(30L), eq("default"), message.capture());
        assertModelMessage(message.getValue());
    }

    private static void assertModelMessage(String stored) {
        // 保存値は key + model名。表示時に解決すると model名入りの文言になり、keyは出ない。
        assertThat(stored).startsWith("error.ai.modelUnavailable").contains("retired-model");
        String shown = SafeErrorPolicy.resolvePersistedMessage(stored, messages(), Locale.JAPANESE);
        assertThat(shown).contains("retired-model", "ai.model")
                .doesNotContain("error.ai.modelUnavailable").doesNotContain("入力値");
        String shownEn = SafeErrorPolicy.resolvePersistedMessage(stored, messages(), Locale.ENGLISH);
        assertThat(shownEn).contains("retired-model").doesNotContain("AIモデル");
    }
}
