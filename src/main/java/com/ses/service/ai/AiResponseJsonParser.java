package com.ses.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

/**
 * AI応答JSONの共通parser（#724 AI-07）。
 *
 * <p>従来はコードブロック（{@code ```}）を外す処理がgateway・マッチング・提案文に複製され、
 * 前後に説明文が付いた応答や、必須key欠落・型違いを用途ごとにばらばらに扱っていた。
 * 本クラスへ集約し、次を一箇所で行う。</p>
 * <ul>
 *   <li>コードブロック・前後の説明文を取り除いてJSON本体を取り出す</li>
 *   <li>用途ごとのschema検査（必須key・型・長さ）</li>
 * </ul>
 *
 * <p>schemaは「消費側が実際に使うkey」だけを必須にする。未知keyは許容し
 * （providerやpromptの将来の追加で落とさない）、任意keyは存在する場合だけ型を検査する。
 * マッチングの {@code score}・提案文の {@code matchScore} はschemaに含めず一切検査しない:
 * スコアはサーバー側の規則計算が正本であり（AI-02・AI-04）、AIが返した値
 * （範囲外の数値でも文字列でも）で応答全体を落とす理由がないためである。</p>
 *
 * <p>失敗時は応答本文を含まない固定文言の {@link IllegalArgumentException} を投げる
 * （応答に個人情報が含まれ得るため、例外・logへ本文を出さない）。</p>
 */
public final class AiResponseJsonParser {

    /** 検査に失敗したときの固定文言。応答本文は含めない。 */
    public static final String INVALID_MESSAGE = "AI応答がJSONではありません";

    private AiResponseJsonParser() {
    }

    private enum FieldType {
        STRING, NUMBER, OBJECT, ARRAY, STRING_ARRAY, NUMBER_ARRAY
    }

    /** @param maxLength STRINGは文字数、ARRAY系は要素数の上限。0以下は無制限。 */
    private record FieldSpec(String key, FieldType type, boolean required, int maxLength) {
        static FieldSpec required(String key, FieldType type, int maxLength) {
            return new FieldSpec(key, type, true, maxLength);
        }

        static FieldSpec optional(String key, FieldType type, int maxLength) {
            return new FieldSpec(key, type, false, maxLength);
        }
    }

    /**
     * 用途ごとのschema。取込用途は中核objectだけを必須にし、skills/careers/warnings等は
     * 任意（存在すれば型・長さを検査）とする: モデルが空のwarningsを省略しても
     * DTO側で補えるため、ここで落として再試行の機会まで奪わない。
     */
    private static final Map<String, List<FieldSpec>> SCHEMAS = Map.of(
            AiGatewayRequest.USE_MATCHING, List.of(
                    FieldSpec.required("reason", FieldType.STRING, 10_000),
                    FieldSpec.required("sellingPoints", FieldType.STRING, 10_000)),
            AiGatewayRequest.USE_PROPOSAL_DRAFT, List.of(
                    FieldSpec.required("emailText", FieldType.STRING, 20_000),
                    FieldSpec.required("matchReason", FieldType.STRING, 10_000),
                    FieldSpec.required("sellingPoints", FieldType.STRING, 10_000),
                    FieldSpec.optional("reason", FieldType.STRING, 10_000)),
            AiGatewayRequest.USE_INGEST_RESUME, List.of(
                    FieldSpec.required("engineer", FieldType.OBJECT, 0),
                    FieldSpec.optional("skills", FieldType.ARRAY, 500),
                    FieldSpec.optional("careers", FieldType.ARRAY, 500),
                    FieldSpec.optional("warnings", FieldType.STRING_ARRAY, 100)),
            AiGatewayRequest.USE_INGEST_PROJECT, List.of(
                    FieldSpec.required("project", FieldType.OBJECT, 0),
                    FieldSpec.optional("skills", FieldType.ARRAY, 500),
                    FieldSpec.optional("warnings", FieldType.STRING_ARRAY, 100)),
            AiGatewayRequest.USE_INGEST_BP, List.of(
                    FieldSpec.required("availability", FieldType.OBJECT, 0),
                    FieldSpec.optional("warnings", FieldType.STRING_ARRAY, 100)),
            AiGatewayRequest.USE_COPILOT, List.of(
                    FieldSpec.required("summaryText", FieldType.STRING, 10_000),
                    FieldSpec.required("claimKeys", FieldType.STRING_ARRAY, 100),
                    FieldSpec.optional("queryId", FieldType.STRING, 200)));

    /**
     * 応答からJSONを取り出して解析し、用途schemaで検査する。
     *
     * @param useCase {@link AiGatewayRequest} の用途。schema未定義の用途はJSONとして
     *                解析できることだけを検査する（学習候補は配列/objectの両形を許す）
     * @throws IllegalArgumentException JSONでない・schemaに合わない場合（本文を含まない固定文言）
     */
    public static JsonNode parse(ObjectMapper objectMapper, String text, String useCase) {
        return resolve(objectMapper, text, useCase).root();
    }

    /** 用途schemaなしの解析（JSONとして読めることだけを検査する）。 */
    public static JsonNode parse(ObjectMapper objectMapper, String text) {
        return parse(objectMapper, text, null);
    }

    /**
     * {@link #parse(ObjectMapper, String, String)} と同じ検査を行い、取り出したJSON文字列を返す。
     * gatewayが説明文・コードブロック付き応答を正規化して後段へ渡すために使う
     * （後段のDTO解析が説明文で失敗して再試行・失敗表示になるのを防ぐ）。
     */
    public static String normalize(ObjectMapper objectMapper, String text, String useCase) {
        return resolve(objectMapper, text, useCase).json();
    }

    private record Resolved(String json, JsonNode root) {
    }

