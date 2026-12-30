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

    /** 確認表の1項目。自動項目は実データから都度判定し、doneAt / doneBy / note は持たない。 */
    @Data
    public static class Item {
        private String key;
        private boolean auto;
        private boolean done;
        private LocalDateTime doneAt;
        private Long doneBy;
        private String note;
        /** 自動項目の根拠（一致月数・繰越仕訳の件数と金額合計等）の表示用文字列。 */
        private String detail;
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
    }

    @Data
    public static class ExecuteRequest {
        private Long legalEntityId;
        @NotNull(message = "error.gl.validation.periodRequired")
        private Long periodId;
    }

    @Data
    public static class RevertRequest {
        private Long legalEntityId;
        @NotNull(message = "error.gl.validation.periodRequired")
        private Long periodId;
        @Size(max = 1000, message = "error.gl.validation.memoTooLong")
        private String reason;
    }
}
