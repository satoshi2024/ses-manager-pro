package com.ses.ops.cloudformation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.ses.ops.cloudformation.CfnTemplate.asMap;

/**
 * {@code AWS::ECS::TaskDefinition} の展開した property を、ECS の API（{@code RegisterTaskDefinition}）の JSON の形にする。
 *
 * <p>名前は CloudFormation の綴りの一覧だけを受け付ける。CloudFormation の綴りは API と規則どおりには違わない
 * （{@code FilesystemId}・{@code IAM}・{@code EFSVolumeConfiguration}）ため、先頭を小文字にするだけの変換では、CloudFormation が知らない
 * 綴り（{@code FileSystemId} 等）を正しい JSON に直してしまい、誤りに気付けない。</p>
 */
final class EcsTaskDefinitionJson {

    static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, String> SPECIAL = Map.of(
            "FilesystemId", "fileSystemId", "IAM", "iam", "EFSVolumeConfiguration", "efsVolumeConfiguration");
    /** 先頭を小文字にすれば API の名前になる、CloudFormation の綴り。 */
    private static final Set<String> REGULAR = Set.of("Family", "NetworkMode", "RequiresCompatibilities", "RuntimePlatform", "CpuArchitecture",
            "OperatingSystemFamily", "Cpu", "Memory", "ExecutionRoleArn", "TaskRoleArn", "ContainerDefinitions", "Volumes", "Name", "Image",
            "Essential", "StopTimeout", "ReadonlyRootFilesystem", "LinuxParameters", "InitProcessEnabled", "PortMappings", "ContainerPort",
            "Protocol", "Environment", "Value", "Secrets", "ValueFrom", "MountPoints", "SourceVolume", "ContainerPath", "ReadOnly",
            "LogConfiguration", "LogDriver", "Options", "HealthCheck", "Command", "Interval", "Timeout", "Retries", "StartPeriod",
            "RestartPolicy", "Enabled", "RestartAttemptPeriod", "TransitEncryption", "AuthorizationConfig", "AccessPointId");

    private EcsTaskDefinitionJson() {
    }

    static ObjectNode render(Map<String, Object> properties) {
        ObjectNode json = (ObjectNode) convert(properties, false);
        // ECS の API では環境変数の値は全て文字列（CloudFormation は parameter の数もそのまま文字列にして渡す）
        for (JsonNode container : json.path("containerDefinitions")) {
            for (JsonNode setting : container.path("environment")) {
                ((ObjectNode) setting).put("value", setting.path("value").asText());
            }
        }
        return json;
    }

    private static JsonNode convert(Object value, boolean keepNames) {
        if (value instanceof Map) {
            ObjectNode object = JsonNodeFactory.instance.objectNode();
            asMap(value).forEach((name, each) -> object.set(keepNames ? name : apiName(name), convert(each, name.equals("Options"))));
            return object;
        }
        if (value instanceof List<?> list) {
            ArrayNode array = JsonNodeFactory.instance.arrayNode();
            list.forEach(each -> array.add(convert(each, keepNames)));
            return array;
        }
        return JSON.valueToTree(value);
    }

    private static String apiName(String name) {
        if (SPECIAL.containsKey(name)) {
            return SPECIAL.get(name);
        }
        if (!REGULAR.contains(name)) {
            throw new IllegalArgumentException("CloudFormation の task definition に無い綴りです: " + name);
        }
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }
}
