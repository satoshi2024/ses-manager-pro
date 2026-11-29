package com.ses.ops.cloudformation;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.ses.ops.cloudformation.CfnTemplate.asList;
import static com.ses.ops.cloudformation.CfnTemplate.asMap;

/**
 * template を、決めた parameter・他の stack の出力で展開する（AWS を呼ばない）。resource の物理 ID と属性は、種類ごとに決めた形の
 * 架空の値にする。使えない関数・未定義の参照は例外にする（黙って空にしない）。
 */
public final class CfnStack {

    static final String REGION = "ap-northeast-1";
    static final String ACCOUNT = "123456789012";
    /** {@code AWS::NoValue}。list の要素・map の項目として出た時は取り除く。 */
    private static final Object NO_VALUE = new Object();
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([^!{}][^{}]*)}");

    private final CfnTemplate template;
    private final String stackName;
    private final Map<String, String> parameters = new LinkedHashMap<>();
    private final Map<String, Object> imports;
    /** subnet の ID ごとの VPC と AZ（{@code Rules} の {@code Fn::ValueOf} が読む AWS 側の値）。 */
    private final Map<String, Map<String, String>> awsAttributes = new LinkedHashMap<>();

    public CfnStack(CfnTemplate template, String stackName, Map<String, String> given, Map<String, Object> imports) {
        this.template = template;
        this.stackName = stackName;
        this.imports = imports;
        for (Map.Entry<String, Object> parameter : template.section("Parameters").entrySet()) {
            Object defaultValue = asMap(parameter.getValue()).get("Default");
            String value = given.getOrDefault(parameter.getKey(), defaultValue == null ? null : String.valueOf(defaultValue));
            if (value == null) {
                throw new IllegalArgumentException(template.name() + " の parameter " + parameter.getKey() + " の値がありません");
            }
            parameters.put(parameter.getKey(), value);
        }
        for (String name : given.keySet()) {
            if (!parameters.containsKey(name)) {
                throw new IllegalArgumentException(template.name() + " に parameter " + name + " はありません");
            }
        }
    }

    public CfnTemplate template() {
        return template;
    }

    public String parameter(String name) {
        return parameters.get(name);
    }

    void awsAttribute(String id, String attribute, String value) {
        awsAttributes.computeIfAbsent(id, ignored -> new LinkedHashMap<>()).put(attribute, value);
    }

    // ---- parameter の検査（CloudFormation が作成の前に行う物）

    /** AllowedPattern・AllowedValues・MinValue・MaxValue・MaxLength に反する parameter。 */
    public List<String> parameterProblems() {
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, Object> entry : template.section("Parameters").entrySet()) {
            String problem = parameterProblem(asMap(entry.getValue()), parameters.get(entry.getKey()));
            if (problem != null) {
                problems.add(entry.getKey() + ": " + problem);
            }
        }
        return problems;
    }

    static String parameterProblem(Map<String, Object> definition, String value) {
        Object pattern = definition.get("AllowedPattern");
        if (pattern != null && !Pattern.matches((String) pattern, value)) {
            return "AllowedPattern";
        }
        Object allowed = definition.get("AllowedValues");
        if (allowed != null && asList(allowed).stream().noneMatch(each -> String.valueOf(each).equals(value))) {
            return "AllowedValues";
        }
        if ("Number".equals(definition.get("Type"))) {
            if (!value.matches("[0-9]+")) {
                return "Number";
            }
            BigInteger number = new BigInteger(value);
            Object min = definition.get("MinValue");
            Object max = definition.get("MaxValue");
            if (min != null && number.compareTo(new BigInteger(String.valueOf(min))) < 0
                    || max != null && number.compareTo(new BigInteger(String.valueOf(max))) > 0) {
                return "MinValue/MaxValue";
            }
        }
        return null;
    }

    // ---- Rules（template の assertion）

    /** 満たさない assertion の説明。 */
    public List<String> ruleViolations() {
        List<String> violations = new ArrayList<>();
        for (Object value : template.section("Rules").values()) {
            Map<String, Object> rule = asMap(value);
            if (rule.containsKey("RuleCondition") && !ruleBoolean(rule.get("RuleCondition"))) {
                continue;
            }
            for (Object each : asList(rule.get("Assertions"))) {
                Map<String, Object> assertion = asMap(each);
                if (!ruleBoolean(assertion.get("Assert"))) {
                    violations.add(String.valueOf(assertion.get("AssertDescription")));
                }
            }
        }
        return violations;
    }

    private boolean ruleBoolean(Object node) {
        Map.Entry<String, Object> function = single(node);
        List<Object> arguments = function.getValue() instanceof List<?> list ? new ArrayList<>(list) : List.of(function.getValue());
        return switch (function.getKey()) {
            case "Fn::Equals" -> ruleValue(arguments.get(0)).equals(ruleValue(arguments.get(1)));
            case "Fn::Not" -> !ruleBoolean(arguments.get(0));
            case "Fn::And" -> arguments.stream().allMatch(this::ruleBoolean);
            case "Fn::Or" -> arguments.stream().anyMatch(this::ruleBoolean);
            case "Fn::Contains" -> ruleList(arguments.get(0)).contains(ruleValue(arguments.get(1)));
            case "Fn::EachMemberEquals" -> ruleList(arguments.get(0)).stream().allMatch(ruleValue(arguments.get(1))::equals);
            case "Fn::EachMemberIn" -> ruleList(arguments.get(1)).containsAll(ruleList(arguments.get(0)));
            default -> throw new IllegalArgumentException("Rules で使えない関数です: " + function.getKey());
        };
    }

    private String ruleValue(Object node) {
        if (node instanceof String text) {
            return text;
        }
        Map.Entry<String, Object> function = single(node);
        if (function.getKey().equals("Ref")) {
            return requireParameter(String.valueOf(function.getValue()));
        }
        if (function.getKey().equals("Fn::ValueOf")) {
            List<Object> arguments = asList(function.getValue());
            return awsValue(requireParameter(String.valueOf(arguments.get(0))), String.valueOf(arguments.get(1)));
        }
        throw new IllegalArgumentException("Rules で使えない関数です: " + function.getKey());
    }

    private List<String> ruleList(Object node) {
        if (node instanceof List<?> list) {
            return list.stream().map(this::ruleValue).toList();
        }
        Map.Entry<String, Object> function = single(node);
        if (function.getKey().equals("Fn::RefAll")) {
            // AWS の文書は「その account と region の全ての値」と説明する。parameter に選んだ物だけとは限らない
            java.util.Set<String> all = new java.util.LinkedHashSet<>(parametersOfType(String.valueOf(function.getValue())));
            if (function.getValue().equals("AWS::EC2::VPC::Id")) {
                awsAttributes.values().forEach(attributes -> all.add(attributes.get("VpcId")));
            }
            return List.copyOf(all);
        }
        if (function.getKey().equals("Fn::ValueOfAll")) {
            List<Object> arguments = asList(function.getValue());
            return parametersOfType(String.valueOf(arguments.get(0))).stream()
                    .map(id -> awsValue(id, String.valueOf(arguments.get(1)))).toList();
        }
        throw new IllegalArgumentException("Rules で使えない関数です: " + function.getKey());
    }

    private List<String> parametersOfType(String type) {
        return template.section("Parameters").entrySet().stream()
                .filter(entry -> type.equals(asMap(entry.getValue()).get("Type")))
                .map(entry -> parameters.get(entry.getKey())).toList();
    }

    private String awsValue(String id, String attribute) {
        String value = awsAttributes.getOrDefault(id, Map.of()).get(attribute);
        if (value == null) {
            throw new IllegalArgumentException("AWS 側の値がありません: " + id + "." + attribute);
        }
        return value;
    }

    private String requireParameter(String name) {
        String value = parameters.get(name);
        if (value == null) {
            throw new IllegalArgumentException("parameter " + name + " がありません");
        }
        return value;
    }

    // ---- 展開

    public boolean condition(String name) {
        Object definition = template.section("Conditions").get(name);
        if (definition == null) {
            throw new IllegalArgumentException("condition " + name + " がありません");
        }
        return conditionValue(definition);
    }

    private boolean conditionValue(Object node) {
        Map.Entry<String, Object> function = single(node);
        return switch (function.getKey()) {
            case "Condition" -> condition(String.valueOf(function.getValue()));
            case "Fn::Equals" -> {
                List<Object> arguments = asList(function.getValue());
                yield String.valueOf(resolve(arguments.get(0))).equals(String.valueOf(resolve(arguments.get(1))));
            }
            case "Fn::Not" -> !conditionValue(asList(function.getValue()).get(0));
            case "Fn::And" -> asList(function.getValue()).stream().allMatch(this::conditionValue);
            case "Fn::Or" -> asList(function.getValue()).stream().anyMatch(this::conditionValue);
            default -> throw new IllegalArgumentException("Conditions で使えない関数です: " + function.getKey());
        };
    }

    /** 作られるか（{@code Condition} が無いか、成り立つ）。 */
    public boolean created(String logicalId) {
        Object condition = template.resource(logicalId).get("Condition");
        return condition == null || condition(String.valueOf(condition));
    }

    public Map<String, Object> properties(String logicalId) {
        return asMap(resolve(template.properties(logicalId)));
    }

    /** 他の stack が読む出力（Export の名前と値）。 */
    public Map<String, Object> exports() {
        Map<String, Object> exports = new LinkedHashMap<>();
        outputs().forEach((logicalId, output) -> {
            if (asMap(output).containsKey("Export")) {
                exports.put(String.valueOf(asMap(asMap(output).get("Export")).get("Name")), asMap(output).get("Value"));
            }
        });
        return exports;
    }

    public Map<String, Object> outputs() {
        Map<String, Object> outputs = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : template.section("Outputs").entrySet()) {
            Map<String, Object> output = asMap(entry.getValue());
            if (output.containsKey("Condition") && !condition(String.valueOf(output.get("Condition")))) {
                continue;
            }
            Map<String, Object> copy = new LinkedHashMap<>(output);
            copy.remove("Condition");
            outputs.put(entry.getKey(), resolve(copy));
        }
        return outputs;
    }

    public Object resolve(Object node) {
        if (node instanceof List<?> list) {
            return list.stream().map(this::resolve).filter(value -> value != NO_VALUE).toList();
        }
        if (!(node instanceof Map)) {
            return node;
        }
        Map<String, Object> map = asMap(node);
        if (map.size() == 1) {
            Map.Entry<String, Object> entry = map.entrySet().iterator().next();
            if (entry.getKey().equals("Ref") || entry.getKey().startsWith("Fn::")) {
                return function(entry.getKey(), entry.getValue());
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, value) -> {
            Object resolved = resolve(value);
            if (resolved != NO_VALUE) {
                result.put(key, resolved);
            }
        });
        return result;
    }

    private Object function(String name, Object argument) {
        return switch (name) {
            case "Ref" -> ref(String.valueOf(argument));
            case "Fn::GetAtt" -> attribute(String.valueOf(asList(argument).get(0)), String.valueOf(asList(argument).get(1)));
            case "Fn::Sub" -> sub(argument);
            case "Fn::Join" -> String.join(String.valueOf(asList(argument).get(0)),
                    asList(resolve(asList(argument).get(1))).stream().map(String::valueOf).toList());
            case "Fn::Select" -> asList(resolve(asList(argument).get(1))).get(Integer.parseInt(String.valueOf(asList(argument).get(0))));
            case "Fn::GetAZs" -> List.of(REGION + "a", REGION + "c", REGION + "d");
            case "Fn::Cidr" -> cidr(String.valueOf(resolve(asList(argument).get(0))),
                    Integer.parseInt(String.valueOf(resolve(asList(argument).get(1)))),
                    Integer.parseInt(String.valueOf(resolve(asList(argument).get(2)))));
            case "Fn::FindInMap" -> findInMap(asList(argument));
            case "Fn::If" -> resolve(asList(argument).get(condition(String.valueOf(asList(argument).get(0))) ? 1 : 2));
            case "Fn::ImportValue" -> {
                String export = String.valueOf(resolve(argument));
                if (!imports.containsKey(export)) {
                    throw new IllegalArgumentException("export " + export + " がありません");
                }
                yield imports.get(export);
            }
            default -> throw new IllegalArgumentException("使えない関数です: " + name);
        };
    }

    private Object findInMap(List<Object> arguments) {
        Object value = template.section("Mappings").get(String.valueOf(resolve(arguments.get(0))));
        for (int i = 1; i <= 2; i++) {
            value = value == null ? null : asMap(value).get(String.valueOf(resolve(arguments.get(i))));
        }
        return Objects.requireNonNull(value, () -> "Mappings に値がありません: " + arguments);
    }

    private String sub(Object argument) {
        String text = argument instanceof List<?> list ? String.valueOf(list.get(0)) : String.valueOf(argument);
        Map<String, Object> variables = argument instanceof List<?> list ? asMap(list.get(1)) : Map.of();
        Matcher matcher = VARIABLE.matcher(text);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String variable = matcher.group(1);
            Object value;
            if (variables.containsKey(variable)) {
                value = resolve(variables.get(variable));
            } else if (variable.contains(".")) {
                int dot = variable.indexOf('.');
                value = attribute(variable.substring(0, dot), variable.substring(dot + 1));
            } else {
                value = ref(variable);
            }
            matcher.appendReplacement(result, Matcher.quoteReplacement(String.valueOf(value)));
        }
        return matcher.appendTail(result).toString();
    }

    private Object ref(String name) {
        switch (name) {
            case "AWS::NoValue" -> {
                return NO_VALUE;
            }
            case "AWS::Region" -> {
                return REGION;
            }
            case "AWS::AccountId" -> {
                return ACCOUNT;
            }
            case "AWS::Partition" -> {
                return "aws";
            }
            case "AWS::URLSuffix" -> {
                return "amazonaws.com";
            }
            case "AWS::StackName" -> {
                return stackName;
            }
            default -> {
                if (parameters.containsKey(name)) {
                    return parameters.get(name);
                }
                return physicalId(name);
            }
        }
    }

    /** {@code Ref} が返す架空の値。 */
    private String physicalId(String logicalId) {
        if (!template.resources().containsKey(logicalId)) {
            throw new IllegalArgumentException(template.name() + " に " + logicalId + " がありません");
        }
        if (!created(logicalId)) {
            throw new IllegalArgumentException(template.name() + " の " + logicalId + " は、この条件では作られません（条件の無い所から参照している）");
        }
        String hex = String.format("%08x", (stackName + logicalId).hashCode()) + "0123456789abcdef0".substring(0, 9);
        return switch (template.type(logicalId)) {
            case "AWS::SecretsManager::Secret" -> "arn:aws:secretsmanager:" + REGION + ":" + ACCOUNT + ":secret:"
                    + resolve(template.properties(logicalId).get("Name")) + "-Ab12Cd";
            case "AWS::EFS::FileSystem" -> "fs-" + hex;
            case "AWS::EFS::AccessPoint" -> "fsap-" + hex;
            case "AWS::Logs::LogGroup" -> String.valueOf(resolve(template.properties(logicalId).get("LogGroupName")));
            case "AWS::RDS::DBInstance" -> String.valueOf(resolve(template.properties(logicalId).get("DBInstanceIdentifier")));
            case "AWS::Backup::BackupVault" -> String.valueOf(resolve(template.properties(logicalId).get("BackupVaultName")));
            case "AWS::EC2::SecurityGroup" -> "sg-" + hex;
            case "AWS::EC2::Subnet" -> "subnet-" + hex;
            case "AWS::EC2::VPC" -> "vpc-" + hex;
            case "AWS::EC2::EIP" -> "198.51.100." + Math.floorMod(logicalId.hashCode(), 250);
            case "AWS::ECS::TaskDefinition" -> "arn:aws:ecs:" + REGION + ":" + ACCOUNT + ":task-definition/"
                    + resolve(template.properties(logicalId).get("Family")) + ":1";
            case "AWS::ECS::Service" -> "arn:aws:ecs:" + REGION + ":" + ACCOUNT + ":service/" + stackName + "/" + logicalId;
            case "AWS::SNS::Topic" -> "arn:aws:sns:" + REGION + ":" + ACCOUNT + ":" + resolve(template.properties(logicalId).get("TopicName"));
            case "AWS::ElasticLoadBalancingV2::LoadBalancer", "AWS::ElasticLoadBalancingV2::TargetGroup",
                 "AWS::ElasticLoadBalancingV2::Listener" -> "arn:aws:elasticloadbalancing:" + REGION + ":" + ACCOUNT + ":" + logicalId + "/" + hex;
            default -> stackName + "-" + logicalId + "-" + hex;
        };
    }

    /** {@code Fn::GetAtt} が返す架空の値。 */
    private Object attribute(String logicalId, String attribute) {
        String id = physicalId(logicalId);
        return switch (template.type(logicalId) + "." + attribute) {
            case "AWS::RDS::DBInstance.Endpoint.Address" -> id + ".abcdefghijkl." + REGION + ".rds.amazonaws.com";
            case "AWS::RDS::DBInstance.MasterUserSecret.SecretArn" ->
                    "arn:aws:secretsmanager:" + REGION + ":" + ACCOUNT + ":secret:rds!db-00000000-Ab12Cd";
            case "AWS::IAM::Role.Arn" -> "arn:aws:iam::" + ACCOUNT + ":role/" + id;
            case "AWS::KMS::Key.Arn" -> "arn:aws:kms:" + REGION + ":" + ACCOUNT + ":key/" + id;
            case "AWS::EFS::FileSystem.Arn" -> "arn:aws:elasticfilesystem:" + REGION + ":" + ACCOUNT + ":file-system/" + id;
            case "AWS::EFS::AccessPoint.Arn" -> "arn:aws:elasticfilesystem:" + REGION + ":" + ACCOUNT + ":access-point/" + id;
            case "AWS::Logs::LogGroup.Arn" -> "arn:aws:logs:" + REGION + ":" + ACCOUNT + ":log-group:" + id + ":*";
            case "AWS::ECR::Repository.RepositoryUri" -> ACCOUNT + ".dkr.ecr." + REGION + ".amazonaws.com/"
                    + resolve(template.properties(logicalId).get("RepositoryName"));
            case "AWS::ECR::Repository.Arn" -> "arn:aws:ecr:" + REGION + ":" + ACCOUNT + ":repository/"
                    + resolve(template.properties(logicalId).get("RepositoryName"));
            case "AWS::EC2::SecurityGroup.GroupId" -> id;
            case "AWS::EC2::Subnet.CidrBlock" -> resolve(template.properties(logicalId).get("CidrBlock"));
            case "AWS::EC2::EIP.AllocationId" -> "eipalloc-" + logicalId;
            default -> {
                if (!CfnSchema.hasAttribute(template.type(logicalId), attribute)) {
                    throw new IllegalArgumentException(template.type(logicalId) + " に属性 " + attribute + " はありません");
                }
                yield id + "/" + attribute;
            }
        };
    }

    /** {@code Fn::Cidr}（IPv4 だけ）。 */
    private static List<Object> cidr(String block, int count, int hostBits) {
        String[] parts = block.split("/");
        long base = 0;
        for (String octet : parts[0].split("\\.")) {
            base = base * 256 + Integer.parseInt(octet);
        }
        if ((long) count << hostBits > 1L << (32 - Integer.parseInt(parts[1]))) {
            throw new IllegalArgumentException(block + " に /" + (32 - hostBits) + " が " + count + " 個入りません");
        }
        List<Object> result = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            long address = base + ((long) i << hostBits);
            result.add((address >> 24 & 255) + "." + (address >> 16 & 255) + "." + (address >> 8 & 255) + "." + (address & 255)
                    + "/" + (32 - hostBits));
        }
        return result;
    }

    private static Map.Entry<String, Object> single(Object node) {
        if (!(node instanceof Map) || asMap(node).size() != 1) {
            throw new IllegalArgumentException("関数の形ではありません: " + node);
        }
        return asMap(node).entrySet().iterator().next();
    }
}
