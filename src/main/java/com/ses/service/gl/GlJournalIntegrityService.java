package com.ses.service.gl;

import com.ses.common.constant.NotificationLinks;
import com.ses.dto.gl.GlJournalDtos.IntegrityMismatch;
import com.ses.dto.gl.GlJournalDtos.IntegrityReport;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 確定仕訳の貸借一致（三重防御の第3層）を全件点検するサービス。
 * 見出しの借方・貸方合計と、明細テーブルの集計が1円でも異なれば管理者に通知する。
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class GlJournalIntegrityService {

    private final GlEntryMapper entryMapper;
    private final NotificationService notificationService;

    public IntegrityReport checkTenant(String tenantId, boolean notifyOnMismatch) {
        return checkTenant(tenantId, null, notifyOnMismatch);
    }

    public IntegrityReport checkTenant(String tenantId, List<Long> legalEntityIds, boolean notifyOnMismatch) {
        List<Map<String, Object>> rows = (legalEntityIds != null && legalEntityIds.isEmpty())
                ? List.of()
                : entryMapper.findUnbalancedEntries(tenantId, legalEntityIds);
        List<IntegrityMismatch> mismatches = new ArrayList<>();
        if (rows != null) {
            for (Map<String, Object> row : rows) {
                IntegrityMismatch m = new IntegrityMismatch();
                m.setEntryId(asLong(col(row, "entryId")));
                m.setEntryNumber(asInt(col(row, "entryNumber")));
                m.setLegalEntityId(asLong(col(row, "legalEntityId")));
                m.setTransactionDate(asLocalDate(col(row, "transactionDate")));
                m.setHeaderDebit(asBigDecimal(col(row, "headerDebit")));
                m.setHeaderCredit(asBigDecimal(col(row, "headerCredit")));
                m.setLineDebit(asBigDecimal(col(row, "lineDebit")));
                m.setLineCredit(asBigDecimal(col(row, "lineCredit")));
                mismatches.add(m);
            }
        }
        IntegrityReport report = new IntegrityReport();
        report.setCheckedAt(LocalDateTime.now());
        report.setOk(mismatches.isEmpty());
        report.setMismatchCount(mismatches.size());
        report.setMismatches(mismatches);

        if (!mismatches.isEmpty() && notifyOnMismatch) {
            log.error("会計仕訳の貸借整合点検で不一致を検出しました: tenant={} count={}", tenantId, mismatches.size());
            notificationService.publish(
                    "GL_INTEGRITY_ERROR",
                    "会計仕訳の整合エラー",
                    "見出しと明細の合計が一致しない仕訳が " + mismatches.size() + " 件見つかりました。",
                    NotificationLinks.GENERAL_LEDGER_ENTRIES,
                    "gl-integrity-" + tenantId + "-" + LocalDate.now(),
                    "general-ledger"
            );
        }
        return report;
    }

    private static Object col(Map<String, Object> row, String key) {
        if (row == null) {
            return null;
        }
        if (row.containsKey(key)) {
            return row.get(key);
        }
        String upper = key.toUpperCase(java.util.Locale.ROOT);
        if (row.containsKey(upper)) {
            return row.get(upper);
        }
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static Long asLong(Object o) {
        if (o == null) {
            return null;
        }
        return o instanceof Number n ? n.longValue() : Long.valueOf(o.toString());
    }

    private static Integer asInt(Object o) {
        if (o == null) {
            return null;
        }
        return o instanceof Number n ? n.intValue() : Integer.valueOf(o.toString());
    }

    private static BigDecimal asBigDecimal(Object o) {
        if (o == null) {
            return BigDecimal.ZERO;
        }
        return o instanceof BigDecimal bd ? bd : new BigDecimal(o.toString());
    }

    private static LocalDate asLocalDate(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof LocalDate ld) {
            return ld;
        }
        if (o instanceof java.sql.Date sd) {
            return sd.toLocalDate();
        }
        return LocalDate.parse(o.toString());
    }
}
