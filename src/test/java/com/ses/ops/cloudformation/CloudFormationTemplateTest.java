package com.ses.ops.cloudformation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static com.ses.ops.cloudformation.CfnFixtures.bootstrap;
import static com.ses.ops.cloudformation.CfnFixtures.steady;
import static com.ses.ops.cloudformation.CfnFixtures.with;
import static com.ses.ops.cloudformation.CfnTemplate.asList;
import static com.ses.ops.cloudformation.CfnTemplate.asMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * CloudFormation の template の構文と参照の静的検査（AWS・Docker 不要）。全ての参照（Ref・GetAtt・Sub・ImportValue・Condition・
 * Mapping・DependsOn）が閉じていること、使っていない parameter 等が無いこと、企業の審査を重くする仕組みを使わないことを確かめる。
 * AWS の service 側の検査（{@code ValidateTemplate}・change set）の代わりではない。
 */
class CloudFormationTemplateTest {

    private static final Set<String> SECTIONS = Set.of("AWSTemplateFormatVersion", "Description", "Metadata", "Parameters", "Rules",
            "Mappings", "Conditions", "Resources", "Outputs");
    private static final Set<String> FUNCTIONS = Set.of("Fn::GetAtt", "Fn::Sub", "Fn::Join", "Fn::Select", "Fn::GetAZs", "Fn::Cidr",
            "Fn::FindInMap", "Fn::If", "Fn::ImportValue", "Fn::Equals", "Fn::Not", "Fn::And", "Fn::Or");
    private static final Set<String> RULE_FUNCTIONS = Set.of("Ref", "Fn::Equals", "Fn::Not", "Fn::And", "Fn::Or",
            "Fn::EachMemberEquals", "Fn::ValueOf", "Fn::ValueOfAll");
    private static final Set<String> PSEUDO = Set.of("AWS::NoValue", "AWS::Region", "AWS::AccountId", "AWS::Partition",
            "AWS::URLSuffix", "AWS::StackName");
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([^!{}][^{}]*)}");
    /** 企業の IT が読む文に書かない物（内部の符号・文書名・開発の経緯）。 */
    static final Pattern INTERNAL = Pattern.compile("\\bNF0?\\d|\\bSRE-\\d|\\bDBA-\\d|\\bENT-|\\bRB-|\\bBQ-\\d|\\bFE-[A-Z]?\\d|\\bDG-\\d"
            + "|\\bP[0-9]+-[0-9]|\\.kiro|runbook|§|PR ?#|\\bTODO\\b|\\bFIXME\\b|[Cc]laude|[Cc]odex|GPT|satoshi|開発組|主控");

    static List<CfnTemplate> templates() {
        return CfnTemplate.NAMES.stream().map(CfnTemplate::load).toList();
    }

    @ParameterizedTest
    @MethodSource("templates")
    void 節と種類とpropertyは決めた物だけで審査を重くする仕組みを使わない(CfnTemplate template) {
        assertThat(SECTIONS).containsAll(template.root().keySet());
        assertThat(template.root()).containsEntry("AWSTemplateFormatVersion", "2010-09-09").doesNotContainKeys("Transform", "Hooks");
        assertThat(template.text()).doesNotContain("AWS::LanguageExtensions", "AWS::Serverless", "AWS::CloudFormation::Stack",
                "AWS::CloudFormation::CustomResource", "Custom::", "AWS::Lambda", "Fn::Transform", "AWS::Include", "{{resolve:");
        template.resources().forEach((id, value) -> {
            Map<String, Object> resource = asMap(value);
            assertThat(id).as(template.name()).matches("[A-Za-z][A-Za-z0-9]{0,254}");
            assertThat(CfnSchema.knownType(String.valueOf(resource.get("Type")))).as("%s %s", id, resource.get("Type")).isTrue();
            assertThat(Set.of("Type", "Properties", "Condition", "DependsOn", "DeletionPolicy", "UpdateReplacePolicy", "Metadata"))
                    .as(id).containsAll(resource.keySet());
            assertThat(CfnSchema.properties(template.type(id))).as("%s の property", id).containsAll(template.properties(id).keySet());
        });
        for (String section : List.of("Parameters", "Conditions", "Mappings", "Outputs", "Rules")) {
            assertThat(template.section(section).keySet()).as(section).allMatch(name -> name.matches("[A-Za-z][A-Za-z0-9]{0,254}"));
        }
    }

    @Test
    void 許可表の種類は全て実際に使う物だけ() {
        Set<String> used = new TreeSet<>();
        templates().forEach(template -> template.resources().keySet().forEach(id -> used.add(template.type(id))));

        assertThat(used).containsExactlyInAnyOrderElementsOf(CfnSchema.types());
    }

    @ParameterizedTest
    @MethodSource("templates")
    void 全ての参照が同じtemplateの中で閉じている(CfnTemplate template) {
        assertThat(problems(template)).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("templates")
    void 使っていないparameterと条件とmappingが無い(CfnTemplate template) {
        Set<String> references = new LinkedHashSet<>();
        Set<String> conditions = new LinkedHashSet<>();
        Set<String> maps = new LinkedHashSet<>();
        for (String section : List.of("Conditions", "Resources", "Outputs", "Rules")) {
            walk(template.section(section), (function, argument) -> {
                switch (function) {
                    case "Ref" -> references.add(String.valueOf(argument));
                    case "Condition" -> conditions.add(String.valueOf(argument));
                    case "Fn::If" -> conditions.add(String.valueOf(asList(argument).get(0)));
                    case "Fn::ValueOf" -> references.add(String.valueOf(asList(argument).get(0)));
                    case "Fn::Sub" -> references.addAll(variables(argument));
                    case "Fn::FindInMap" -> {
                        List<Object> path = asList(argument);
                        if (path.get(1) instanceof String second) {
                            maps.add(path.get(0) + "." + second + "." + path.get(2));
                        } else {
                            asMap(template.section("Mappings").get(String.valueOf(path.get(0)))).keySet()
                                    .forEach(second -> maps.add(path.get(0) + "." + second + "." + path.get(2)));
                        }
                    }
                    default -> { }
                }
            });
        }
        for (String section : List.of("Resources", "Outputs")) {
            template.section(section).values().forEach(value -> {
                if (asMap(value).containsKey("Condition")) {
                    conditions.add(String.valueOf(asMap(value).get("Condition")));
                }
            });
        }
        assertThat(references).as("parameter").containsAll(template.section("Parameters").keySet());
        assertThat(conditions).as("condition").containsExactlyInAnyOrderElementsOf(template.section("Conditions").keySet());
        Set<String> defined = new LinkedHashSet<>();
        template.section("Mappings").forEach((map, first) -> asMap(first)
                .forEach((second, values) -> asMap(values).keySet().forEach(third -> defined.add(map + "." + second + "." + third))));
        assertThat(maps).as("mapping").containsExactlyInAnyOrderElementsOf(defined);
    }

    @ParameterizedTest
    @MethodSource("templates")
    void 画面の並びは全てのparameterをちょうど1回ずつ載せる(CfnTemplate template) {
        if (template.section("Parameters").isEmpty()) {
            return;
        }
        Map<String, Object> screen = asMap(template.section("Metadata").get("AWS::CloudFormation::Interface"));
        List<String> listed = new ArrayList<>();
        asList(screen.get("ParameterGroups")).forEach(group -> asList(asMap(group).get("Parameters"))
                .forEach(name -> listed.add(String.valueOf(name))));

        assertThat(listed).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(template.section("Parameters").keySet());
        assertThat(template.section("Parameters").keySet()).containsAll(asMap(screen.get("ParameterLabels")).keySet());
    }

    /** resource に書き込まれる文字列は英数字だけ（日本語は「?」に化けることがある）。説明は日本語で書く。 */
    @ParameterizedTest
    @MethodSource("templates")
    void resourceに書き込む文字列は英数字だけで説明は日本語(CfnTemplate template) {
        for (String section : List.of("Resources", "Mappings", "Conditions")) {
            strings(template.section(section), text -> assertThat(text.chars().allMatch(c -> c >= 0x20 && c < 0x7f)).as(text).isTrue());
        }
        assertThat((String) template.root().get("Description")).containsPattern("[ぁ-ん]");
        assertThat(((String) template.root().get("Description")).getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(1024);
        template.section("Parameters").forEach((name, value) -> {
            Map<String, Object> parameter = asMap(value);
            assertThat((String) parameter.get("Description")).as(name).containsPattern("[ぁ-んァ-ン一-龥]");
            assertThat(((String) parameter.get("Description")).length()).as(name).isLessThanOrEqualTo(4000);
            assertThat(parameter.containsKey("AllowedPattern")).as("%s は AllowedPattern と一緒に ConstraintDescription を書く", name)
                    .isEqualTo(parameter.containsKey("ConstraintDescription"));
            if (parameter.containsKey("AllowedPattern")) {
                assertThat((String) parameter.get("ConstraintDescription")).as(name).containsPattern("[ぁ-ん]");
                Pattern.compile((String) parameter.get("AllowedPattern"));
            }
        });
        template.section("Outputs").forEach((name, value) -> {
            if (asMap(value).containsKey("Description")) {
                assertThat((String) asMap(value).get("Description")).as(name).containsPattern("[ぁ-んァ-ン一-龥]|ECS");
            }
        });
    }

    /** CloudFormation の上限（template 1 MiB、resource 500、parameter 200、出力 200、説明 1024 byte）の内側に余裕を持って収まる。 */
    @ParameterizedTest
    @MethodSource("templates")
    void CloudFormationの上限に収まる(CfnTemplate template) {
        assertThat(template.text().getBytes(StandardCharsets.UTF_8).length).isLessThan(512 * 1024);
        assertThat(template.resources()).hasSizeLessThan(250);
        assertThat(template.section("Parameters")).hasSizeLessThan(100);
        assertThat(template.section("Outputs")).hasSizeLessThan(100);
        template.section("Mappings").values().forEach(map -> assertThat(asMap(map)).hasSizeLessThan(50));
    }

    @Test
    void fileはUTF8のLFで内部の符号や経緯や社名を含まない() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("infra", "aws"))) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                assertThat(text).as("%s の BOM", file).doesNotStartWith("﻿");
                assertThat(text).as("%s の改行と tab", file).doesNotContain("\r").doesNotContain("\t").endsWith("\n");
                Matcher internal = INTERNAL.matcher(text);
                assertThat(internal.find() ? internal.group() : "").as("%s の内部の語", file).isEmpty();
                // 例に使ってよいのは example.com と 123456789012 だけ
                Matcher account = Pattern.compile("(?<![0-9a-f])[0-9]{12}(?![0-9a-f])").matcher(text);
                while (account.find()) {
                    assertThat(account.group()).as("%s の account id", file).isEqualTo("123456789012");
                }
                Matcher domain = Pattern.compile("[a-z0-9-]+\\.(?:co\\.jp|jp|com|net|org)\\b").matcher(text);
                while (domain.find()) {
                    assertThat(domain.group()).as("%s の domain", file)
                            .matches("example\\.com|amazonaws\\.com|clamav\\.net|aws\\.amazon\\.com|amazon\\.com");
                }
            }
        }
    }

    /** 条件の組合せを変えて、作られる resource の全ての property と出力を展開できる（作られない物を参照しない）。 */
    @Test
    void 条件の組合せを変えても全てのresourceと出力を展開できる() {
        for (String nat : List.of("PerAz", "Single")) {
            render(CfnFixtures.network(Map.of("NatGatewayMode", nat)));
        }
        render(CfnFixtures.data(Map.of()));
        render(CfnFixtures.data(Map.of("TrustDocumentWriterRoleArn", "arn:aws:iam::123456789012:role/trust-writer",
                "TrustDocumentWriterSecurityGroupId", "sg-0123456789abcdef0", "DbMultiAz", "false")));
        // DB と file を戻す時だけの値（戻す手順書）
        render(CfnFixtures.data(Map.of("DbRestoreMark", "20261208", "FileRestoreRoleArn", "arn:aws:iam::123456789012:role/file-restore",
                "FileRestoreSecurityGroupId", "sg-0123456789abcdef2")));
        render(CfnFixtures.journal(Map.of()));
        // 保全の記録の DB を版上げの前の snapshot から戻した時だけの値（版上げの手順書）
        render(CfnFixtures.journal(Map.of("DbRestoreMark", "20261208", "DbMultiAz", "false")));
        render(CfnFixtures.registry());
        for (Map<String, String> parameters : List.of(bootstrap(), steady())) {
            render(CfnFixtures.app(parameters));
            render(CfnFixtures.app(with(parameters, "MetricsScraperCidr", "198.51.100.8/32", "AlarmEmail", "ops@example.com",
                    "MailEnabled", "true", "SmtpHost", "smtp.example.com", "MailFrom", "ses@example.com", "FreeeEnabled", "true",
                    "FreeeClientId", "client", "FreeeRedirectUri", "https://ses.example.com/freee/callback", "DesiredCount", "1",
                    "ClientCidr2", "203.0.113.20/32", "ClientCidr3", "203.0.113.30/32", "ForwardedHeaderRuleAction", "BLOCK",
                    "ClamavPrivateMirror", "mirror.example.com", "ClamavProxyServer", "proxy.example.com", "ClamavProxyPort", "3128",
                    "IncludeInitialAdminPassword", "false", "TaskSize", "Large", "AlbScheme", "internal")));
        }
    }

    /** 使わない出力は、説明（何に使うか）がある物だけ。30-app が読む出力は、全て 10-data と 20-registry にある。 */
    @Test
    void stackの間の値は過不足なく渡る() {
        Set<String> imported = new TreeSet<>();
        walk(CfnTemplate.load("30-app").resources(), (function, argument) -> {
            if (function.equals("Fn::ImportValue")) {
                imported.add(String.valueOf(asMap(argument).get("Fn::Sub")));
            }
        });
        assertThat(imported).allMatch(name -> name.startsWith("${DataStackName}-") || name.startsWith("${RegistryStackName}-")
                || name.startsWith("${HoldJournalStackName}-"));
        for (Map.Entry<String, String> source : Map.of("10-data", "${DataStackName}-", "15-hold-journal", "${HoldJournalStackName}-",
                "20-registry", "${RegistryStackName}-").entrySet()) {
            CfnTemplate template = CfnTemplate.load(source.getKey());
            Set<String> expected = new TreeSet<>(imported);
            expected.removeIf(name -> !name.startsWith(source.getValue()));
            template.section("Outputs").forEach((name, value) -> {
                Map<String, Object> output = asMap(value);
                if (output.containsKey("Export")) {
                    // app の subnet は、値を名前に含める（30-app が別の subnet を選ぶと、出力が無くて作れない）
                    String suffix = name.startsWith("AppSubnet") ? "app-subnet-${" + name + "}" : name;
                    assertThat(asMap(output.get("Export"))).as(name).containsEntry("Name", Map.of("Fn::Sub", "${AWS::StackName}-" + suffix));
                    boolean used = expected.remove(source.getValue() + suffix);
                    assertThat(used || output.containsKey("Description")).as("%s は使われないのに説明も無い", name).isTrue();
                } else {
                    assertThat(output).as("%s は人が読むための出力なので説明が要る", name).containsKey("Description");
                }
            });
            assertThat(expected).as("%s に無い出力", source.getKey()).isEmpty();
        }
    }

    /** 内側の property（WAF・警報・backup・task definition・service・listener など）の名前と、決まった値の綴りが、許可表の物だけ。 */
    @ParameterizedTest
    @MethodSource("templates")
    void 内側のpropertyと決まった値の綴りは許可表の物だけ(CfnTemplate template) {
        // 全ての resource の誤りをまとめて示す（1 つ目で止めると、他の誤りが隠れる）
        Map<String, List<String>> problems = new LinkedHashMap<>();
        template.resources().keySet().forEach(id -> problems.put(id, CfnSchema.nestedProblems(template.type(id), template.properties(id))));
        problems.values().removeIf(List::isEmpty);
        assertThat(problems).as(template.name()).isEmpty();
    }

    /** CloudFormation が知らない綴りは、ECS の API の綴りに直せてしまっても通さない。 */
    @Test
    void 内側の書き間違いを見つける() {
        assertThat(CfnNestedSchema.unreachable()).as("許可表の消し忘れ").isEmpty();
        assertThat(CfnSchema.nestedProblems("AWS::WAFv2::WebACL", Map.of("Rules", List.of(Map.of("Statement",
                Map.of("ByteMatchStatement", Map.of("SearchStrings", "x"))))))).isNotEmpty();
        assertThat(CfnSchema.nestedProblems("AWS::CloudWatch::Alarm", Map.of("Dimensions", List.of(Map.of("Names", "x"))))).isNotEmpty();
        assertThat(CfnSchema.nestedProblems("AWS::CloudWatch::Alarm", Map.of("ComparisonOperator", "GreaterThanOrEqualThreshold"))).isNotEmpty();
        assertThat(CfnSchema.nestedProblems("AWS::Backup::BackupPlan", Map.of("BackupPlan", Map.of("BackupPlanRules", List.of())))).isNotEmpty();
        assertThat(CfnSchema.nestedProblems("AWS::ECS::Service", Map.of("DeploymentConfiguration", Map.of("MaxPercent", 100)))).isNotEmpty();
        assertThat(CfnSchema.nestedProblems("AWS::ElasticLoadBalancingV2::ListenerRule", Map.of("Actions", List.of(Map.of("Type", "fixed_response"))))).isNotEmpty();
        assertThat(CfnSchema.nestedProblems("AWS::ECS::Service", Map.of("DeploymentConfiguration", "text"))).as("構造の所に文字列").isNotEmpty();
        assertThat(CfnSchema.nestedProblems("AWS::CloudWatch::Alarm", Map.of("Threshold", Map.of("Value", 1)))).as("値の所に構造").isNotEmpty();
        for (Map<String, Object> wrong : List.<Map<String, Object>>of(
                Map.of("FileSystemId", "fs-1", "TransitEncryption", "ENABLED"),
                Map.of("FilesystemId", "fs-1", "AuthorizationConfig", Map.of("Iam", "ENABLED")))) {
            Map<String, Object> definition = Map.of("Volumes", List.of(Map.of("EFSVolumeConfiguration", wrong)));
            assertThat(CfnSchema.nestedProblems("AWS::ECS::TaskDefinition", definition)).as(wrong.toString()).isNotEmpty();
            assertThatThrownBy(() -> EcsTaskDefinitionJson.render(definition)).as(wrong.toString()).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> EcsTaskDefinitionJson.render(Map.of("Volumes", List.of(Map.of("EfsVolumeConfiguration", Map.of())))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 条件と規則の関数の引数の形。cfn-lint の E8005（{@code Fn::Not}）・E8006（{@code Fn::Or}）を外している分を、ここで確かめる
     * （{@code Fn::Equals}・{@code Fn::And} も同じ決まりで見る）。
     */
    @ParameterizedTest
    @MethodSource("templates")
    void 条件と規則の関数の引数の形は決めた物だけ(CfnTemplate template) {
        List<String> problems = new ArrayList<>();
        template.section("Conditions").forEach((name, value) -> shape(value, false, name, problems));
        template.section("Rules").forEach((name, value) -> {
            Map<String, Object> rule = asMap(value);
            assertThat(Set.of("RuleCondition", "Assertions")).as(name).containsAll(rule.keySet());
            if (rule.containsKey("RuleCondition")) {
                shape(rule.get("RuleCondition"), true, name, problems);
            }
            asList(rule.get("Assertions")).forEach(assertion -> {
                assertThat(asMap(assertion).keySet()).as(name).containsExactlyInAnyOrder("Assert", "AssertDescription");
                shape(asMap(assertion).get("Assert"), true, name, problems);
            });
        });
        assertThat(problems).as(template.name()).isEmpty();
    }

    @Test
    void 条件と規則の関数の引数の形の誤りを見つける() {
        String good = "!Equals [!Ref P, a]";
        for (String broken : List.of("!Not [%s, %s]", "!Not []", "!Not [true]", "{'Fn::Not': {'Fn::Equals': [a, b]}}", "!Or [%s]", "!Or []", "!Or [a, %s]", "!And [%s]", "!And [!Ref P, %s]",
                "!Equals [!Ref P]", "!Equals [!Ref P, a, b]", "!Equals [!Equals [a, b], a]", "!Equals [!Ref P, [a]]", "!Not [!Condition [a]]",
                "!Equals [{'Fn::ValueOf': [P, VpcId]}, a]", "!Not [{'Fn::Contains': [[a], !Ref P]}]",
                "!Or [%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s]")) {
            List<String> problems = new ArrayList<>();
            CfnTemplate template = CfnTemplate.parse("broken", "Conditions:\n  C: " + broken.replace("%s", good) + "\n");
            shape(template.section("Conditions").get("C"), false, "C", problems);
            assertThat(problems).as(broken).isNotEmpty();
        }
        for (String broken : List.of("!Equals [{'Fn::ValueOf': [P]}, a]", "!Equals [{'Fn::ValueOfAll': [AWS::EC2::Subnet::Id, VpcId]}, a]",
                "{'Fn::EachMemberEquals': [[a], b]}", "!Not [!Condition C]", "!Or [%s]")) {
            List<String> problems = new ArrayList<>();
            CfnTemplate template = CfnTemplate.parse("broken", "Conditions:\n  C: " + broken.replace("%s", good) + "\n");
            shape(template.section("Conditions").get("C"), true, "C", problems);
            assertThat(problems).as(broken).isNotEmpty();
        }
    }

    /** 真偽の関数 1 つの形。{@code rules} は {@code Rules}（{@code Fn::ValueOf} 等を使え、{@code Condition} を使えない）。 */
    private static void shape(Object node, boolean rules, String where, List<String> problems) {
        if (!(node instanceof Map) || asMap(node).size() != 1) {
            problems.add(where + ": 真偽の関数でない " + node);
            return;
        }
        String function = asMap(node).keySet().iterator().next();
        Object argument = asMap(node).get(function);
        List<Object> arguments = argument instanceof List<?> ? asList(argument) : List.of();
        switch (function) {
            case "Fn::Not" -> {
                if (!(argument instanceof List<?>) || arguments.size() != 1) {
                    problems.add(where + ": Fn::Not の引数は 1 つ " + argument);
                }
                arguments.forEach(each -> shape(each, rules, where, problems));
            }
            case "Fn::And", "Fn::Or" -> {
                if (arguments.size() < 2 || arguments.size() > 10) {
                    problems.add(where + ": " + function + " の引数は 2〜10 " + argument);
                }
                arguments.forEach(each -> shape(each, rules, where, problems));
            }
            case "Fn::Equals" -> {
                if (arguments.size() != 2 || !arguments.stream().allMatch(each -> operand(each, rules))) {
                    problems.add(where + ": Fn::Equals の引数 " + argument);
                }
            }
            case "Condition" -> {
                if (rules || !(argument instanceof String)) {
                    problems.add(where + ": Condition " + argument);
                }
            }
            case "Fn::EachMemberEquals" -> {
                if (!rules || arguments.size() != 2 || !valueOf(arguments.get(0), "Fn::ValueOfAll") || !operand(arguments.get(1), true)) {
                    problems.add(where + ": Fn::EachMemberEquals " + argument);
                }
            }
            default -> problems.add(where + ": 真偽の関数でない " + function);
        }
    }

    private static boolean operand(Object node, boolean rules) {
        if (node instanceof String) {
            return true;
        }
        if (!(node instanceof Map) || asMap(node).size() != 1) {
            return false;
        }
        Object argument = asMap(node).values().iterator().next();
        return switch (asMap(node).keySet().iterator().next()) {
            case "Ref" -> argument instanceof String;
            case "Fn::FindInMap" -> !rules && asList(argument).size() == 3;
            case "Fn::ValueOf" -> rules && valueOf(node, "Fn::ValueOf");
            default -> false;
        };
    }

    private static boolean valueOf(Object node, String function) {
        return node instanceof Map && asMap(node).size() == 1 && asMap(node).get(function) instanceof List<?> list && list.size() == 2
                && list.stream().allMatch(String.class::isInstance);
    }

    /** 値の形（address の範囲・port・security group の ID）が決まっている property。空の文字列を渡すと、作成・更新に失敗する。 */
    private static final Set<String> TYPED = Set.of("CidrIp", "FromPort", "ToPort", "SourceSecurityGroupId", "DestinationSecurityGroupId");

    /** 任意の parameter（既定が空）を、値の形が決まっている property へ渡すのは、空でないと分かる条件の中だけ（cfn-lint の W1030 と同じ所）。 */
    @ParameterizedTest
    @MethodSource("templates")
    void 既定が空のparameterを形の決まった所へ渡すのは空でない条件の中だけ(CfnTemplate template) {
        List<String> found = new ArrayList<>();
        template.resources().keySet().forEach(id -> {
            Set<String> guards = new LinkedHashSet<>();
            if (template.resource(id).containsKey("Condition")) {
                guards.add(String.valueOf(template.resource(id).get("Condition")));
            }
            typed(template, id, "", template.properties(id), guards, found);
        });
        assertThat(found).isEmpty();
    }

    private static void typed(CfnTemplate template, String id, String key, Object node, Set<String> guards, List<String> found) {
        if (node instanceof List<?> list) {
            list.forEach(each -> typed(template, id, key, each, guards, found));
        } else if (node instanceof Map) {
            Map<String, Object> map = asMap(node);
            if (map.size() == 1 && map.containsKey("Fn::If")) {
                List<Object> arguments = asList(map.get("Fn::If"));
                Set<String> inside = new LinkedHashSet<>(guards);
                inside.add(String.valueOf(arguments.get(0)));
                typed(template, id, key, arguments.get(1), inside, found);
                typed(template, id, key, arguments.get(2), guards, found);
            } else if (map.size() == 1 && map.containsKey("Ref")) {
                String name = String.valueOf(map.get("Ref"));
                Object parameter = template.section("Parameters").get(name);
                if (TYPED.contains(key) && parameter != null && "".equals(asMap(parameter).get("Default"))
                        && guards.stream().noneMatch(guard -> notEmpty(template, template.section("Conditions").get(guard), name))) {
                    found.add(id + "." + key + " " + name);
                }
            } else {
                map.forEach((name, value) -> typed(template, id, name, value, guards, found));
            }
        }
    }

    /** 条件が成り立つ時、parameter が空でないと言えるか。 */
    private static boolean notEmpty(CfnTemplate template, Object node, String parameter) {
        Map<String, Object> map = asMap(node);
        if (map.containsKey("Condition")) {
            return notEmpty(template, template.section("Conditions").get(String.valueOf(map.get("Condition"))), parameter);
        }
        if (map.containsKey("Fn::And")) {
            return asList(map.get("Fn::And")).stream().anyMatch(each -> notEmpty(template, each, parameter));
        }
        return map.equals(Map.of("Fn::Not", List.of(Map.of("Fn::Equals", List.of(Map.of("Ref", parameter), "")))));
    }

    /** resource の間の参照（Ref・GetAtt・Sub・DependsOn）が循環しない（循環すると、CloudFormation は作成も更新も受け付けない）。 */
    @ParameterizedTest
    @MethodSource("templates")
    void resourceの参照は循環しない(CfnTemplate template) {
        assertThat(cycle(template)).isEmpty();
    }

    /** 検査の部品そのものが、書き間違いを見逃さないこと。 */
    @Test
    void 参照の誤りを見つける() {
        String head = "Parameters: {P: {Type: String, Default: a}}\nConditions: {C: !Equals [!Ref P, a]}\nMappings: {M: {F: {K: v}}}\nResources:\n";
        assertThat(problems(CfnTemplate.parse("ok", head + "  A: {Type: AWS::SNS::Topic, Properties: {TopicName: !Sub '${P}-${AWS::Region}'}}"))).isEmpty();
        for (String broken : List.of(
                "  A: {Type: AWS::SNS::Topic, Properties: {TopicName: !Ref Missing}}",
                "  A: {Type: AWS::SNS::Topic, Properties: {TopicName: !GetAtt Missing.Arn}}",
                "  A: {Type: AWS::IAM::Role, Properties: {Description: !GetAtt A.Nothing}}",
                "  A: {Type: AWS::SNS::Topic, Properties: {TopicName: !Sub '${Missing}'}}",
                "  A: {Type: AWS::SNS::Topic, Properties: {TopicName: !Sub ['${X}', {Y: 1}]}}",
                "  A: {Type: AWS::SNS::Topic, Properties: {TopicName: !If [Missing, a, b]}}",
                "  A: {Type: AWS::SNS::Topic, Condition: Missing}",
                "  A: {Type: AWS::SNS::Topic, DependsOn: Missing}",
                "  A: {Type: AWS::SNS::Topic, Properties: {TopicName: !FindInMap [M, F, Missing]}}",
                "  A: {Type: AWS::SNS::Topic, Properties: {TopicName: !Split [',', a]}}")) {
            assertThat(problems(CfnTemplate.parse("broken", head + broken))).as(broken).isNotEmpty();
        }
        assertThat(cycle(CfnTemplate.parse("cycle", "Resources:\n  A: {Type: AWS::SNS::Topic, Properties: {TopicName: !Sub '${B}'}}\n"
                + "  B: {Type: AWS::SNS::Topic, DependsOn: [C]}\n  C: {Type: AWS::IAM::Role, Properties: {Description: !GetAtt A.Arn}}\n")))
                .contains("A", "B", "C");
        assertThatThrownBy(() -> CfnTemplate.parse("dup", "Resources: {A: {Type: x}, A: {Type: y}}")).hasMessageContaining("duplicate");
        // 作られない resource を、条件の無い所から参照している
        CfnTemplate conditional = CfnTemplate.parse("conditional", "Parameters: {P: {Type: String, Default: b}}\n"
                + "Conditions: {C: !Equals [!Ref P, a]}\nResources:\n  T: {Type: AWS::SNS::Topic, Condition: C, Properties: {TopicName: x}}\n"
                + "  S: {Type: AWS::SNS::Subscription, Properties: {TopicArn: !Ref T}}\n");
        assertThatThrownBy(() -> new CfnStack(conditional, "s", Map.of(), Map.of()).properties("S")).hasMessageContaining("作られません");
        assertThat(new CfnStack(conditional, "s", Map.of("P", "a"), Map.of()).properties("S")).containsKey("TopicArn");
    }

    private static void render(CfnStack stack) {
        assertThat(stack.parameterProblems()).as(stack.template().name()).isEmpty();
        stack.template().resources().keySet().stream().filter(stack::created).forEach(stack::properties);
        stack.outputs();
    }

    /** 参照の誤り。 */
    private static List<String> problems(CfnTemplate template) {
        List<String> problems = new ArrayList<>();
        Map<String, Object> parameters = template.section("Parameters");
        Map<String, Object> resources = template.resources();
        Map<String, Object> conditions = template.section("Conditions");
        Map<String, Object> mappings = template.section("Mappings");
        for (String section : List.of("Conditions", "Resources", "Outputs")) {
            walk(template.section(section), (function, argument) -> {
                switch (function) {
                    case "Ref" -> {
                        String name = String.valueOf(argument);
                        if (!parameters.containsKey(name) && !PSEUDO.contains(name)
                                && (section.equals("Conditions") || !resources.containsKey(name))) {
                            problems.add("Ref " + name);
                        }
                    }
                    case "Condition" -> {
                        if (!conditions.containsKey(String.valueOf(argument))) {
                            problems.add("Condition " + argument);
                        }
                    }
                    case "Fn::If" -> {
                        if (asList(argument).size() != 3 || !conditions.containsKey(String.valueOf(asList(argument).get(0)))) {
                            problems.add("If " + argument);
                        }
                    }
                    case "Fn::GetAtt" -> getAtt(template, String.valueOf(asList(argument).get(0)), String.valueOf(asList(argument).get(1)), problems);
                    case "Fn::Sub" -> {
                        Map<String, Object> given = argument instanceof List<?> list ? asMap(list.get(1)) : Map.of();
                        Set<String> used = variables(argument);
                        for (String variable : used) {
                            if (given.containsKey(variable) || parameters.containsKey(variable) || PSEUDO.contains(variable)) {
                                continue;
                            }
                            if (variable.contains(".")) {
                                getAtt(template, variable.substring(0, variable.indexOf('.')), variable.substring(variable.indexOf('.') + 1), problems);
                            } else if (!resources.containsKey(variable)) {
                                problems.add("Sub " + variable);
                            }
                        }
                        if (!used.containsAll(given.keySet())) {
                            problems.add("Sub の使わない変数 " + given.keySet());
                        }
                    }
                    case "Fn::FindInMap" -> {
                        List<Object> path = asList(argument);
                        Object map = mappings.get(String.valueOf(path.get(0)));
                        boolean found = map != null && (path.get(1) instanceof String second
                                ? asMap(map).containsKey(second) && asMap(asMap(map).get(second)).containsKey(String.valueOf(path.get(2)))
                                : asMap(map).values().stream().allMatch(each -> asMap(each).containsKey(String.valueOf(path.get(2)))));
                        if (!found) {
                            problems.add("FindInMap " + argument);
                        }
                    }
                    default -> {
                        if (!FUNCTIONS.contains(function)) {
                            problems.add("使わない関数 " + function);
                        }
                    }
                }
            });
        }
        for (Object rule : template.section("Rules").values()) {
            walk(rule, (function, argument) -> {
                if (!RULE_FUNCTIONS.contains(function)) {
                    problems.add("Rules で使えない関数 " + function);
                }
                String parameter = switch (function) {
                    case "Ref" -> String.valueOf(argument);
                    case "Fn::ValueOf" -> String.valueOf(asList(argument).get(0));
                    default -> null;
                };
                if (parameter != null && !parameters.containsKey(parameter)) {
                    problems.add("Rules の parameter " + parameter);
                }
            });
        }
        resources.forEach((id, value) -> {
            Map<String, Object> resource = asMap(value);
            Object dependsOn = resource.get("DependsOn");
            List<Object> dependencies = dependsOn == null ? List.of() : dependsOn instanceof List<?> ? asList(dependsOn) : List.of(dependsOn);
            dependencies.stream().filter(each -> !resources.containsKey(String.valueOf(each))).forEach(each -> problems.add(id + " DependsOn " + each));
            if (resource.containsKey("Condition") && !conditions.containsKey(String.valueOf(resource.get("Condition")))) {
                problems.add(id + " Condition " + resource.get("Condition"));
            }
        });
        template.section("Outputs").forEach((name, value) -> {
            Object condition = asMap(value).get("Condition");
            if (condition != null && !conditions.containsKey(String.valueOf(condition))) {
                problems.add(name + " Condition " + condition);
            }
        });
        return problems;
    }

    private static void getAtt(CfnTemplate template, String logicalId, String attribute, List<String> problems) {
        if (!template.resources().containsKey(logicalId) || !CfnSchema.hasAttribute(template.type(logicalId), attribute)) {
            problems.add("GetAtt " + logicalId + "." + attribute);
        }
    }

    /** 循環した参照の道筋（無ければ空）。 */
    private static List<String> cycle(CfnTemplate template) {
        Map<String, Set<String>> edges = new LinkedHashMap<>();
        template.resources().forEach((id, value) -> {
            Set<String> targets = new LinkedHashSet<>();
            walk(value, (function, argument) -> {
                switch (function) {
                    case "Ref" -> targets.add(String.valueOf(argument));
                    case "Fn::GetAtt" -> targets.add(String.valueOf(asList(argument).get(0)));
                    case "Fn::Sub" -> variables(argument).forEach(variable -> targets.add(variable.replaceFirst("\\..*", "")));
                    default -> { }
                }
            });
            Object dependsOn = asMap(value).get("DependsOn");
            if (dependsOn != null) {
                (dependsOn instanceof List<?> ? asList(dependsOn) : List.of(dependsOn)).forEach(each -> targets.add(String.valueOf(each)));
            }
            targets.retainAll(template.resources().keySet());
            edges.put(id, targets);
        });
        Set<String> done = new LinkedHashSet<>();
        for (String id : edges.keySet()) {
            List<String> found = visit(id, edges, new ArrayList<>(), done);
            if (!found.isEmpty()) {
                return found;
            }
        }
        return List.of();
    }

    private static List<String> visit(String id, Map<String, Set<String>> edges, List<String> path, Set<String> done) {
        if (path.contains(id)) {
            return new ArrayList<>(path);
        }
        if (done.contains(id)) {
            return List.of();
        }
        path.add(id);
        for (String next : edges.get(id)) {
            List<String> found = visit(next, edges, path, done);
            if (!found.isEmpty()) {
                return found;
            }
        }
        path.remove(path.size() - 1);
        done.add(id);
        return List.of();
    }

    static Set<String> variables(Object argument) {
        String text = argument instanceof List<?> list ? String.valueOf(list.get(0)) : String.valueOf(argument);
        Set<String> names = new LinkedHashSet<>();
        Matcher matcher = VARIABLE.matcher(text);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    /** 関数（{@code Ref}・{@code Condition}・{@code Fn::*}）を全て渡す。{@code Properties} の中の名前 {@code Condition}（IAM）は関数ではない。 */
    static void walk(Object node, BiConsumer<String, Object> visitor) {
        if (node instanceof List<?> list) {
            list.forEach(each -> walk(each, visitor));
        } else if (node instanceof Map) {
            Map<String, Object> map = asMap(node);
            map.forEach((key, value) -> {
                if (map.size() == 1 && (key.equals("Ref") || key.startsWith("Fn::") || key.equals("Condition") && value instanceof String)) {
                    visitor.accept(key, value);
                }
                walk(value, visitor);
            });
        }
    }

    static void strings(Object node, java.util.function.Consumer<String> visitor) {
        if (node instanceof List<?> list) {
            list.forEach(each -> strings(each, visitor));
        } else if (node instanceof Map) {
            new LinkedHashMap<>(asMap(node)).forEach((key, value) -> {
                visitor.accept(key);
                strings(value, visitor);
            });
        } else if (node instanceof String text) {
            visitor.accept(text);
        }
    }
}
