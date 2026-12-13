package com.ses.service.servicedesk.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.servicedesk.ServiceRequestDto;
import com.ses.dto.servicedesk.ServiceSlaClockDto;
import com.ses.service.servicedesk.ServiceRequestService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.time.LocalDateTime;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * サービスデスクCSV出力の打ち切り表示（RB-NF02 review P3-5）。上限（1000件）で打ち切った時だけ、
 * 利用者のlocaleの文言で末尾に注記行を出す。文言は同梱のbundle（{@code messages*.properties}）から引く。
 */
@ExtendWith(MockitoExtension.class)
class ServiceRequestExportServiceImplTest {

    @Mock
    private ServiceRequestService serviceRequestService;

    private ServiceRequestExportServiceImpl exportService;

    @BeforeEach
    void setUp() {
        ResourceBundleMessageSource messageSource = new ResourceBundleMessageSource();
        messageSource.setBasename("messages");
        messageSource.setDefaultEncoding(StandardCharsets.UTF_8.name());
        messageSource.setFallbackToSystemLocale(false);
        exportService = new ServiceRequestExportServiceImpl(serviceRequestService, messageSource);
    }

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void 上限で打ち切った時は末尾に利用者のlocaleで注記行を出す() {
        when(serviceRequestService.searchInternalRequests(eq(1), eq(1000), any(), any(), any(), any(), any()))
                .thenReturn(page(1000, 1234));

        LocaleContextHolder.setLocale(Locale.JAPANESE);
        List<String> ja = exportLines();
        assertEquals(1 + 1000 + 1, ja.size(), "ヘッダー + 1000件 + 注記1行");
        assertEquals("\"※出力上限（1000件）に達したため、該当する1234件のうち新しい順に1000件だけを出力しました。"
                + "検索条件を絞って再度出力してください。\"", ja.get(ja.size() - 1));

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        List<String> en = exportLines();
        assertEquals(1 + 1000 + 1, en.size());
        assertTrue(en.get(en.size() - 1).contains("only the newest 1000 of 1234 matching inquiries"),
                en.get(en.size() - 1));
    }

    @Test
    void 上限以内なら注記行を出さない() {
        when(serviceRequestService.searchInternalRequests(eq(1), eq(1000), any(), any(), any(), any(), any()))
                .thenReturn(page(3, 3));
        LocaleContextHolder.setLocale(Locale.JAPANESE);

        List<String> lines = exportLines();

        assertEquals(1 + 3, lines.size(), "ヘッダー + 3件");
        assertTrue(lines.stream().noneMatch(line -> line.contains("出力上限")), String.join("\n", lines));
    }

    @Test
    void 未応答未解決は達成ではなく未応答未解決と出力する() {
        LocalDateTime deadline = LocalDateTime.of(2026, 12, 14, 13, 0);
        List<ServiceRequestDto> rows = List.of(
                // 期限前・未応答・未解決（#337の再現行）
                ServiceRequestDto.builder().id(1L).requestNo("REQ-1").status("RECEIVED")
                        .slaClock(ServiceSlaClockDto.builder().responseDeadline(deadline).resolveDeadline(deadline)
                                .responseBreached(false).resolveBreached(false).status("RUNNING").build())
                        .build(),
                // 応答・解決の実績あり
                ServiceRequestDto.builder().id(2L).requestNo("REQ-2").status("RESOLVED")
                        .firstResponseAt(deadline).resolvedAt(deadline)
                        .slaClock(ServiceSlaClockDto.builder().firstRespondedAt(deadline).resolvedAt(deadline)
                                .responseBreached(false).resolveBreached(false).status("COMPLETED").build())
                        .build(),
                // 違反
                ServiceRequestDto.builder().id(3L).requestNo("REQ-3").status("IN_PROGRESS")
                        .slaClock(ServiceSlaClockDto.builder().responseBreached(true).resolveBreached(true)
                                .status("RUNNING").build())
                        .build(),
                // 再オープン後: 本体の初回応答日時は残るが現在ラウンドは未応答
                ServiceRequestDto.builder().id(4L).requestNo("REQ-4").status("IN_PROGRESS")
                        .firstResponseAt(deadline)
                        .slaClock(ServiceSlaClockDto.builder().roundNo(2).firstRespondedAt(null)
                                .responseBreached(false).resolveBreached(false).status("RUNNING").build())
                        .build());
        Page<ServiceRequestDto> page = new Page<>(1, 1000, rows.size());
        page.setRecords(rows);
        when(serviceRequestService.searchInternalRequests(eq(1), eq(1000), any(), any(), any(), any(), any()))
                .thenReturn(page);
        LocaleContextHolder.setLocale(Locale.JAPANESE);

        List<String> lines = exportLines();

        assertTrue(lines.get(1).contains(",未応答,") && lines.get(1).contains(",未解決,"), lines.get(1));
        assertEquals(2, lines.get(2).split("達成", -1).length - 1, lines.get(2));
        assertEquals(2, lines.get(3).split("違反", -1).length - 1, lines.get(3));
        assertTrue(lines.get(4).contains(",未応答,"), lines.get(4));
    }


    @Test
    void カテゴリ優先度ステータスは内部コードではなく表示名で出力する() {
        List<ServiceRequestDto> rows = List.of(
                ServiceRequestDto.builder().id(1L).requestNo("REQ-1").customerName("架空青葉商事株式会社")
                        .category("CONTRACT").priority("P2").status("RECEIVED").subject("件名1").build(),
                ServiceRequestDto.builder().id(2L).requestNo("REQ-2").customerName("架空虹ヶ丘印刷株式会社")
                        .category("OTHER").priority("P0").status("WAITING_CUSTOMER").subject("件名2").build(),
                ServiceRequestDto.builder().id(3L).requestNo("REQ-3")
                        .category("SYSTEM").priority("P3").status("CLOSED").subject("件名3").build());
        Page<ServiceRequestDto> page = new Page<>(1, 1000, rows.size());
        page.setRecords(rows);
        when(serviceRequestService.searchInternalRequests(eq(1), eq(1000), any(), any(), any(), any(), any()))
                .thenReturn(page);
        LocaleContextHolder.setLocale(Locale.JAPANESE);

        List<String> lines = exportLines();

        assertTrue(lines.get(1).startsWith("\"REQ-1\",\"架空青葉商事株式会社\",\"契約関連\",\"中 (P2)\",\"受付\","),
                lines.get(1));
        assertTrue(lines.get(2).contains("\"その他\",\"緊急 (P0)\",\"顧客確認待ち\","), lines.get(2));
        assertTrue(lines.get(3).contains("\"システム障害\",\"低 (P3)\",\"終了\","), lines.get(3));
        assertTrue(lines.stream().noneMatch(line -> line.contains("CONTRACT") || line.contains("WAITING_CUSTOMER")),
                String.join("\n", lines));
    }


    private List<String> exportLines() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        exportService.exportRequestsToCsv(out, null, null, null, null, null);
        byte[] bytes = out.toByteArray();
        // 先頭3byteはUTF-8 BOM
        return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8).lines().toList();
    }

    private Page<ServiceRequestDto> page(int records, long total) {
        List<ServiceRequestDto> rows = new ArrayList<>();
        for (int i = 0; i < records; i++) {
            rows.add(ServiceRequestDto.builder().id((long) i + 1).requestNo("REQ-" + (i + 1)).build());
        }
        Page<ServiceRequestDto> page = new Page<>(1, 1000, total);
        page.setRecords(rows);
        return page;
    }
}
