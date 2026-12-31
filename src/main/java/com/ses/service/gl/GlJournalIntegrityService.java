package com.ses.service.gl;

import com.ses.common.constant.NotificationLinks;
import com.ses.dto.gl.GlJournalDtos.IntegrityMismatch;
import com.ses.dto.gl.GlJournalDtos.IntegrityReport;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.notification.NotificationFallbackPublisher;
import com.ses.service.notification.NotificationMessageText;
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
    private final NotificationFallbackPublisher fallbackPublisher;
    private final java.time.Clock clock;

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
            notifyAdmins(tenantId, mismatches.size());
        }
        return report;
    }

    /**
     * 管理者へ個別に通知する（#1679）。
     * 宛先なしの {@code publish} は全体配信へ落とさない規約（#797）で破棄されるため使わない。
     * 管理者は tenant 内の全法人が範囲のため件数はそのまま知らせ、法人の絞り込みはしない。
     * 管理者が居なければ SYSTEM 通知として残し、1人への失敗で残りの宛先を止めない。
     * 同じ日の再実行は dedupe キー（受信者ごとに付く）で1回に抑える。
     */
    private void notifyAdmins(String tenantId, int mismatchCount) {
        String title = NotificationMessageText.keyForm("gl.integrity.notification.title");
        String message = NotificationMessageText.keyForm(
                "gl.integrity.notification.message", mismatchCount);
        String dedupeKey = "gl-integrity-" + tenantId + "-" + LocalDate.now(clock);
        AccountingTenantContextHolder.runWithTenant(tenantId, () -> {
            List<Long> adminIds = fallbackPublisher.activeAdminIds(tenantId);
            if (adminIds.isEmpty()) {
                log.warn("整合点検の通知先（管理者）がいないためSYSTEM通知として残します: tenant={}", tenantId);
                notificationService.publish("SYSTEM", title, message,
                        NotificationLinks.GENERAL_LEDGER_ENTRIES, dedupeKey, "general-ledger");
                return;
            }
            for (Long adminId : adminIds) {
                try {
                    notificationService.publishToUser(adminId, "GL_INTEGRITY_ERROR", title, message,
                            NotificationLinks.GENERAL_LEDGER_ENTRIES, dedupeKey, "general-ledger");
                } catch (Exception e) {
                    log.error("整合点検の通知に失敗しました: tenant={} userId={}", tenantId, adminId, e);
                }
            }
        });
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
