package com.ses.controller.api;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.result.ApiResult;
import com.ses.common.util.CsvUtils;
import com.ses.dto.csv.CsvImportResultDto;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.service.EngineerService;
import com.ses.service.ProjectService;
import com.ses.service.RetentionRiskService;
import com.ses.service.csv.EngineerCsvService;
import com.ses.service.export.ExportConcurrencyLimiter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;

import java.io.BufferedWriter;
import java.io.IOException;
import java.net.URLEncoder;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.function.Function;

/**
 * CSV入出力API。
 * エンドポイントは既存の api_prefix（/api/engineers・/api/projects）配下に置き、
 * メニュー権限（engineer / project）をそのまま引き継ぐ。
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class CsvApiController {

    private final EngineerService engineerService;
    private final ProjectService projectService;
    private final EngineerCsvService engineerCsvService;
    private final RetentionRiskService retentionRiskService;
    private final com.ses.service.security.DataScopeService dataScopeService;
    private final com.ses.service.security.OrganizationScopeService organizationScopeService;
    private final com.ses.service.security.TenantOwnershipResolver tenantOwnershipResolver;
    private final org.springframework.context.MessageSource messageSource;

    /** 一覧（EngineerApiController）と同じ既知ステータス。未知値は一覧同様に0件へ倒す。 */
    private static final java.util.Set<String> ENGINEER_STATUSES =
            java.util.Set.of("稼動中", "Bench", "提案中", "退場予定");

    @Value("${app.export.batch-size:500}")
    private int configuredBatchSize;

    @Value("${app.export.max-rows:50000}")
    private int configuredMaxRows;

    @Value("${app.export.max-scan-rows:100000}")
    private int configuredMaxScanRows;

    @Value("${app.export.max-concurrent:2}")
    private int configuredMaxConcurrent;

    @PostConstruct
    void initializeExportLimits() {
        configuredBatchSize = configuredBatchSize <= 0 ? 500 : Math.min(2000, Math.max(100, configuredBatchSize));
        configuredMaxRows = configuredMaxRows > 0 ? configuredMaxRows : 50000;
        configuredMaxScanRows = configuredMaxScanRows > 0 ? configuredMaxScanRows : 100000;
        configuredMaxConcurrent = configuredMaxConcurrent > 0 ? configuredMaxConcurrent : 2;
        ExportConcurrencyLimiter.configure(configuredMaxConcurrent);
    }

    /** 要員一覧CSV出力（一覧の検索条件を反映）。 */
    @GetMapping("/api/engineers/export-csv")
    public void exportEngineers(
            @RequestParam(required = false) String fullName,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String employmentType,
            @RequestParam(required = false) List<Long> skillIds,
            @RequestParam(required = false) Long salesUserId,
            @RequestParam(required = false) String riskLevel,
            @RequestParam(required = false) Boolean accountLinked,
            HttpServletResponse response) throws IOException {

        ExportConcurrencyLimiter.acquire();
        try {
            // 一覧と同じく未知ステータスは0件（legacy値が残っていても画面に出ない行を出さない。#1011）。
            if (StringUtils.hasText(status) && !ENGINEER_STATUSES.contains(status)) {
                prepareCsvResponse(response, "要員一覧");
                try (BufferedWriter writer = writer(response)) {
                    engineerCsvService.writeCsvHeader(writer);
                }
                return;
            }
            LambdaQueryWrapper<Engineer> qw = new LambdaQueryWrapper<>();
            // tenant境界はfullAccess・scope無効でも常に効かせる（一覧のeffectiveEngineerIdsと同じ母集団。
            // tenant未設定・他tenantの行を出力に混ぜない。#1011）。
            String tenantId = com.ses.service.accounting.AccountingTenantContextHolder
                    .requireTenantContext();
            qw.eq(Engineer::getTenantId, tenantId);
            // 管理者・人事の出力は、画面の「退社済み」の条件に依らず退社済みを含める。他のロールには含めない（#1018）。
            if (!com.ses.service.security.ResignedEngineerVisibility.canViewResigned()) {
                qw.isNull(Engineer::getResignedAt);
            }
            if (StringUtils.hasText(fullName)) qw.like(Engineer::getFullName, LikeEscape.escape(fullName));
            if (StringUtils.hasText(status)) qw.eq(Engineer::getStatus, status);
            if (StringUtils.hasText(employmentType)) qw.eq(Engineer::getEmploymentType, employmentType);
            if (skillIds != null && !skillIds.isEmpty()) {
                for (Long skillId : skillIds) {
                    if (skillId != null) {
                        qw.apply("EXISTS (SELECT 1 FROM t_engineer_skill es "
                                        + "WHERE es.engineer_id = t_engineer.id AND es.skill_id = {0})",
                                skillId);
                    }
                }
            }
            if (salesUserId != null) {
                qw.apply("EXISTS (SELECT 1 FROM t_engineer_sales es "
                        + "WHERE es.engineer_id = t_engineer.id AND es.sales_user_id = {0} "
                        + "AND es.released_at IS NULL AND es.deleted_flag = 0)", salesUserId);
            }
            // ログインアカウント紐付けの絞り込みも一覧と同じ条件で反映する（#270）
            if (accountLinked != null) {
                qw.apply((accountLinked ? "EXISTS" : "NOT EXISTS")
                        + " (SELECT 1 FROM t_engineer_account_link l "
                        + "WHERE l.engineer_id = t_engineer.id AND l.tenant_id = {0})", tenantId);
            }
            // 組織scope∩DataScopeも一覧と同じ母集団にする（従来CSVはDataScopeだけだった。#1011）。
            java.util.Set<Long> allowedIds = com.ses.service.security.EffectiveScopeIds.engineerIds(
                    dataScopeService, organizationScopeService, LocalDate.now());
            if (allowedIds != null) {
                if (allowedIds.isEmpty()) {
                    prepareCsvResponse(response, "要員一覧");
                    try (BufferedWriter writer = writer(response)) {
                        engineerCsvService.writeCsvHeader(writer);
                    }
                    return;
                }
                qw.in(Engineer::getId, allowedIds);
            }
            qw.orderByDesc(Engineer::getId);
            boolean highRiskOnly = "high".equalsIgnoreCase(riskLevel);
            if (highRiskOnly) {
                assertWithinMaxRows(countHighRiskEngineers(qw));
                prepareCsvResponse(response, "要員一覧");
                try (BufferedWriter writer = writer(response)) {
                    engineerCsvService.writeCsvHeader(writer);
                    for (List<Engineer> rows : highRiskBatches(qw)) {
                        // 性別列は管理者・HRだけ（#1119）。列位置は取込互換のため残し、値だけ空にする。
                        com.ses.service.security.EngineerPiiVisibility.maskAllIfUnauthorized(rows);
                        engineerCsvService.writeCsvRows(rows, writer);
                    }
                }
                return;
            }
            assertWithinMaxRows(engineerService.count(qw));
            prepareCsvResponse(response, "要員一覧");
            try (BufferedWriter writer = writer(response)) {
                engineerCsvService.writeCsvHeader(writer);
                for (List<Engineer> rows : new BatchIterable<>(lastId -> {
                    LambdaQueryWrapper<Engineer> batch = qw.clone();
                    if (lastId != null) batch.lt(Engineer::getId, lastId);
                    batch.orderByDesc(Engineer::getId).last("LIMIT " + configuredBatchSize);
                    return engineerService.list(batch);
                }, rows -> highRiskOnly ? filterHighRisk(rows) : rows, Engineer::getId, configuredBatchSize)) {
                    // 性別列は管理者・HRだけ（#1119）。列位置は取込互換のため残し、値だけ空にする。
                    com.ses.service.security.EngineerPiiVisibility.maskAllIfUnauthorized(rows);
                    engineerCsvService.writeCsvRows(rows, writer);
                }
            }
        } finally {
            ExportConcurrencyLimiter.release();
        }
    }

    /*
     * 旧実装の全件List + byte[]経路は廃止済み。以下は案件CSVのストリーム出力。
     */
    /** 案件一覧CSV出力（一覧と同じ検索条件・同じ顧客母集団）。 */
    @GetMapping("/api/projects/export-csv")
    public void exportProjects(
            @RequestParam(required = false) String projectName,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) String customerName,
            HttpServletResponse response) throws IOException {

        ExportConcurrencyLimiter.acquire();
        try {
            LambdaQueryWrapper<Project> qw = new LambdaQueryWrapper<>();
            if (StringUtils.hasText(projectName)) qw.like(Project::getProjectName, LikeEscape.escape(projectName));
            if (StringUtils.hasText(status)) qw.eq(Project::getStatus, status);
            if (customerId != null) qw.eq(Project::getCustomerId, customerId);
            // 母集団は一覧（ProjectApiController.page）と同じ「tenant所有顧客∩DataScope∩組織scope」。
            // fullAccess・scope無効でもtenant境界は外れないため、顧客tenant未設定・他tenantの案件は出ない（#1011）。
            String tenantId = com.ses.service.accounting.AccountingTenantContextHolder
                    .requireTenantContext();
            java.util.Set<Long> allowedCustomerIds = effectiveCustomerIds(tenantId);
            if (allowedCustomerIds.isEmpty()) {
                prepareCsvResponse(response, "案件一覧");
                try (BufferedWriter writer = writer(response)) {
                    writeProjectHeader(writer);
                }
                return;
            }
            qw.in(Project::getCustomerId, allowedCustomerIds);
            if (StringUtils.hasText(customerName)) {
                qw.apply("EXISTS (SELECT 1 FROM m_customer c "
                                + "WHERE c.id = t_project.customer_id AND c.tenant_id = {0} "
                                + "AND c.deleted_flag = 0 AND c.company_name LIKE {1})",
                        tenantId, "%" + LikeEscape.escape(customerName) + "%");
            }
            qw.orderByDesc(Project::getId);
            assertWithinMaxRows(projectService.count(qw));
            prepareCsvResponse(response, "案件一覧");
            try (BufferedWriter writer = writer(response)) {
                writeProjectHeader(writer);
                for (List<Project> rows : new BatchIterable<>(lastId -> {
                    LambdaQueryWrapper<Project> batch = qw.clone();
                    if (lastId != null) batch.lt(Project::getId, lastId);
                    batch.orderByDesc(Project::getId).last("LIMIT " + configuredBatchSize);
                    return projectService.list(batch);
                }, rows -> rows, Project::getId, configuredBatchSize)) {
                    for (Project p : rows) {
                        CsvUtils.appendLine(writer,
                                nz(p.getProjectName()), nz(p.getCommercialFlow()),
                                enumLabel("projectStatus", p.getStatus()),
                                enumLabel("priority", p.getPriority()),
                                p.getUnitPriceMin() != null ? p.getUnitPriceMin().toPlainString() : "",
                                p.getUnitPriceMax() != null ? p.getUnitPriceMax().toPlainString() : "",
                                nz(p.getWorkLocation()),
                                p.getStartDate() != null ? p.getStartDate().toString() : "",
                                p.getEndDate() != null ? p.getEndDate().toString() : "");
                    }
                }
            }
        } finally {
            ExportConcurrencyLimiter.release();
        }
    }

    /** 要員CSVインポート（部分成功可）。 */
    @PostMapping("/api/engineers/import-csv")
    public ApiResult<CsvImportResultDto> importEngineers(@RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return ApiResult.error(400, messageSource.getMessage("error.csv.emptyFile", null, org.springframework.context.i18n.LocaleContextHolder.getLocale()));
        }
        try (var in = file.getInputStream()) {
            return ApiResult.success(engineerCsvService.importCsv(in));
        } catch (IOException e) {
            log.error("CSVインポートに失敗しました", e);
            return ApiResult.error(messageSource.getMessage("error.csv.importFailed", null, org.springframework.context.i18n.LocaleContextHolder.getLocale()));
        }
    }

    /** 一覧（ProjectApiController.effectiveCustomerIds）と同じ顧客母集団。null（無制限）は返さない。 */
    private java.util.Set<Long> effectiveCustomerIds(String tenantId) {
        java.util.Set<Long> ownedIds = new java.util.HashSet<>(tenantOwnershipResolver.resolveCustomerIds(tenantId));
        java.util.Set<Long> dataIds = dataScopeService.isScoped()
                ? dataScopeService.allowedCustomerIds() : null;
        if (dataIds != null) ownedIds.retainAll(dataIds);
        if (!organizationScopeService.hasFullAccess()) {
            ownedIds.retainAll(organizationScopeService.allowedCustomerIds(LocalDate.now()));
        }
        return ownedIds;
    }

    private void prepareCsvResponse(HttpServletResponse response, String baseName) {
        String fileName = baseName + "_" + LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd")) + ".csv";
        String encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
        response.setContentType(new MediaType("text", "csv", StandardCharsets.UTF_8).toString());
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded);
    }

    private BufferedWriter writer(HttpServletResponse response) throws IOException {
        return new BufferedWriter(new OutputStreamWriter(response.getOutputStream(), StandardCharsets.UTF_8));
    }

    private void writeProjectHeader(BufferedWriter writer) throws IOException {
        writer.write(CsvUtils.UTF8_BOM);
        CsvUtils.appendLine(writer,
                message("project.name", "案件名"), message("project.commercialFlow", "商流"),
                message("project.status", "ステータス"), message("project.priority", "優先度"),
                message("project.unitPriceMin", "単価下限"), message("project.unitPriceMax", "単価上限"),
                message("project.workLocation", "勤務地"), message("project.startDate", "開始予定日"),
                message("project.endDate", "終了予定日"));
    }

    private void assertWithinMaxRows(long count) {
        if (count > configuredMaxRows) {
            throw com.ses.common.exception.BusinessException.of("error.export.maxRows", configuredMaxRows);
        }
    }

    /** 出力の文言。画面の表示言語に依らず日本語に固定する（#1031）。 */
    private String message(String key, String japaneseDefault) {
        return messageSource == null ? japaneseDefault
                : messageSource.getMessage(key, null, japaneseDefault,
                        java.util.Locale.JAPANESE);
    }

    /** 案件一覧画面（SES.i18n.e）と同じ区分表示名。未知はそのまま。 */
    private String enumLabel(String group, String dbValue) {
        if (dbValue == null || dbValue.isBlank()) return "";
        String suffix = com.ses.common.i18n.EnumMappings.GROUPS
                .getOrDefault(group, java.util.Map.of()).get(dbValue);
        return suffix == null ? dbValue : message("enum." + group + "." + suffix, dbValue);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private long countHighRiskEngineers(LambdaQueryWrapper<Engineer> queryWrapper) {
        long candidateCount = engineerService.count(queryWrapper);
        if (candidateCount > configuredMaxScanRows) {
            throw com.ses.common.exception.BusinessException.of("error.export.maxScanRows", configuredMaxScanRows);
        }

        long count = 0;
        for (List<Engineer> rows : highRiskBatches(queryWrapper)) {
            count += rows.size();
            if (count > configuredMaxRows) return count;
        }
        return count;
    }

    private Iterable<List<Engineer>> highRiskBatches(LambdaQueryWrapper<Engineer> queryWrapper) {
        long[] scannedRows = {0L};
        return new BatchIterable<>(lastId -> {
            long remaining = configuredMaxScanRows - scannedRows[0];
            if (remaining <= 0) return List.of();
            LambdaQueryWrapper<Engineer> batch = queryWrapper.clone();
            if (lastId != null) batch.lt(Engineer::getId, lastId);
            int limit = (int) Math.min(configuredBatchSize, remaining);
            batch.orderByDesc(Engineer::getId).last("LIMIT " + limit);
            List<Engineer> fetched = engineerService.list(batch);
            if (fetched.size() > remaining) {
                fetched = fetched.subList(0, (int) remaining);
            }
            scannedRows[0] += fetched.size();
            return fetched;
        }, this::filterHighRisk, Engineer::getId, configuredBatchSize);
    }

    private List<Engineer> filterHighRisk(List<Engineer> rows) {
        java.util.Set<Long> highRiskIds = retentionRiskService.scoreBatchFor(rows).entrySet().stream()
                .filter(entry -> entry.getValue() != null && entry.getValue().isHighRisk())
                .map(java.util.Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toSet());
        return rows.stream().filter(engineer -> highRiskIds.contains(engineer.getId())).toList();
    }

    private static final class BatchIterable<S, T> implements Iterable<List<T>> {
        private final Function<Long, List<S>> fetcher;
        private final Function<List<S>, List<T>> mapper;
        private final Function<S, Long> idExtractor;
        private final int batchSize;

        private BatchIterable(Function<Long, List<S>> fetcher, Function<List<S>, List<T>> mapper,
                              Function<S, Long> idExtractor, int batchSize) {
            this.fetcher = fetcher;
            this.mapper = mapper;
            this.idExtractor = idExtractor;
            this.batchSize = batchSize;
        }

        @Override
        public Iterator<List<T>> iterator() {
            return new Iterator<>() {
                private Long lastId;
                private List<S> pending;
                private boolean finished;

                @Override
                public boolean hasNext() {
                    if (pending == null && !finished) {
                        pending = fetcher.apply(lastId);
                        if (pending == null || pending.isEmpty()) finished = true;
                    }
                    return pending != null && !pending.isEmpty();
                }

                @Override
                public List<T> next() {
                    if (!hasNext()) throw new NoSuchElementException();
                    List<S> current = pending;
                    pending = null;
                    Long nextId = idExtractor.apply(current.get(current.size() - 1));
                    if (nextId == null || nextId.equals(lastId) || current.size() < batchSize) finished = true;
                    lastId = nextId;
                    return mapper.apply(current);
                }
            };
        }
    }
}


