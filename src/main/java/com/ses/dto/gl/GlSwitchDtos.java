package com.ses.dto.gl;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/** 正式帳簿の切り替え確認表・切り替え・戻し（AC-10 #1574 切り替え部分）のDTO群。 */
public final class GlSwitchDtos {

    private GlSwitchDtos() {
    }

    /**
     * 自動項目の根拠の1断片。文言そのものではなく message key と位置引数で返し、
     * 画面側が表示言語で組み立てる（サーバーで日本語の表示文字列を作らない）。
     */
    @Data
    public static class DetailPart {
        private String key;
        private List<String> params;

        public DetailPart() {
        }

        public DetailPart(String key, List<String> params) {
            this.key = key;
            this.params = params;
        }
    }

    /** 確認表の1項目。自動項目は実データから都度判定し、doneAt / doneBy / note は持たない。 */
    @Data
    public static class Item {
        private String key;
        private boolean auto;
        private boolean done;
        private LocalDateTime doneAt;
        private Long doneBy;
        private String note;
        /** 自動項目の根拠（一致月数・繰越仕訳の件数と金額合計・現在の設定値等）。手動項目は空。 */
        private List<DetailPart> detailParts;
        /**
         * 手動項目の楽観ロック用 version（画面が持った値を保存で送り返す）。
         * 未保存の項目は -1（「まだ行が無い」ことも照合対象にするため null と区別する）。
         * 自動項目は保存できないので null。
         */
        private Integer version;
    }

    /** 切り替え中に送信停止で止まったfreee連携ジョブ1件（戻した後に送り直しが必要なもの）。 */
    @Data
    public static class StoppedJob {
        private Long id;
        private String jobType;
        private String targetType;
        private Long targetId;
        private LocalDateTime cancelledAt;
    }

    @Data
    public static class View {
        private Long legalEntityId;
        private Long periodId;
        private String periodName;
        private String periodStatus;
        /** PREPARING / SWITCHED / REVERTED */
        private String status;
        private List<Item> items;
        /** 全項目が揃い、未切り替えで、期が確定済みのときだけ true。 */
        private boolean canSwitch;
        private LocalDateTime switchedAt;
        private Long switchedBy;
        private LocalDateTime revertedAt;
        private Long revertedBy;
        private String revertReason;
        /**
         * 切り替え記録の楽観ロック用 version（切り替え・戻しで画面が持った値を送り返す）。
         * 記録がまだ無いときは -1。
         */
        private Integer version;
        /**
         * 切り替え中に送信停止で取消され、まだ送り直されていないfreee連携ジョブの件数。
         * 戻しても自動では再開しないため、画面で件数・一覧と送り直しの案内を出す（PR #1622 review 中1）。
         */
        private int stoppedJobCount;
        /** 止まったジョブの一覧（上限まで。件数は {@link #stoppedJobCount} が正）。 */
        private List<StoppedJob> stoppedJobs = List.of();
    }

    @Data
    public static class CheckSaveRequest {
        private Long legalEntityId;
        @NotNull(message = "error.gl.validation.periodRequired")
        private Long periodId;
        @NotBlank(message = "error.gl.validation.codeRequired")
        @Size(max = 50, message = "error.gl.validation.codeTooLong")
        private String itemKey;
        private boolean done;
        @Size(max = 1000, message = "error.gl.validation.memoTooLong")
        private String note;
        /**
         * 画面が持った項目の version（未保存は -1）。送られたときだけ照合し、
         * 違えば 409（未送信 null は旧クライアント互換で照合しない。台帳の既存方式と同じ）。
         */
        private Integer version;
    }

    @Data
    public static class ExecuteRequest {
        private Long legalEntityId;
        @NotNull(message = "error.gl.validation.periodRequired")
        private Long periodId;
        /** 画面が持った切り替え記録の version。送られたときだけ照合し、違えば 409（未送信は互換）。 */
        private Integer version;
    }

    @Data
    public static class RevertRequest {
        private Long legalEntityId;
        @NotNull(message = "error.gl.validation.periodRequired")
        private Long periodId;
        @Size(max = 1000, message = "error.gl.validation.memoTooLong")
        private String reason;
        /** 画面が持った切り替え記録の version。送られたときだけ照合し、違えば 409（未送信は互換）。 */
        private Integer version;
    }
}
