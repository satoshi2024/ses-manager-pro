package com.ses.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code @Version} のある entity の {@code updateById} の戻り値を捨てる箇所を増やさない守り（#1697）。
 *
 * <p>版違いの {@code updateById} は例外を出さず0件を返す。戻り値を見ないと、並行更新と重なった時に
 * 入力が保存されていないのに成功と出る。画面操作4件と内部処理7処は #1697 で直した（0件で409、
 * 一部列は {@code UpdateWrapper}、自己修復・通知済み記録のように止めるべきでないものは条件付きの
 * 部分更新にして0件の意味を明記）。</p>
 *
 * <p>走査は src/main の原文から、文の先頭（{@code ;}・{@code {}・{@code }}・{@code else}・
 * {@code ->} の直後）で呼ばれる {@code updateById}（戻り値を捨てる形）だけを拾い、受け手の型から
 * entity を引いて {@code @Version} の有無を確かめる。代入・比較・{@code return}・引数に渡す形は
 * 戻り値を使っているので拾わない。</p>
 *
 * <p>{@link #KNOWN_LIMITS} は #1697 の範囲外に残る既存箇所の上限で、正当性の承認ではない。
 * 同じ file・受け手・entity で上限を超えたら落ちる。既存箇所を直したら上限も下げること
 * （上限より減る分には落ちないため、別 issue の修正と競合しない）。</p>
 */
class OptimisticLockUpdateByIdGuardTest {

    private static final Path MAIN = Paths.get("src/main/java");

    /** 既存箇所の上限（file|受け手|entity → 件数）。#1697 範囲外・未精査。増やさないための上限。 */
    private static final Map<String, Integer> KNOWN_LIMITS = knownLimits();

    private static Map<String, Integer> knownLimits() {
        Map<String, Integer> limits = new LinkedHashMap<>();
        // 会計（GL）の既存箇所
        limits.put("com/ses/service/gl/impl/GlFoundationServiceImpl.java|accountMapper|GlAccount", 1);
        limits.put("com/ses/service/gl/impl/GlFreeeComparisonServiceImpl.java|comparisonMapper|GlFreeeComparison", 2);
        limits.put("com/ses/service/gl/impl/GlPeriodClosingServiceImpl.java|periodMapper|GlPeriod", 2);
        limits.put("com/ses/service/gl/impl/GlPeriodClosingServiceImpl.java|periodMonthMapper|GlPeriodMonth", 2);
        // 健康・資産・勤怠の既存箇所（資産の編集は #1693 の範囲）
        limits.put("com/ses/service/health/HealthServiceImpl.java|itemResultMapper|HealthCheckupItemResult", 1);
        limits.put("com/ses/service/impl/AssetInventoryServiceImpl.java|(bare)|AssetInventoryRun", 1);
        limits.put("com/ses/service/impl/AssetLostIncidentServiceImpl.java|assetLostIncidentMapper|AssetLostIncident", 0);
        limits.put("com/ses/service/impl/AssetServiceImpl.java|assetMapper|Asset", 0);
        limits.put("com/ses/service/impl/AttendanceServiceImpl.java|employeeAttendanceMapper|EmployeeAttendance", 1);
        // BP・要員・注文まわりの既存箇所（注文の編集は #1691 の範囲）
        limits.put("com/ses/service/impl/BpAvailabilityServiceImpl.java|engineerService|Engineer", 2);
        limits.put("com/ses/service/impl/BpMigrationServiceImpl.java|paymentMapper|BpPayment", 2);
        limits.put("com/ses/service/impl/BpOrderServiceImpl.java|bpOrderMapper|BpOrder", 1);
        limits.put("com/ses/service/impl/EngineerStatusServiceImpl.java|engineerMapper|Engineer", 4);
        limits.put("com/ses/service/impl/SalesOrderServiceImpl.java|this.baseMapper|SalesOrder", 2);
        // その他の既存箇所
        limits.put("com/ses/service/impl/ComplianceGateAdminServiceImpl.java|versionMapper|ComplianceMappingVersion", 1);
        limits.put("com/ses/service/impl/ComplianceMappingServiceImpl.java|versionMapper|ComplianceMappingVersion", 1);
        limits.put("com/ses/service/impl/DispatchMarginServiceImpl.java|wageMapper|DispatchWageMonthly", 1);
        limits.put("com/ses/service/impl/LicenseServiceImpl.java|(bare)|LicensePlan", 0);
        limits.put("com/ses/service/impl/QuotationServiceImpl.java|this|Quotation", 2);
        limits.put("com/ses/service/integration/impl/ExternalMappingServiceImpl.java|(bare)|ExternalMapping", 3);
        limits.put("com/ses/service/integration/impl/IntegrationConnectionServiceImpl.java|(bare)|IntegrationConnection", 3);
        limits.put("com/ses/service/lifecycle/impl/LifecycleCaseServiceImpl.java|taskMapper|LifecycleTask", 1);
        return limits;
    }

    @Test
    void VersionのあるentityのupdateByIdの戻り値を捨てる箇所が上限を超えない() throws IOException {
        Map<String, String> sources = new TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).sorted().toList()) {
                sources.put(MAIN.relativize(file).toString().replace('\\', '/'),
                        Files.readString(file, StandardCharsets.UTF_8));
            }
        }
        assertThat(sources.size()).as("走査対象が読めていない（空振り）").isGreaterThan(500);

        Scan scan = scan(sources);
        assertThat(scan.versionEntities).as("@Version entity を解決できていない（空振り）").isGreaterThan(20);
        assertThat(scan.discarded.values().stream().mapToInt(Integer::intValue).sum())
                .as("戻り値を捨てる箇所を1件も拾えていない（空振り）").isGreaterThan(0);

        List<String> violations = new ArrayList<>();
        scan.discarded.forEach((key, count) -> {
            int limit = KNOWN_LIMITS.getOrDefault(key, 0);
            if (count > limit) {
                violations.add(key + " : " + count + "件（上限" + limit + "件）");
            }
        });
        assertThat(violations)
                .as("@Version のある entity の updateById の戻り値を捨てています。版違いでは0件が返り、"
                        + "保存されていないのに成功と出ます。0件を409にするか、一部列だけを UpdateWrapper で"
                        + "書いてください（#1697）。既存箇所を直した場合は KNOWN_LIMITS の上限も下げてください")
                .isEmpty();
    }

    @Test
    void 走査は捨てる形だけを拾い戻り値を使う形は拾わない() {
        Map<String, String> sources = Map.of(
                "com/ses/entity/Widget.java",
                "package com.ses.entity; class Widget { @Version Integer version; }",
                "com/ses/entity/Gadget.java",
                "package com.ses.entity; class Gadget { Integer version; }",
                "com/ses/mapper/WidgetMapper.java",
                "package com.ses.mapper; interface WidgetMapper extends BaseMapper<Widget> {}",
                "com/ses/mapper/GadgetMapper.java",
                "package com.ses.mapper; interface GadgetMapper extends BaseMapper<Gadget> {}",
                "com/ses/service/impl/WidgetServiceImpl.java", """
                        package com.ses.service.impl;
                        class WidgetServiceImpl extends ServiceImpl<WidgetMapper, Widget> {
                            private WidgetMapper widgetMapper;
                            private GadgetMapper gadgetMapper;
                            void discarded(Widget w, Gadget g) {
                                widgetMapper.updateById(w);
                                this.updateById(w);
                                updateById(w);
                                gadgetMapper.updateById(g);
                            }
                            void used(Widget w) {
                                if (widgetMapper.updateById(w) != 1) { throw new IllegalStateException(); }
                                int rows = widgetMapper.updateById(w);
                                requireOneRow(widgetMapper.updateById(w));
                            }
                            boolean returned(Widget w) { return widgetMapper.updateById(w) == 1; }
                        }
                        """);

        Scan scan = scan(sources);

        assertThat(scan.discarded).containsExactlyInAnyOrderEntriesOf(Map.of(
                "com/ses/service/impl/WidgetServiceImpl.java|widgetMapper|Widget", 1,
                "com/ses/service/impl/WidgetServiceImpl.java|this|Widget", 1,
                "com/ses/service/impl/WidgetServiceImpl.java|(bare)|Widget", 1));
    }

    // ---------------------------------------------------------------- 走査

    /** 文の先頭で呼ばれる updateById（戻り値を捨てる形）。受け手は省略可（継承した method）。 */
    private static final Pattern DISCARDED = Pattern.compile(
            "(?:^|[;{}]|\\belse\\b|->)\\s*(?:([\\w.]+)\\.)?updateById\\s*\\(", Pattern.MULTILINE);
    private static final Pattern EXTENDS_GENERIC = Pattern.compile(
            "extends\\s+(?:BaseMapper|IService|ServiceImpl)\\s*<([^>]*)>");
    private static final Pattern EXTENDS_CLASS = Pattern.compile(
            "\\bclass\\s+\\w+(?:<[^>]*>)?\\s+extends\\s+([A-Z]\\w*)");

    private record Scan(Map<String, Integer> discarded, int versionEntities) {
    }

    private static Scan scan(Map<String, String> rawSources) {
        Map<String, String> sources = new TreeMap<>();
        Map<String, String> bySimpleName = new LinkedHashMap<>();
        rawSources.forEach((path, source) -> {
            String stripped = JavaSourceText.withoutComments(source);
            sources.put(path, stripped);
            String fileName = path.substring(path.lastIndexOf('/') + 1, path.length() - ".java".length());
            bySimpleName.putIfAbsent(fileName, stripped);
        });

        Map<String, Integer> discarded = new TreeMap<>();
        int versionEntities = 0;
        for (Map.Entry<String, String> entry : bySimpleName.entrySet()) {
            if (hasVersion(entry.getKey(), bySimpleName, 0)) {
                versionEntities++;
            }
        }
        sources.forEach((path, source) -> {
            Matcher matcher = DISCARDED.matcher(source);
            while (matcher.find()) {
                String receiver = matcher.group(1);
                String entity = entityOfReceiver(receiver, source, bySimpleName);
                if (entity != null && hasVersion(entity, bySimpleName, 0)) {
                    String key = path + "|" + (receiver == null ? "(bare)" : receiver) + "|" + entity;
                    discarded.merge(key, 1, Integer::sum);
                }
            }
        });
        return new Scan(discarded, versionEntities);
    }

    /** 受け手から entity の単純名を引く。引けない場合は null（誤報しない）。 */
    private static String entityOfReceiver(String receiver, String source, Map<String, String> bySimpleName) {
        if (receiver == null || receiver.equals("this") || receiver.equals("super")
                || receiver.endsWith(".baseMapper") || receiver.equals("baseMapper")) {
            Matcher matcher = EXTENDS_GENERIC.matcher(source);
            return matcher.find() ? lastTypeArgument(matcher.group(1)) : null;
        }
        String name = receiver.substring(receiver.lastIndexOf('.') + 1);
        Matcher declaration = Pattern.compile("\\b([A-Z]\\w*)\\s+" + Pattern.quote(name) + "\\b")
                .matcher(source);
        if (!declaration.find()) {
            return null;
        }
        String typeSource = bySimpleName.get(declaration.group(1));
        if (typeSource == null) {
            return null;
        }
        Matcher matcher = EXTENDS_GENERIC.matcher(typeSource);
        return matcher.find() ? lastTypeArgument(matcher.group(1)) : null;
    }

    private static String lastTypeArgument(String typeArguments) {
        String[] parts = typeArguments.split(",");
        String last = parts[parts.length - 1].trim();
        return last.substring(last.lastIndexOf('.') + 1);
    }

    /** entity（とその親 class）に {@code @Version} があるか。 */
    private static boolean hasVersion(String entity, Map<String, String> bySimpleName, int depth) {
        if (depth > 5) {
            return false;
        }
        String source = bySimpleName.get(entity);
        if (source == null) {
            return false;
        }
        if (source.contains("@Version")) {
            return true;
        }
        Matcher matcher = EXTENDS_CLASS.matcher(source);
        return matcher.find() && hasVersion(matcher.group(1), bySimpleName, depth + 1);
    }
}
