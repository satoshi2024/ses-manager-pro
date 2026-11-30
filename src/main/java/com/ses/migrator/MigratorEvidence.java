package com.ses.migrator;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 実行の証拠。検査は1項目を1行（{@value #CHECK_PREFIX} と JSON）で、結果のまとめは最後の1行（{@value #PREFIX} と JSON）で出す。
 * まとめに検査の一覧を入れないのは、log の基盤が長い行（Fargate の awslogs では 16KB）を途中で切ると、最後の行がまとめで始まらなくなる
 * ため。値・hash・password・接続の利用者名・URL は入れない。検査の実測には件数や設定の値など、秘密でないものだけを渡す。
 */
final class MigratorEvidence {

    static final String PREFIX = "SES_MIGRATOR_RESULT ";
    static final String CHECK_PREFIX = "SES_MIGRATOR_CHECK ";
    static final String FORMAT = "ses-migrator-result/2";
    /** まとめの1行の長さの上限（byte。16KB の半分より十分に小さくする）。 */
    static final int MAX_RESULT_BYTES = 7_500;

    /** 変更の前の検査。 */
    static final String BEFORE = "before";
    /** 事後の確認。 */
    static final String AFTER = "after";

    /** 他の作業のために始めなかった時の案内（再実行は、始めの検査が状態をもう一度確かめるので、結果を確かめた後なら害が無い）。 */
    static final String OTHERS = "この実行では何も変えていません。表示された理由（他の作業（backup、または別に動かした DB の変更）、または動いている app）が"
            + "終わるのを待ち、その結果を確かめてから、必要なら実行し直してください。動いている作業の schema を削除せず、snapshot からも戻さないでください";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ZoneId ZONE = ZoneId.of("Asia/Tokyo");
    private static final int MAX_TEXT = 1_200;
    private static final int MAX_MESSAGE = 600;
    private static final int MAX_FAILED_TITLES = 10;

    /**
     * 検査の結果。{@code phase} は変更の前（{@link #BEFORE}）か事後（{@link #AFTER}）、{@code ok} が {@code null} は記録だけ
     * （合否を問わない）、{@code fix} は不合格の時の直し方。
     */
    record Check(String phase, String group, String title, Boolean ok, String observed, String fix) {
    }

    private final Clock clock;
    private final String startedAt;
    private final MigratorBuild build;
    private final String imageDigest;
    private final Consumer<String> sink;
    private final Map<String, Object> server = new LinkedHashMap<>();
    private final Map<String, Object> schema = new LinkedHashMap<>();
    private final Map<String, Object> recovery = new LinkedHashMap<>();
    private final List<Check> checks = new ArrayList<>();
    private String command;
    private String mode;
    private String phase = BEFORE;

    /** @param sink 検査の1行を出す先 */
    MigratorEvidence(Clock clock, MigratorBuild build, String imageDigest, Consumer<String> sink) {
        this.clock = clock;
        this.startedAt = now(clock);
        this.build = build;
        this.imageDigest = imageDigest;
        this.sink = sink;
    }

    void command(String name) {
        this.command = name;
    }

    void mode(String name) {
        this.mode = name;
    }

    String mode() {
        return mode;
    }

    /** これから足す検査の段階。 */
    void phase(String name) {
        this.phase = name;
    }

    /** DB server の記録（版・server_uuid 等）。 */
    void server(String name, Object value) {
        server.put(name, value);
    }

    /** schema の記録（最新の版・件数等）。 */
    void schema(String name, Object value) {
        schema.put(name, value);
    }

    /** 失敗の後に何をすればよいか。 */
    void recovery(String name, Object value) {
        recovery.put(name, value);
    }

    /**
     * 失敗の後の判断（項目の意味は1つに決める）。
     *
     * @param changedByThisRun この実行で DB を変えたか。{@code null} は確かめられない（変わったものとして扱う）
     * @param recreateSchema   schema を空で作り直すか（利用者の data が無いと分かる時だけ）
     * @param rerunAsIs        作り直しも復元もせずに、理由を直した後で、同じ命令を同じ引数で実行してよいか
     * @param next             次にすること
     */
    void recovery(Boolean changedByThisRun, boolean recreateSchema, boolean rerunAsIs, String next) {
        recovery.put("changedByThisRun", changedByThisRun);
        recovery.put("recreateSchema", recreateSchema);
        recovery.put("rerunAsIs", rerunAsIs);
        recovery.put("next", next);
    }

    boolean hasRecovery() {
        return !recovery.isEmpty();
    }

    void check(String group, String title, boolean ok, String observed) {
        check(group, title, ok, observed, null);
    }

    void check(String group, String title, boolean ok, String observed, String fix) {
        add(new Check(phase, group, title, ok, observed, ok ? null : fix));
    }

    /** 合否を問わない記録（確かめられない物を含む。合格とは書かない）。 */
    void observe(String group, String title, String observed) {
        add(new Check(phase, group, title, null, observed, null));
    }

    private void add(Check check) {
        checks.add(check);
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("phase", check.phase());
        line.put("group", check.group());
        line.put("title", check.title());
        line.put("ok", check.ok());
        line.put("observed", limit(check.observed(), MAX_TEXT));
        if (check.fix() != null) {
            line.put("fix", limit(check.fix(), MAX_TEXT));
        }
        sink.accept(CHECK_PREFIX + json(line));
    }

    long passedChecks() {
        return checks.stream().filter(check -> Boolean.TRUE.equals(check.ok())).count();
    }

    List<Check> failedChecks() {
        return checks.stream().filter(check -> Boolean.FALSE.equals(check.ok())).toList();
    }

    /** 最後の1行（まとめ）。 */
    String line(MigratorExit exit, String message) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("format", FORMAT);
        result.put("command", command);
        result.put("mode", mode);
        result.put("exitCode", exit.code());
        result.put("result", exit == MigratorExit.SUCCESS ? "SUCCESS" : "FAILED");
        result.put("meaning", exit.label());
        result.put("message", limit(message, MAX_MESSAGE));
        Map<String, Object> product = new LinkedHashMap<>();
        product.put("version", build.version());
        product.put("commit", build.commit());
        product.put("releaseArtifact", build.release());
        product.put("jarSha256", build.jarSha256());
        result.put("product", product);
        if (imageDigest != null) {
            Map<String, Object> image = new LinkedHashMap<>();
            image.put("digest", imageDigest);
            image.put("verified", false);
            image.put("note", "task definition の環境変数で渡された値の写し。image の中からは確かめられない");
            result.put("image", image);
        }
        result.put("startedAt", startedAt);
        result.put("finishedAt", now(clock));
        result.put("server", server);
        result.put("schema", schema);
        result.put("checks", summary());
        if (exit != MigratorExit.SUCCESS) {
            result.put("recovery", recovery);
        }
        return PREFIX + json(result);
    }

    /** 検査の件数と、不合格の題名（{@value #MAX_FAILED_TITLES} 件まで。全部は検査の行にある）。 */
    private Map<String, Object> summary() {
        List<Check> failed = failedChecks();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", checks.size());
        summary.put("passed", passedChecks());
        summary.put("failed", failed.size());
        summary.put("recorded", checks.stream().filter(check -> check.ok() == null).count());
        summary.put("failedTitles", failed.stream().limit(MAX_FAILED_TITLES).map(check -> limit(check.title(), 80)).toList());
        return summary;
    }

    /** 証拠を組み立てられない時の、最後の1行（決めた文字だけ）。 */
    static String fallbackLine(int code) {
        return PREFIX + "{\"format\":\"" + FORMAT + "\",\"exitCode\":" + code + ",\"result\":\"FAILED\",\"message\":\"想定していない失敗です。DB が途中まで"
                + "変わっている可能性があります\",\"recovery\":{\"changedByThisRun\":null,\"recreateSchema\":false,\"rerunAsIs\":false,\"next\":\"同じ命令を"
                + "実行せず、この証拠の行を製品の提供元へ送ってください\"}}";
    }

    private static String json(Map<String, Object> value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException impossible) {
            return "{\"result\":\"EVIDENCE_FAILED\"}";
        }
    }

    private static String limit(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max) + "…（略）";
    }

    private static String now(Clock clock) {
        return OffsetDateTime.now(clock.withZone(ZONE)).truncatedTo(ChronoUnit.MILLIS).toString();
    }
}
