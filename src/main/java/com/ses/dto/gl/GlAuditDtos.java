package com.ses.dto.gl;

import com.ses.entity.gl.GlAuditExport;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 会計の書類・調査用出力・期ごとの保存（AC-15 #1579）のDTO。 */
public final class GlAuditDtos {

    private GlAuditDtos() {
    }

    @Data
    public static class AccountingDocumentView {
        private String code;
        private String title;
        private String version;
        private String date;
        /** 一覧では null。 */
        private String markdown;
    }

    /** 確定した期と、その保存の状態。 */
    @Data
    public static class PeriodArchiveView {
        private Long periodId;
        private String periodName;
        private LocalDate startDate;
        private LocalDate endDate;
        private LocalDateTime finalizedAt;
        /** この日より前は廃棄できない。 */
        private LocalDate disposableFrom;
        /** 今の確定に対する保存。まだ無ければ null（画面から作り直せる）。 */
        private GlAuditExport archive;
    }

    @Data
    public static class AuditExportOverview {
        private List<PeriodArchiveView> periods;
        private List<GlAuditExport> exports;
    }

    @Data
    public static class ArchiveRequest {
        @NotNull(message = "{error.gl.period.notFound}")
        private Long periodId;
    }
}
