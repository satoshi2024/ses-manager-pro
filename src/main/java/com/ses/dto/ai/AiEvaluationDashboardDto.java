package com.ses.dto.ai;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Data
public class AiEvaluationDashboardDto {
    private int minSegmentCount;
    private boolean costVisible;
    private List<VersionRow> versions = new ArrayList<>();
    /** 当月の用途ごとの利用量と費用の目安（費用を見られる人だけ。#1280）。 */
    private List<UsageRow> usage = new ArrayList<>();
    private List<Map<String, Object>> reasonDistribution = new ArrayList<>();
    private List<Map<String, Object>> segments = new ArrayList<>();
    private List<Map<String, Object>> samples = new ArrayList<>();

    @Data
    public static class UsageRow {
        private String useCase;
        private long requestCount;
        /** token数を取れなかった送信の件数（費用に入らない）。 */
        private long unmeasuredCount;
        private long tokenInput;
        private long tokenOutput;
        /** 単価が未設定ならnull。 */
        private java.math.BigDecimal costJpy;
    }

    @Data
    public static class VersionRow {
        private Long versionId;
        private String useCase;
        private String status;
        private String promptVersion;
        private double adoptionRate;
        private double interviewRate;
        private double winRate;
        private double precisionAt5;
        private double precisionAt10;
        private Double latencyP95;
        private Integer costJpy;
        private Integer tokenInput;
        private Integer tokenOutput;
        private long runCount;
    }
}
