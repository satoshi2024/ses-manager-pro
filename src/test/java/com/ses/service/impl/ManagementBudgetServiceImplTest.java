package com.ses.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.csv.CsvImportResultDto;
import com.ses.entity.ManagementBudget;
import com.ses.mapper.ManagementBudgetMapper;
import com.ses.service.security.OrganizationScopeService;
import jakarta.validation.Validation;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** 予算の版の競合と、CSVの行ごとの取り込みを固定する（#985）。 */
class ManagementBudgetServiceImplTest {

    private static final String HEADER = "組織ID,原価部門ID,予算月,売上予算,粗利予算,稼働人数,採用人数,版,組織,原価部門\r\n";

    private final ManagementBudgetMapper mapper = mock(ManagementBudgetMapper.class);
    private final OrganizationScopeService scope = mock(OrganizationScopeService.class);
    private ManagementBudgetServiceImpl service;

    @BeforeEach
    void setUp() {
        if (TableInfoHelper.getTableInfo(ManagementBudget.class) == null) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ManagementBudget.class);
        }
        LocaleContextHolder.setLocale(Locale.JAPANESE);
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        service = new ManagementBudgetServiceImpl(scope,
                Validation.buildDefaultValidatorFactory().getValidator(), messages);
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        lenient().when(mapper.insert(any(ManagementBudget.class))).thenReturn(1);
    }

    private CsvImportResultDto importCsv(String body) {
        return service.importFromCsv(new MockMultipartFile("file", "budget.csv", "text/csv",
                ("\uFEFF" + HEADER + body).getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void 版が違う保存は409で拒否する() {
        lenient().when(mapper.selectOne(any())).thenReturn(existing(3));
        lenient().when(mapper.selectOne(any(), anyBoolean())).thenReturn(existing(3));

        BusinessException e = assertThrows(BusinessException.class, () -> service.upsert(existing(null), 2));

        assertEquals(409, e.getCode());
        verify(mapper, never()).updateById(any(ManagementBudget.class));
    }

    @Test
    void CSVは正しい行だけ取り込み失敗行は行番号と理由を返す() {
        doThrow(BusinessException.of(404, "error.organization.scope.notFound"))
                .when(scope).assertAllowedOrganization(9L);

        CsvImportResultDto result = importCsv("1,,2026/12/1,1000,300,5,1,,営業部,\r\n"
                + "2,,2026-12-01,,,,,,開発部,\r\n"
                + "3,,2026-12-01,-5,300,5,1,,管理部,\r\n"
                + "4,,2026-12-01,abc,300,5,1,,総務部,\r\n"
                + "9,,2026-12-01,1,1,1,1,,範囲外,\r\n"
                + "5,1\r\n");

        ArgumentCaptor<ManagementBudget> saved = ArgumentCaptor.forClass(ManagementBudget.class);
        verify(mapper, times(1)).insert(saved.capture());
        assertEquals(LocalDate.of(2026, 12, 1), saved.getValue().getBudgetMonth());
        assertEquals(1, result.getSuccessCount());
        assertEquals(java.util.List.of(4, 5, 6, 7),
                result.getErrors().stream().map(CsvImportResultDto.RowError::getLine).toList());
        assertTrue(result.getErrors().stream().noneMatch(e -> e.getMessage().startsWith("error.")),
                result.getErrors().toString());
        assertEquals("数値または日付の形式が正しくありません", result.getErrors().get(1).getMessage());
    }

    private static ManagementBudget existing(Integer version) {
        return ManagementBudget.builder().organizationId(1L).budgetMonth(LocalDate.of(2026, 12, 1))
                .revenue(BigDecimal.ONE).grossProfit(BigDecimal.ONE).utilizationCount(1).hireCount(1)
                .version(version).build();
    }
}
