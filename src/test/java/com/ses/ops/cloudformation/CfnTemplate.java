package com.ses.ops.cloudformation;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.AbstractConstruct;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CloudFormation の template（YAML）を読む。短縮形（{@code !Ref}・{@code !GetAtt}・{@code !Sub} 等）は、完全形と同じ
 * {@code {"Ref": …}}・{@code {"Fn::GetAtt": [論理 ID, 属性]}} にそろえる。YAML の読取りは既存の依存（SnakeYAML）だけで行う。
 */
public final class CfnTemplate {

    public static final Path DIRECTORY = Path.of("infra", "aws", "cloudformation");
    public static final List<String> NAMES = List.of("00-network", "10-data", "15-hold-journal", "20-registry", "30-app");

    private final String name;
    private final String text;
    private final Map<String, Object> root;

    private CfnTemplate(String name, String text, Map<String, Object> root) {
        this.name = name;
        this.text = text;
        this.root = root;
    }

    public static CfnTemplate load(String name) {
        Path path = DIRECTORY.resolve(name + ".yaml");
        try {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            return new CfnTemplate(name, text, asMap(parser().load(text)));
        } catch (IOException e) {
            throw new UncheckedIOException(path.toString(), e);
        }
    }

    /** 試験の中で作った文字列から読む（評価の部品そのものの試験に使う）。 */
    static CfnTemplate parse(String name, String text) {
        return new CfnTemplate(name, text, asMap(parser().load(text)));
    }

    public String name() {
        return name;
    }

    public String text() {
        return text;
    }

    public Map<String, Object> root() {
        return root;
    }

    /** 節（無ければ空）。 */
    public Map<String, Object> section(String section) {
        Object value = root.get(section);
        return value == null ? Map.of() : asMap(value);
    }

    public Map<String, Object> resources() {
        return section("Resources");
    }

    public Map<String, Object> resource(String logicalId) {
        Object resource = resources().get(logicalId);
        if (resource == null) {
            throw new IllegalArgumentException(name + " に resource " + logicalId + " がありません");
        }
        return asMap(resource);
    }

    public String type(String logicalId) {
        return String.valueOf(resource(logicalId).get("Type"));
    }

    public Map<String, Object> properties(String logicalId) {
        Object properties = resource(logicalId).get("Properties");
        return properties == null ? Map.of() : asMap(properties);
    }

    /** 指定の type の resource の論理 ID。 */
    public List<String> ofType(String type) {
        return resources().keySet().stream().filter(id -> type.equals(type(id))).toList();
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> asList(Object value) {
        return (List<Object>) value;
    }

    private static Yaml parser() {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        return new Yaml(new ShortForms(options));
    }

    private static final class ShortForms extends SafeConstructor {

        ShortForms(LoaderOptions options) {
            super(options);
            yamlMultiConstructors.put("!", new AbstractConstruct() {
                @Override
                public Object construct(Node node) {
                    return shortForm(node);
                }
            });
        }

        private Object shortForm(Node node) {
            String function = node.getTag().getValue().substring(1);
            Object argument;
            if (node instanceof ScalarNode scalar) {
                argument = constructScalar(scalar);
            } else if (node instanceof SequenceNode sequence) {
                argument = constructSequence(sequence);
            } else {
                argument = constructMapping((MappingNode) node);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            switch (function) {
                case "Ref", "Condition" -> result.put(function, argument);
                case "GetAtt" -> {
                    String target = String.valueOf(argument);
                    int dot = target.indexOf('.');
                    if (!(argument instanceof String) || dot < 1) {
                        throw new IllegalArgumentException("!GetAtt は 論理ID.属性 の形で書きます: " + argument);
                    }
                    result.put("Fn::GetAtt", List.of(target.substring(0, dot), target.substring(dot + 1)));
                }
                default -> result.put("Fn::" + function, argument);
            }
            return result;
        }
    }
}
