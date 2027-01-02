package com.ses.dto.gl;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** freee との月次比較（AC-10 #1574 比較部分）の DTO 群。 */
public final class GlComparisonDtos {

    private GlComparisonDtos() {
    }

    /** 差の理由コード（issue #1574 の6択）。 */
    public static final List<String> REASON_CODES = List.of(
            "DATE_BASIS", "TAX_CALC", "LOCAL_MISSING", "FREEE_MISSING", "LOCAL_BUG", "FREEE_INPUT_ERROR");

    @Data
    public static class MappingSaveRequest {
        private Long legalEntityId;
        private Long freeeAccountItemId;
        @NotBlank(message = "error.gl.validation.freeeAccountNameRequired")
        @Size(max = 200, message = "error.gl.validation.nameTooLong")
        private String freeeAccountName;
        @NotNull(message = "error.gl.validation.accountRequired")
        private Long glAccountId;
    }

    @Data
    public static class MappingView {
        private Long id;
        private Long legalEntityId;
        private Long freeeAccountItemId;
        private String freeeAccountName;
        private Long glAccountId;
        private String glAccountCode;
        private String glAccountName;
    }

    @Data
    public static class ImportRequest {
        private Long legalEntityId;
        @NotBlank(message = "error.gl.validation.targetMonthRequired")
        private String targetMonth;
    }

    @Data
    public static class EmptyTrialRequest {
        private Long legalEntityId;
        @NotBlank(message = "error.gl.validation.targetMonthRequired")
        private String targetMonth;
        @NotBlank(message = "error.gl.validation.reportTypeRequired")
        private String reportType;
    }

    @Data
    public static class ReasonSaveRequest {
        private Long legalEntityId;
        @NotBlank(message = "error.gl.validation.targetMonthRequired")
        private String targetMonth;
        @NotBlank(message = "error.gl.validation.diffTargetRequired")
        private String targetType;
        @NotBlank(message = "error.gl.validation.diffTargetRequired")
        private String targetKey;
        @NotBlank(message = "error.gl.validation.diffReasonRequired")
        private String reasonCode;
        @Size(max = 1000, message = "error.gl.validation.memoTooLong")
        private String memo;
        /** 画面で見せていた保存済みの理由とメモ（無ければ空）。今の値と違えば 409 にする（#1866）。 */
        private String shownReasonCode;
        private String shownMemo;
    }

    /** 科目ごとの4数字（期首・借方・貸方・期末）。残高は正常残高側を正とする。 */
    @Data
    public static class Amounts {
        private BigDecimal opening = BigDecimal.ZERO;
        private BigDecimal debit = BigDecimal.ZERO;
        private BigDecimal credit = BigDecimal.ZERO;
        private BigDecimal closing = BigDecimal.ZERO;
    }

    @Data
    public static class ComparisonRow {
        private Long glAccountId;
        private String glAccountCode;
        private String glAccountName;
        private String category;
        private String normalBalance;
        private List<String> freeeAccountNames;
        private Amounts local;
        private Amounts freee;
        private Amounts diff;
        private boolean hasDiff;
        private String reasonCode;
        private String memo;
        /** 理由が付いていて、付けた時点から差の数値が変わっていないか。 */
        private boolean reasonEffective;
        /** 差行から自社仕訳一覧へ移るためのリンク先（画面が使う）。 */
        private String localJournalPath;
        /** 差行から freee 仕訳一覧（取込済み明細）へ移るためのリンク先。 */
        private String freeeJournalPath;
    }

    @Data
    public static class UnmappedAccount {
        private Long freeeAccountItemId;
        private String freeeAccountName;
        private String reportType;
        private Amounts freee;
    }

    @Data
    public static class JournalLineView {
        private Long id;
        /**
         * 差の理由の対象キー。行IDではなく内容（日付・借貸・科目・金額・摘要＋同一内容内の連番）
         * から作る安定キーなので、同じCSVを取り込み直しても理由が引き継がれる。
         * 理由保存（ReasonSaveRequest.targetKey）にはこの値をそのまま送る。
         */
        private String targetKey;
        private LocalDate transactionDate;
        private String side;
        private Long glAccountId;
        private String glAccountCode;
        private String accountName;
        private String freeeAccountName;
        private BigDecimal amount;
        private String summary;
        private Integer entryNumber;
        /** 本システム側の明細と対応が付いたか（科目絞り込み一覧で使う）。 */
        private boolean matched;
        private String reasonCode;
        private String memo;
        private boolean reasonEffective;
    }

    @Data
    public static class JournalComparison {
        private boolean imported;
        private LocalDateTime fetchedAt;
        private int matchedCount;
        private List<JournalLineView> freeeOnly;
        private List<JournalLineView> localOnly;
        /** 対応表に無い freee 科目の明細（対応付けできないため片方のみとして数える）。 */
        private int unmappedLineCount;
        /**
         * 仕訳帳CSV取込の応答でのみ入る、対象月以外の取引日で除外した行数。
         * 通常の取得（GET）では0。
         */
        private int excludedOutOfMonthCount;
        /** accountId で絞り込んだときの対象科目（GL-39）。絞り込み無しでは null。 */
        private Long accountId;
        private String accountCode;
        private String accountName;
        /**
         * accountId で絞り込んだ科目の取込済み freee 明細の一覧（対応済み・片方のみの両方）。
         * 絞り込み無しでは null。
         */
        private List<JournalLineView> accountLines;
    }

    /** 区分（BS / PL）ごとの取込情報。片方だけ取り込み直したとき、もう片方が古い値だと分かるようにする。 */
    @Data
    public static class SnapshotTypeView {
        /** BS / PL */
        private String reportType;
        private String source;
        private LocalDateTime fetchedAt;
        private boolean upToDate;
        /** 最新の取込ではなく、前の取込から引き継いだ区分か。 */
        private boolean carried;
        /** この区分で取り込まれた科目行数（0件として記録した場合やfreeeが0行を返した場合は0）。 */
        private int rowCount;
    }

    @Data
    public static class ComparisonView {
        private Long legalEntityId;
        private String targetMonth;
        /** NOT_IMPORTED / INCOMPLETE / NO_DIFF / DIFF / AGREED / RECHECK */
        private String status;
        private boolean snapshotImported;
        private String snapshotSource;
        private LocalDateTime snapshotFetchedAt;
        private Boolean upToDate;
        private String upToDateReasons;
        /** BS と PL の両方の区分がそろっているか。そろうまでは INCOMPLETE とし一致を記録できない。 */
        private boolean bothTypesImported;
        /** 区分（BS / PL）ごとの取込日時・引き継ぎかどうか。取り込んだ区分だけ入る。 */
        private List<SnapshotTypeView> snapshotTypes;
        private List<ComparisonRow> rows;
        private List<UnmappedAccount> unmappedAccounts;
        private int unexplainedDiffCount;
        private boolean canAgree;
        private LocalDateTime agreedAt;
        private JournalComparison journal;
    }
}
