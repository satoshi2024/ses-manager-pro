package com.ses.dto.projectingestion;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 確定APIの入力DTO（案件）。
 * レビュー後に編集された内容を持つ。
 */
@Data
public class ReviewedProjectDto {

    /** 案件基本情報 */
    private ProjectPart project;

    /** 必須スキル一覧 */
    private List<SkillPart> skills;

    /** レビューメモ */
    private String reviewNote;

    /** レビュー画面を開いた時の取込ジョブ version（#1694）。古い画面からの保存・確定は 409。 */
    private Integer version;

    @Data
    public static class ProjectPart {
        /** 確定先顧客。認証tenant内で再解決し、存在確認する。法人は推測せずレビュー担当が明示選択する。 */
        private Long customerId;
        private String name;
        private BigDecimal minUnitPrice;
        private BigDecimal maxUnitPrice;
        private String location;
        private String remoteAllowed;
        private LocalDate startDate;
        private LocalDate endDate;
        private String commercialFlow;
        private Integer headCount;
        private String endClientName;
        private String description;
    }

    @Data
    public static class SkillPart {
        private String name;
    }
}
