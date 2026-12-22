package com.ses.controller.api;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.result.ApiResult;
import com.ses.common.util.CsvUtils;
import com.ses.common.util.EntityProtectUtil;
import com.ses.dto.csv.CsvImportResultDto;
import com.ses.dto.organization.BudgetSaveRequest;
import com.ses.dto.accounting.ManagementAccountingSummaryDto;
import com.ses.entity.CostCenter;
import com.ses.entity.ManagementBudget;
import com.ses.entity.MonthlyAccountingDimension;
import com.ses.entity.OrganizationUnit;
import com.ses.mapper.CostCenterMapper;
import com.ses.mapper.ManagementBudgetMapper;
import com.ses.mapper.MonthlyAccountingDimensionMapper;
import com.ses.service.ManagementBudgetService;
import com.ses.service.ManagementAccountingService;
import com.ses.service.security.OrganizationScopeService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 月次snapshotと予算API。読取は組織scopeをSQL条件として適用する。 */
@RestController
@RequestMapping("/api/management-accounting")
@RequiredArgsConstructor
public class ManagementAccountingApiController {

    private final ManagementBudgetService budgetService;
    private final ManagementAccountingService managementAccountingService;
    private final ManagementBudgetMapper budgetMapper;
    private final MonthlyAccountingDimensionMapper dimensionMapper;
    private final OrganizationScopeService organizationScopeService;
    private final MessageSource messageSource;
    private final CostCenterMapper costCenterMapper;

    @GetMapping("/summary")
    public ApiResult<ManagementAccountingSummaryDto> summary(@RequestParam String month,
            @RequestParam(required = false) Long legalEntityId, @RequestParam(required = false) Long organizationId,
            @RequestParam(required = false) Long costCenterId, @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long projectId, @RequestParam(required = false) Long salesUserId) {
        return ApiResult.success(managementAccountingService.summary(month, legalEntityId, organizationId,
                costCenterId, customerId, projectId, salesUserId));
    }

