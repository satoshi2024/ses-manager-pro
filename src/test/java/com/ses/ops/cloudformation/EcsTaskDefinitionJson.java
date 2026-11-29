package com.ses.ops.cloudformation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;

import static com.ses.ops.cloudformation.CfnTemplate.asMap;

/**
 * {@code AWS::ECS::TaskDefinition} の展開した property を、ECS の API（{@code RegisterTaskDefinition}）の JSON の形にする。
 * CloudFormation の名前は先頭が大文字で、一部は書き方が違う（{@code FilesystemId}・{@code IAM}・{@code EFSVolumeConfiguration}）。
 */
final class EcsTaskDefinitionJson {

    static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, String> SPECIAL = Map.of(
            "FilesystemId", "fileSystemId", "IAM", "iam", "EFSVolumeConfiguration", "efsVolumeConfiguration");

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
        return SPECIAL.containsKey(name) ? SPECIAL.get(name) : Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }
}