    /**
     * 全体がそのままJSONならそれを使い（文字列scalar内の括弧等を誤って切り出さない）、
     * そうでなければ説明文・コードブロックからobject/arrayを取り出して解析する。
     * 説明文中の括弧（例: {@code 結果[1]: {...}}）を本体と誤らないよう、
     * 候補を順に試して用途schemaを通る最初のものを採用する。
     */
    private static Resolved resolve(ObjectMapper objectMapper, String text, String useCase) {
        if (text == null || text.isBlank()) {
            throw invalid();
        }
        String trimmed = text.trim();
        JsonNode whole = tryParseWhole(objectMapper, trimmed);
        if (whole != null) {
            validateSchema(whole, useCase);
            return new Resolved(trimmed, whole);
        }
        int candidates = 0;
        for (int i = 0; i < trimmed.length() && candidates < 20; i++) {
            char c = trimmed.charAt(i);
            if (c != '{' && c != '[') {
                continue;
            }
            candidates++;
            int end = balancedEnd(trimmed, i);
            if (end < 0) {
                continue;
            }
            String json = trimmed.substring(i, end + 1);
            try {
                JsonNode root = parseJson(objectMapper, json);
                validateSchema(root, useCase);
                return new Resolved(json, root);
            } catch (IllegalArgumentException ignored) {
                // 説明文中の括弧やschemaに合わない断片は次の候補へ進む。
            }
        }
        throw invalid();
    }

    /** 全体が単一のJSON値として読め、後ろに余分なtokenが無い場合だけそのnodeを返す。 */
    private static JsonNode tryParseWhole(ObjectMapper objectMapper, String trimmed) {
        try (com.fasterxml.jackson.core.JsonParser parser =
                     objectMapper.getFactory().createParser(trimmed)) {
            JsonNode root = objectMapper.readTree(parser);
            if (root == null || root.isMissingNode() || root.isNull()
                    || parser.nextToken() != null) {
                return null;
            }
            return root;
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * コードブロックと前後の説明文を取り除き、JSON本体の文字列を返す。
     * 文字列リテラル内の括弧・コードブロック記号に惑わされないよう、括弧の対応を
     * 文字列とエスケープを考慮して数える。全体がそのままJSON（scalarを含む）ならそれを返す。
     */
    public static String extractJson(String text) {
        if (text == null || text.isBlank()) {
            throw invalid();
        }
        String trimmed = text.trim();
        int start = firstJsonStart(trimmed);
        if (start < 0) {
            // object/arrayを含まない場合は、全体がJSON scalarとして読める場合だけ後段で通す。
            return trimmed;
        }
        int end = balancedEnd(trimmed, start);
        if (end < 0) {
            throw invalid();
        }
        return trimmed.substring(start, end + 1);
    }

    private static int firstJsonStart(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{' || c == '[') {
                return i;
            }
        }
        return -1;
    }

    /** startの括弧に対応する閉じ括弧の位置。文字列リテラル内は数えない。対応が無ければ-1。 */
    private static int balancedEnd(String text, int start) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
                if (depth == 0) {
                    return i;
                }
                if (depth < 0) {
                    return -1;
                }
            }
        }
        return -1;
    }

    private static JsonNode parseJson(ObjectMapper objectMapper, String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            if (root == null || root.isMissingNode() || root.isNull()) {
                throw invalid();
            }
            return root;
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw invalid();
        }
    }

    private static void validateSchema(JsonNode root, String useCase) {
        if (AiGatewayRequest.USE_LEARNING_CANDIDATE.equals(useCase)) {
            validateLearningCandidate(root);
            return;
        }
        List<FieldSpec> schema = useCase == null ? null : SCHEMAS.get(useCase);
        if (schema == null) {
            return;
        }
        if (!root.isObject()) {
            throw invalid();
        }
        for (FieldSpec spec : schema) {
            JsonNode value = root.get(spec.key());
            if (value == null || value.isNull()) {
                if (spec.required()) {
                    throw invalid();
                }
                continue;
            }
            validateField(value, spec);
        }
    }

    /** 学習候補は {@code [1,2]} と {@code {"courseIds":[1,2]}} の両形を受け付ける（既存の消費側と同じ）。 */
    private static void validateLearningCandidate(JsonNode root) {
        JsonNode ids = root.isArray() ? root : root.isObject() ? root.get("courseIds") : null;
        if (ids == null || ids.isNull()) {
            throw invalid();
        }
        validateField(ids, FieldSpec.required("courseIds", FieldType.NUMBER_ARRAY, 100));
    }

    private static void validateField(JsonNode value, FieldSpec spec) {
        boolean ok = switch (spec.type()) {
            case STRING -> value.isTextual()
                    && (!spec.required() || !value.asText().isBlank())
                    && withinLength(value.asText().length(), spec);
            case NUMBER -> value.isNumber();
            case OBJECT -> value.isObject();
            case ARRAY -> value.isArray() && withinLength(value.size(), spec);
            case STRING_ARRAY -> value.isArray() && withinLength(value.size(), spec)
                    && allElements(value, JsonNode::isTextual);
            case NUMBER_ARRAY -> value.isArray() && withinLength(value.size(), spec)
                    && allElements(value, JsonNode::isNumber);
        };
        if (!ok) {
            throw invalid();
        }
    }

    private static boolean withinLength(int length, FieldSpec spec) {
        return spec.maxLength() <= 0 || length <= spec.maxLength();
    }

    private static boolean allElements(JsonNode array, java.util.function.Predicate<JsonNode> predicate) {
        for (JsonNode element : array) {
            if (!predicate.test(element)) {
                return false;
            }
        }
        return true;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException(INVALID_MESSAGE);
    }
}