    /** exportはsummaryと同じSQL母集団をCSV化する。画面取得後の再絞り込みは行わない。 */
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@RequestParam String month,
            @RequestParam(required = false) Long legalEntityId, @RequestParam(required = false) Long organizationId,
            @RequestParam(required = false) Long costCenterId, @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long projectId, @RequestParam(required = false) Long salesUserId) {
        ManagementAccountingSummaryDto summary = managementAccountingService.summary(month, legalEntityId, organizationId,
                costCenterId, customerId, projectId, salesUserId);
        // 予実行と内訳行を1ファイルに出す。level列で粒度を明示し、予算列は予実行にだけ値を入れる
        // （内訳粒度には予算が存在しないため、そこへ予算差を出すと必ず誤った数字になる）。
        // 出力は共通の CsvUtils を使う。独自実装にすると引用規則とCSVインジェクション対策が
        // 他のexportと分岐する（本specの「既存資産再利用」規約）。
        StringBuilder csv = new StringBuilder();
        // ヘッダーと粒度は画面と同じ表示名・言語で出す（#601）。名称列をIDの隣に置き、
        // 外部ファイル単体でも原価部門・顧客・案件・営業を判別できるようにする。
        CsvUtils.appendLine(csv, msg("managementAccounting.csv.level"),
                msg("managementAccounting.organizationId"), msg("managementAccounting.organization"),
                msg("managementAccounting.costCenterId"), msg("organization.costCenter"),
                msg("managementAccounting.customerId"), msg("managementAccounting.customer"),
                msg("managementAccounting.projectId"), msg("managementAccounting.project"),
                msg("managementAccounting.salesUserId"), msg("managementAccounting.salesUser"),
                msg("managementAccounting.revenue"), msg("managementAccounting.cost"),
                msg("managementAccounting.grossProfit"), msg("managementAccounting.budgetRevenue"),
                msg("managementAccounting.budgetGrossProfit"), msg("managementAccounting.budgetVariance"),
                msg("managementAccounting.grossProfitVariance"), msg("managementAccounting.waitCost"));
        for (ManagementAccountingSummaryDto.Row row : summary.getRows()) {
            CsvUtils.appendLine(csv, msg("managementAccounting.csv.summary"),
                    csvValue(row.getOrganizationId()), csvValue(row.getOrganizationName()),
                    csvValue(row.getCostCenterId()), csvValue(row.getCostCenterName()),
                    "", "", "", "", "", "",
                    csvValue(row.getRevenue()), csvValue(row.getCost()), csvValue(row.getGrossProfit()),
                    csvValue(row.getBudgetRevenue()), csvValue(row.getBudgetGrossProfit()),
                    csvValue(row.getRevenueVariance()), csvValue(row.getGrossProfitVariance()),
                    csvValue(row.getWaitCost()));
        }
        for (ManagementAccountingSummaryDto.Detail detail : summary.getDetails()) {
            CsvUtils.appendLine(csv, msg("managementAccounting.detail"),
                    csvValue(detail.getOrganizationId()), csvValue(detail.getOrganizationName()),
                    csvValue(detail.getCostCenterId()), csvValue(detail.getCostCenterName()),
                    csvValue(detail.getCustomerId()), csvValue(detail.getCustomerName()),
                    csvValue(detail.getProjectId()), csvValue(detail.getProjectName()),
                    csvValue(detail.getSalesUserId()), csvValue(detail.getSalesUserName()),
                    csvValue(detail.getRevenue()), csvValue(detail.getCost()), csvValue(detail.getGrossProfit()),
                    "", "", "", "", "");
        }
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=management-accounting-" + month + ".csv")
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body(("\uFEFF" + csv).getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/drilldown")
    public ApiResult<ManagementAccountingSummaryDto> drilldown(@RequestParam String month,
            @RequestParam(required = false) Long legalEntityId, @RequestParam(required = false) Long organizationId,
            @RequestParam(required = false) Long costCenterId, @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long projectId, @RequestParam(required = false) Long salesUserId) {
        return summary(month, legalEntityId, organizationId, costCenterId, customerId, projectId, salesUserId);
    }

    @GetMapping("/budgets")
    public ApiResult<List<ManagementBudget>> budgets(@RequestParam LocalDate month) {
        LambdaQueryWrapper<ManagementBudget> query = new LambdaQueryWrapper<ManagementBudget>()
                .eq(ManagementBudget::getBudgetMonth, month).orderByAsc(ManagementBudget::getOrganizationId);
        organizationScopeService.applyOrganizationScope(query, ManagementBudget::getOrganizationId, month);
        return ApiResult.success(budgetMapper.selectList(query));
    }

    /**
     * 予算CSVのテンプレート。見えている組織を1行ずつ並べ、登録済みの予算は値と版を入れて返す（#985）。
     * そのまま値を直して取り込めば、版を手で調べなくても上書きできる。
     */
    @GetMapping("/budgets/csv-template")
    public ResponseEntity<byte[]> budgetCsvTemplate(@RequestParam LocalDate month) {
        LocalDate first = month.withDayOfMonth(1);
        List<ManagementBudget> budgets = budgets(first).getData();
        Map<Long, List<ManagementBudget>> byOrganization = budgets.stream()
                .collect(Collectors.groupingBy(ManagementBudget::getOrganizationId));
        List<Long> centerIds = budgets.stream().map(ManagementBudget::getCostCenterId)
                .filter(java.util.Objects::nonNull).distinct().toList();
        Map<Long, String> centerNames = centerIds.isEmpty() ? Map.of()
                : costCenterMapper.selectByIds(centerIds).stream()
                .collect(Collectors.toMap(CostCenter::getId, CostCenter::getName));
        StringBuilder csv = new StringBuilder();
        CsvUtils.appendLine(csv, msg("managementAccounting.organizationId"), msg("managementAccounting.costCenterId"),
                msg("managementAccounting.budget.month"), msg("managementAccounting.budgetRevenue"),
                msg("managementAccounting.budgetGrossProfit"), msg("managementAccounting.budget.utilization"),
                msg("managementAccounting.budget.hire"), msg("managementAccounting.budget.version"),
                msg("managementAccounting.organization"), msg("organization.costCenter"));
        for (OrganizationUnit unit : organizationScopeService.listVisibleOrganizations(null, first)) {
            List<ManagementBudget> existing = byOrganization.getOrDefault(unit.getId(), List.of());
            if (existing.stream().noneMatch(budget -> budget.getCostCenterId() == null)) {
                CsvUtils.appendLine(csv, csvValue(unit.getId()), "", first.toString(), "", "", "", "", "",
                        csvValue(unit.getName()), "");
            }
            for (ManagementBudget budget : existing) {
                CsvUtils.appendLine(csv, csvValue(unit.getId()), csvValue(budget.getCostCenterId()), first.toString(),
                        csvValue(budget.getRevenue()), csvValue(budget.getGrossProfit()),
                        csvValue(budget.getUtilizationCount()), csvValue(budget.getHireCount()),
                        csvValue(budget.getVersion()), csvValue(unit.getName()),
                        budget.getCostCenterId() == null ? "" : csvValue(centerNames.get(budget.getCostCenterId())));
            }
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=budget-" + first.toString().substring(0, 7) + ".csv")
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body((CsvUtils.UTF8_BOM + csv).getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping("/budgets")
    public ApiResult<ManagementBudget> saveBudget(@Valid @RequestBody BudgetSaveRequest request) {
        organizationScopeService.assertAllowedOrganization(request.organizationId());
        ManagementBudget budget = ManagementBudget.builder()
                .organizationId(request.organizationId()).costCenterId(request.costCenterId())
                .budgetMonth(request.budgetMonth()).revenue(request.revenue()).grossProfit(request.grossProfit())
                .utilizationCount(request.utilizationCount()).hireCount(request.hireCount())
                .version(request.version() == null ? 0 : request.version()).build();
        EntityProtectUtil.protectForCreate(budget);
        return ApiResult.success(budgetService.upsert(budget, request.version()));
    }

    /**
     * 予算CSVを全行検証し、既存行はversion付きupsertする。
     * ヘッダー: organizationId,costCenterId,budgetMonth,revenue,grossProfit,utilizationCount,hireCount,version
     */
    @PostMapping(value = "/budgets/csv", consumes = "multipart/form-data")
    public ApiResult<CsvImportResultDto> importBudgetCsv(@RequestPart("file") MultipartFile file) {
        return ApiResult.success(budgetService.importFromCsv(file));
    }

    @GetMapping("/snapshots")
    public ApiResult<List<MonthlyAccountingDimension>> snapshots(@RequestParam LocalDate month) {
        LambdaQueryWrapper<MonthlyAccountingDimension> query = new LambdaQueryWrapper<MonthlyAccountingDimension>()
                .eq(MonthlyAccountingDimension::getWorkMonth, month)
                .orderByAsc(MonthlyAccountingDimension::getId);
        organizationScopeService.applyOrganizationScope(query, MonthlyAccountingDimension::getOrganizationId, month);
        return ApiResult.success(dimensionMapper.selectList(query));
    }

    private String msg(String key) {
        return messageSource.getMessage(key, null, LocaleContextHolder.getLocale());
    }

    /** null を空文字にするだけ。引用とCSVインジェクション対策は {@link CsvUtils} が行う。 */
    private String csvValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
