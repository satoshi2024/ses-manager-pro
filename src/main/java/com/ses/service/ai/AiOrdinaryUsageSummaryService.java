package com.ses.service.ai;

import com.ses.dto.ai.AiEvaluationDashboardDto;
import com.ses.entity.AuditLog;
import com.ses.mapper.AuditLogMapper;
import com.ses.service.SystemConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通常用途（チャット・マッチング・提案文・取込解析）の当月の利用量と費用の目安（#1280）。
 *
 * <p>外部送信の監査（{@code t_audit_log} のRESULT行）に残るtoken数を用途ごとに足し、
 * システム設定の単価を掛ける。取込解析は推薦の実行記録（{@code t_ai_recommendation_run}）を
 * 残さないため、版の一覧ではなくここで見せる。費用は表示時の単価で計算した目安で、
 * providerの請求額ではない。</p>
 */
@Service
@RequiredArgsConstructor
public class AiOrdinaryUsageSummaryService {

    public static final String PRICE_INPUT = "ai.price.input-yen-per-million-tokens";
    public static final String PRICE_OUTPUT = "ai.price.output-yen-per-million-tokens";

    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000L);
    private static final Pattern PURPOSE = Pattern.compile("(?:^|;)purpose=([^;]*)");
    private static final Pattern OUTCOME = Pattern.compile("(?:^|;)outcome=([^;]*)");
    private static final Pattern INPUT = Pattern.compile("(?:^|;)inTok=([0-9]+)");
    private static final Pattern OUTPUT = Pattern.compile("(?:^|;)outTok=([0-9]+)");
    private static final Pattern THINKING = Pattern.compile("(?:^|;)thinkTok=([0-9]+)");

    private final AuditLogMapper auditLogMapper;
    private final SystemConfigService systemConfigService;

    /** 指定した日の属する月（JST）の、用途ごとの利用量。 */
    public List<AiEvaluationDashboardDto.UsageRow> monthlyUsage(String tenantId, LocalDate today) {
        LocalDateTime since = YearMonth.from(today).atDay(1).atStartOfDay();
        List<AuditLog> rows = auditLogMapper.selectOrdinaryAiExternalSendForLimits(
                since, "&tenant=" + AiExternalSendAuditor.part(tenantId) + "&", null, null, null);
        Map<String, AiEvaluationDashboardDto.UsageRow> byUseCase = new TreeMap<>();
        for (AuditLog row : rows == null ? List.<AuditLog>of() : rows) {
            if (!AiExternalSendAuditor.APPLICATION_RESULT.equals(row.getApplicationCode())
                    || "NOT_STARTED".equals(text(OUTCOME, row.getAfterState()))) {
                continue;
            }
            String useCase = text(PURPOSE, row.getBeforeState());
            if (useCase == null) {
                continue;
            }
            AiEvaluationDashboardDto.UsageRow usage = byUseCase.computeIfAbsent(useCase, key -> {
                AiEvaluationDashboardDto.UsageRow created = new AiEvaluationDashboardDto.UsageRow();
                created.setUseCase(key);
                return created;
            });
            usage.setRequestCount(usage.getRequestCount() + 1);
            String input = text(INPUT, row.getAfterState());
            if (input == null) {
                // 応答が返らず token 数が分からない送信は、費用に入らないことを件数で示す。
                usage.setUnmeasuredCount(usage.getUnmeasuredCount() + 1);
                continue;
            }
            usage.setTokenInput(usage.getTokenInput() + Long.parseLong(input));
            usage.setTokenOutput(usage.getTokenOutput()
                    + number(OUTPUT, row.getAfterState()) + number(THINKING, row.getAfterState()));
        }
        BigDecimal inputPrice = systemConfigService.getDecimal(PRICE_INPUT, BigDecimal.ZERO);
        BigDecimal outputPrice = systemConfigService.getDecimal(PRICE_OUTPUT, BigDecimal.ZERO);
        // 片方だけの単価で計算すると実際より小さい額を見せるため、両方そろうまで費用を出さない。
        if (inputPrice.signum() > 0 && outputPrice.signum() > 0) {
            byUseCase.values().forEach(usage -> usage.setCostJpy(
                    inputPrice.multiply(BigDecimal.valueOf(usage.getTokenInput()))
                            .add(outputPrice.multiply(BigDecimal.valueOf(usage.getTokenOutput())))
                            .divide(MILLION, 2, RoundingMode.HALF_UP)));
        }
        return new ArrayList<>(byUseCase.values());
    }

    private static long number(Pattern pattern, String state) {
        String value = text(pattern, state);
        return value == null ? 0L : Long.parseLong(value);
    }

    private static String text(Pattern pattern, String state) {
        if (state == null) {
            return null;
        }
        Matcher matcher = pattern.matcher(state);
        return matcher.find() ? matcher.group(1) : null;
    }
}
