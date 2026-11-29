package com.ses.migrator;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 実行の証拠。最後の1行に {@value #PREFIX} と1行の JSON で出す（成功でも失敗でも出す）。値・hash・password・接続の利用者名・URL は
 * 入れない。検査の実測には件数や設定の値など、秘密でないものだけを渡す。
 */
final class MigratorEvidence {

    static final String PREFIX = "SES_MIGRATOR_RESULT ";
    static final String FORMAT = "ses-migrator-result/1";

    private static final Logger log = LoggerFactory.getLogger(MigratorEvidence.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ZoneId ZONE = ZoneId.of("Asia/Tokyo");

    /** 変更の前の検査。 */
    static final String BEFORE = "before";
    /** 事後の確認。 */
    static final String AFTER = "after";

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
    private final Map<String, Object> server = new LinkedHashMap<>();
    private final Map<String, Object> schema = new LinkedHashMap<>();
    private final Map<String, Object> recovery = new LinkedHashMap<>();
    private final List<Check> checks = new ArrayList<>();
    private String command;
    private String mode;
    private String phase = BEFORE;

    MigratorEvidence(Clock clock, MigratorBuild build, String imageDigest) {
        this.clock = clock;
        this.startedAt = now(clock);
        this.build = build;
        this.imageDigest = imageDigest;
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

    boolean hasRecovery() {
        return !recovery.isEmpty();
    }

    void check(String group, String title, boolean ok, String observed) {
        check(group, title, ok, observed, null);
    }

    void check(String group, String title, boolean ok, String observed, String fix) {
        checks.add(new Check(phase, group, title, ok, observed, ok ? null : fix));
        if (ok) {
            // 不合格は、止める時（DatabaseChecks#requirePassed）に直し方と一緒にまとめて出す
            log.info("合格 [{}] {} — 実測: {}", group, title, observed);
        }
    }

    /** 合否を問わない記録。 */
    void observe(String group, String title, String observed) {
        checks.add(new Check(phase, group, title, null, observed, null));
        log.info("記録 [{}] {} — {}", group, title, observed);
    }

    long passedChecks() {
        return checks.stream().filter(check -> Boolean.TRUE.equals(check.ok())).count();
    }

    List<Check> failedChecks() {
        return checks.stream().filter(check -> Boolean.FALSE.equals(check.ok())).toList();
    }

    /** 最後の1行。 */
    String line(MigratorExit exit, String message) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("format", FORMAT);
        result.put("command", command);
        result.put("mode", mode);
        result.put("exitCode", exit.code());
        result.put("result", exit == MigratorExit.SUCCESS ? "SUCCESS" : "FAILED");
        result.put("meaning", exit.label());
        result.put("message", message);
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
        result.put("checks", checks.stream().map(MigratorEvidence::checkMap).toList());
        if (exit != MigratorExit.SUCCESS) {
            result.put("recovery", recovery);
        }
        try {
            return PREFIX + JSON.writeValueAsString(result);
        } catch (JsonProcessingException impossible) {
            return PREFIX + "{\"format\":\"" + FORMAT + "\",\"exitCode\":" + exit.code() + ",\"result\":\"EVIDENCE_FAILED\"}";
        }
    }

    private static Map<String, Object> checkMap(Check check) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("phase", check.phase());
        map.put("group", check.group());
        map.put("title", check.title());
        map.put("ok", check.ok());
        map.put("observed", check.observed());
        if (check.fix() != null) {
            map.put("fix", check.fix());
        }
        return map;
    }

    private static String now(Clock clock) {
        return OffsetDateTime.now(clock.withZone(ZONE)).truncatedTo(ChronoUnit.MILLIS).toString();
    }
}
