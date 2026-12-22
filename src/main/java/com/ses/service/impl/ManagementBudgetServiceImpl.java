package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.exception.BusinessException;
import com.ses.common.exception.SafeErrorPolicy;
import com.ses.common.util.CsvUtils;
import com.ses.common.util.EntityProtectUtil;
import com.ses.dto.csv.CsvImportResultDto;
import com.ses.dto.organization.BudgetSaveRequest;
import com.ses.entity.ManagementBudget;
import com.ses.entity.CostCenter;
import com.ses.entity.OrganizationUnit;
import com.ses.mapper.ManagementBudgetMapper;
import com.ses.mapper.CostCenterMapper;
import com.ses.mapper.OrganizationUnitMapper;
import com.ses.service.ManagementBudgetService;
import com.ses.service.security.OrganizationScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;

/** 予算の一意性・金額・楽観ロックを扱うサービス。 */
@Service
@RequiredArgsConstructor
public class ManagementBudgetServiceImpl extends ServiceImpl<ManagementBudgetMapper, ManagementBudget>
        implements ManagementBudgetService {

    /** CSV一括取込の最大行数（ヘッダー除く）。 */
    private static final int MAX_CSV_ROWS = 200;
    /** 取り込みに使う列の数。 */
    private static final int CSV_VALUE_COLUMNS = 8;

    private final OrganizationScopeService organizationScopeService;
    private final jakarta.validation.Validator validator;
    private final MessageSource messageSource;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private OrganizationUnitMapper organizationUnitMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CostCenterMapper costCenterMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ManagementBudget upsert(ManagementBudget budget, Integer expectedVersion) {
        validate(budget);
        ManagementBudget existing = getOne(new LambdaQueryWrapper<ManagementBudget>()
                .eq(ManagementBudget::getOrganizationId, budget.getOrganizationId())
                .eq(budget.getCostCenterId() != null, ManagementBudget::getCostCenterId, budget.getCostCenterId())
                .isNull(budget.getCostCenterId() == null, ManagementBudget::getCostCenterId)
                .eq(ManagementBudget::getBudgetMonth, budget.getBudgetMonth()));
        if (existing == null) {
            if (expectedVersion != null) {
                throw BusinessException.of(409, "error.organization.budget.conflict");
            }
            budget.setVersion(0);
            try {
                save(budget);
            } catch (DuplicateKeyException e) {
                throw BusinessException.of(409, "error.organization.budget.conflict");
            }
            return budget;
        }
        if (expectedVersion == null || !expectedVersion.equals(existing.getVersion())) {
            throw BusinessException.of(409, "error.organization.budget.conflict");
        }
        budget.setId(existing.getId());
        // OptimisticLockerInnerInterceptor が version を検査し、成功時に +1 する。
        budget.setVersion(existing.getVersion());
        if (baseMapper.updateById(budget) != 1) {
            throw BusinessException.of(409, "error.organization.budget.conflict");
        }
        return budget;
    }

    @Override
    public List<ManagementBudget> listByMonth(LocalDate budgetMonth) {
        return list(new LambdaQueryWrapper<ManagementBudget>()
                .eq(ManagementBudget::getBudgetMonth, budgetMonth)
                .orderByAsc(ManagementBudget::getOrganizationId));
    }

    /**
     * 行ごとに検証し、正しい行だけを取り込む。検証と版の確認は書き込みより前に終わるため、
     * 失敗した行が途中まで書き込まれることはない（#985）。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public CsvImportResultDto importFromCsv(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw BusinessException.of("error.organization.budget.csvInvalid");
        }
        List<List<String>> rows;
        try (InputStream in = file.getInputStream()) {
            rows = CsvUtils.parse(in);
        } catch (IOException e) {
            throw BusinessException.of("error.organization.budget.csvInvalid");
        }
        // 一括操作の上限は全spec共通で200件（shared-standards §3）。
        // 1行ごとにSELECT+UPDATEが走るため、上限なしだと1トランザクションで接続を占有し続ける。
        if (rows.size() > MAX_CSV_ROWS + 1) {
            throw BusinessException.of("error.organization.budget.csvTooManyRows");
        }
        CsvImportResultDto result = new CsvImportResultDto();
        for (int i = 0; i < rows.size(); i++) {
            List<String> columns = rows.get(i);
            if (columns.stream().allMatch(String::isBlank) || (i == 0 && isHeader(columns))) {
                continue;
            }
            try {
                if (importRow(columns)) {
                    result.incrementSuccess();
                }
            } catch (BusinessException e) {
                result.addError(i + 1, SafeErrorPolicy.resolveBusinessMessage(
                        e, messageSource, LocaleContextHolder.getLocale()));
            } catch (IllegalArgumentException | DateTimeException e) {
                result.addError(i + 1, SafeErrorPolicy.resolveBusinessMessage(
                        BusinessException.of("error.organization.budget.csvValue"),
                        messageSource, LocaleContextHolder.getLocale()));
            }
        }
        return result;
    }

    /** 見出しは表示言語で変わるため、先頭の列が数値でないことで見分ける。 */
    private static boolean isHeader(List<String> columns) {
        return !columns.get(0).trim().matches("-?\\d+");
    }

    /** @return 取り込んだらtrue。値が全部空の行（テンプレートの未入力行）は飛ばしてfalse */
    private boolean importRow(List<String> columns) {
        // 9列目以降はテンプレートの参考列（組織名・原価部門名）で、取り込みには使わない。
        if (columns.size() < CSV_VALUE_COLUMNS || columns.size() > CSV_VALUE_COLUMNS + 2) {
            throw BusinessException.of("error.organization.budget.csvColumns");
        }
        if (columns.subList(3, 7).stream().allMatch(String::isBlank)) {
            return false;
        }
        BudgetSaveRequest request = new BudgetSaveRequest(
                Long.valueOf(columns.get(0).trim()), nullableLong(columns.get(1)), parseMonth(columns.get(2)),
                new BigDecimal(columns.get(3).trim()), new BigDecimal(columns.get(4).trim()),
                Integer.valueOf(columns.get(5).trim()), Integer.valueOf(columns.get(6).trim()),
                nullableInteger(columns.get(7)));
        validateRow(request);
        organizationScopeService.assertAllowedOrganization(request.organizationId());
        ManagementBudget budget = ManagementBudget.builder()
                .organizationId(request.organizationId()).costCenterId(request.costCenterId())
                .budgetMonth(request.budgetMonth()).revenue(request.revenue()).grossProfit(request.grossProfit())
                .utilizationCount(request.utilizationCount()).hireCount(request.hireCount())
                .version(request.version() == null ? 0 : request.version()).build();
        EntityProtectUtil.protectForCreate(budget);
        upsert(budget, request.version());
        return true;
    }

    /** 表計算ソフトで保存すると 2026-12-01 が 2026/12/1 に変わるため、両方と年月だけの形を受け付ける。 */
    private static LocalDate parseMonth(String value) {
        String[] parts = value.trim().split("[-/]");
        if (parts.length < 2 || parts.length > 3) {
            throw new IllegalArgumentException("budgetMonth");
        }
        return LocalDate.of(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                parts.length == 3 ? Integer.parseInt(parts[2]) : 1);
    }

    /** JSON経路の{@code @Valid}と同じ制約（必須・負数禁止）をCSVの1行へ適用する。 */
    private void validateRow(BudgetSaveRequest request) {
        if (!validator.validate(request).isEmpty()) {
            throw BusinessException.of("error.organization.budget.invalid");
        }
    }

    private Long nullableLong(String value) {
        return value == null || value.isBlank() ? null : Long.valueOf(value.trim());
    }

    private Integer nullableInteger(String value) {
        return value == null || value.isBlank() ? null : Integer.valueOf(value.trim());
    }

    private void validate(ManagementBudget budget) {
        if (budget == null || budget.getOrganizationId() == null || budget.getBudgetMonth() == null
                || budget.getRevenue() == null || budget.getGrossProfit() == null
                || budget.getUtilizationCount() == null || budget.getHireCount() == null
                || budget.getRevenue().signum() < 0 || budget.getGrossProfit().signum() < 0
                || budget.getUtilizationCount() < 0 || budget.getHireCount() < 0
                || exceedsBudgetAmount(budget.getRevenue()) || exceedsBudgetAmount(budget.getGrossProfit())) {
            throw BusinessException.of("error.organization.budget.invalid");
        }
        if (!budget.getBudgetMonth().equals(budget.getBudgetMonth().withDayOfMonth(1))) {
            throw BusinessException.of("error.organization.budget.month");
        }
        if (organizationUnitMapper != null && costCenterMapper != null) {
            LocalDate month = budget.getBudgetMonth();
            OrganizationUnit organization = organizationUnitMapper.selectById(budget.getOrganizationId());
            if (!isActive(organization, month)) {
                throw BusinessException.of("error.organization.budget.organizationInvalid");
            }
            if (budget.getCostCenterId() != null) {
                CostCenter center = costCenterMapper.selectById(budget.getCostCenterId());
                if (!isActive(center, month)
                        || !budget.getOrganizationId().equals(center.getOrganizationId())
                        || !java.util.Objects.equals(organization.getLegalEntityId(), center.getLegalEntityId())) {
                    throw BusinessException.of("error.organization.budget.costCenterMismatch");
                }
            }
        }
    }

    /** DECIMAL(15,0) を超える金額はDBエラー(500)にせず入力エラーにする（#602）。 */
    private static boolean exceedsBudgetAmount(BigDecimal value) {
        return value.abs().compareTo(new BigDecimal("1000000000000000")) >= 0
                || value.remainder(BigDecimal.ONE).signum() != 0;
    }

    private boolean isActive(OrganizationUnit organization, LocalDate date) {
        return organization != null && "有効".equals(organization.getStatus())
                && !organization.getValidFrom().isAfter(date)
                && (organization.getValidTo() == null || !organization.getValidTo().isBefore(date));
    }

    private boolean isActive(CostCenter center, LocalDate date) {
        return center != null && "有効".equals(center.getStatus())
                && !center.getValidFrom().isAfter(date)
                && (center.getValidTo() == null || !center.getValidTo().isBefore(date));
    }
}
