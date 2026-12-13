package com.ses.service.servicedesk.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.servicedesk.ServiceRequestDto;
import com.ses.dto.servicedesk.ServiceSlaClockDto;
import com.ses.common.util.CsvUtils;
import com.ses.service.servicedesk.ServiceRequestExportService;
import com.ses.service.servicedesk.ServiceRequestService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;

import java.io.BufferedWriter;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class ServiceRequestExportServiceImpl implements ServiceRequestExportService {

    /** 上限で打ち切った時にCSV末尾へ出す注記の文言key（{0}=出力件数、{1}=該当件数）。 */
    static final String TRUNCATED_NOTE_KEY = "servicedesk.export.truncated";

    private final ServiceRequestService serviceRequestService;
    private final MessageSource messageSource;

    @Override
    public void exportRequestsToCsv(OutputStream outputStream, String keyword, String status, String priority, String category, Long customerId) {
        try {
            // UTF-8 BOM 出力 (Excel 対応)
            outputStream.write(0xEF);
            outputStream.write(0xBB);
            outputStream.write(0xBF);

            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(outputStream, StandardCharsets.UTF_8));

            // ヘッダー行
            writer.write("リクエスト番号,顧客名,カテゴリ,優先度,ステータス,件名,初回応答期限,初回応答日時,SLA応答超過,解決期限,解決日時,SLA解決超過,CSATスコア,起票日時");
            writer.newLine();

            // 最大 1000 件取得。PaginationInnerInterceptor の maxLimit（PageUtils.MAX_PAGE_SIZE）を超える指定は
            // 丸められるため、以前の「2000件」は実際には1000件だった（P3-N2-3）。上限は実際の値で指定し、超過分は出力しない。
            Page<ServiceRequestDto> page = serviceRequestService.searchInternalRequests(1,
                    (int) com.ses.common.util.PageUtils.MAX_PAGE_SIZE, keyword, status, priority, category, customerId);
            List<ServiceRequestDto> records = page.getRecords();
            boolean truncated = page.getTotal() > records.size();
            if (truncated) {
                // 件数だけを記録する（検索条件・顧客名等は出さない）。
                log.warn("サービスデスクCSV出力を上限件数で打ち切りました: total={} exported={}",
                        page.getTotal(), records.size());
            }

            for (ServiceRequestDto r : records) {
                String reqNo = escapeCsv(CsvUtils.sanitizeForSpreadsheet(r.getRequestNo()));
                String custName = escapeCsv(CsvUtils.sanitizeForSpreadsheet(r.getCustomerName()));
                String cat = escapeCsv(CsvUtils.sanitizeForSpreadsheet(categoryLabel(r.getCategory())));
                String prio = escapeCsv(CsvUtils.sanitizeForSpreadsheet(priorityLabel(r.getPriority())));
                String st = escapeCsv(CsvUtils.sanitizeForSpreadsheet(statusLabel(r.getStatus())));
                String sub = escapeCsv(CsvUtils.sanitizeForSpreadsheet(r.getSubject()));

                ServiceSlaClockDto clock = r.getSlaClock();
                String respDead = clock != null && clock.getResponseDeadline() != null ? clock.getResponseDeadline().toString().replace('T', ' ') : "";
                // 初回応答日時は現在ラウンドのclock値に揃える（#337）。再オープン後は本体の
                // 初回応答日時（1回目ラウンドの値）が残るため、それを出すとSLA判定（未応答）と食い違う。
                java.time.LocalDateTime firstRespondedAt = clock != null
                        ? clock.getFirstRespondedAt() : r.getFirstResponseAt();
                String firstResp = firstRespondedAt != null ? firstRespondedAt.toString().replace('T', ' ') : "";
                String respBreached = slaJudgement(
                        clock != null && Boolean.TRUE.equals(clock.getResponseBreachTimeUnknown()),
                        clock != null && Boolean.TRUE.equals(clock.getResponseBreached()),
                        // 現在ラウンドの実績で判定する。再オープン後は本体の初回応答日時が残っていても未応答（#337）。
                        clock != null ? clock.getFirstRespondedAt() != null : r.getFirstResponseAt() != null,
                        "servicedesk.export.slaNotResponded");
                String resDead = clock != null && clock.getResolveDeadline() != null ? clock.getResolveDeadline().toString().replace('T', ' ') : "";
                // 解決日時も初回応答日時と同じく現在ラウンドのclock値に揃える。再オープン後は本体に
                // 前ラウンドの解決日時が残るため、それを出すとSLA判定（未解決）と食い違う。
                // clockが無いlegacy行だけ本体へfallbackする。
                java.time.LocalDateTime resolvedAtValue = clock != null
                        ? clock.getResolvedAt() : r.getResolvedAt();
                String resolvedAt = resolvedAtValue != null ? resolvedAtValue.toString().replace('T', ' ') : "";
                String resBreached = slaJudgement(
                        clock != null && Boolean.TRUE.equals(clock.getResolveBreachTimeUnknown()),
                        clock != null && Boolean.TRUE.equals(clock.getResolveBreached()),
                        clock != null ? (clock.getResolvedAt() != null || "COMPLETED".equals(clock.getStatus()))
                                : r.getResolvedAt() != null,
                        "servicedesk.export.slaNotResolved");
                String csat = r.getCsatScore() != null ? String.valueOf(r.getCsatScore()) : "";
                String createdAt = r.getCreatedAt() != null ? r.getCreatedAt().toString().replace('T', ' ') : "";

                writer.write(String.format("%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s",
                        reqNo, custName, cat, prio, st, sub, respDead, firstResp, respBreached, resDead, resolvedAt, resBreached, csat, createdAt));
                writer.newLine();
            }

            if (truncated) {
                // 打ち切りを利用者へ示す注記行（RB-NF02 review P3-5）。CSVはブラウザの画面遷移でダウンロードされ、
                // 画面のJSは応答headerを読めないため、ファイル自体に残す（受け取った人にも伝わる）。打ち切った時だけ出す。
                String note = messageSource.getMessage(TRUNCATED_NOTE_KEY,
                        new Object[]{String.valueOf(records.size()), String.valueOf(page.getTotal())},
                        LocaleContextHolder.getLocale());
                writer.write(escapeCsv(CsvUtils.sanitizeForSpreadsheet(note)));
                writer.newLine();
            }

            writer.flush();
        } catch (Exception e) {
            log.error("CSV エクスポート中にエラーが発生しました", e);
            throw new RuntimeException("CSV エクスポートに失敗しました", e);
        }
    }

    /**
     * SLA判定の表示値。未応答・未解決（期限前）を「達成」と出さない（#337）。
     * 履歴不明 > 違反 > 達成（実績あり） > 未実施、の順で判定する。
     */
    private String slaJudgement(boolean historyUnknown, boolean breached, boolean achieved, String notDoneKey) {
        String key = historyUnknown ? "servicedesk.export.slaHistoryUnknown"
                : breached ? "servicedesk.export.slaBreached"
                : achieved ? "servicedesk.export.slaAchieved"
                : notDoneKey;
        return messageSource.getMessage(key, null, LocaleContextHolder.getLocale());
    }

    // 画面（一覧・詳細）と同じ表示名で出力し、内部コードをそのまま出さない（#338）。
    // 未知のコードは表示名が無いためコード自体を出す（空欄にして情報を落とさない）。
    private String categoryLabel(String category) {
        return label("servicedesk.category.", category == null ? null : category.toLowerCase(java.util.Locale.ROOT), category);
    }

    private String priorityLabel(String priority) {
        return label("servicedesk.priority.", priority == null ? null : priority.toLowerCase(java.util.Locale.ROOT), priority);
    }

    private String statusLabel(String status) {
        String suffix = switch (status == null ? "" : status) {
            case "RECEIVED" -> "received";
            case "IN_PROGRESS" -> "inProgress";
            case "WAITING_CUSTOMER" -> "waitingCustomer";
            case "RESOLVED" -> "resolved";
            case "CLOSED" -> "closed";
            case "REOPENED" -> "reopened";
            default -> null;
        };
        return label("servicedesk.status.", suffix, status);
    }

    private String label(String keyPrefix, String suffix, String fallback) {
        if (suffix == null) {
            return fallback;
        }
        return messageSource.getMessage(keyPrefix + suffix, null, fallback, LocaleContextHolder.getLocale());
    }

    private String escapeCsv(String value) {
        if (value == null) {
            return "\"\"";
        }
        String escaped = value.replace("\"", "\"\"");
        return "\"" + escaped + "\"";
    }
}
