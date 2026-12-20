package com.ses.service.ai;

/**
 * JSON応答を要求する用途で、providerのJSONモード
 * （Geminiの {@code responseMimeType}、OpenAI互換の {@code response_format}）を使える
 * テキスト生成実装の契約（#724 AI-07）。
 *
 * <p>{@link AiTextService#generate(String)} は従来どおりJSONモードなしの呼出しとし、
 * gatewayは {@code requireJson=true} のときだけ本契約の
 * {@link #generate(String, boolean)} を呼ぶ。本契約を持たない実装
 * （local provider・test double）は従来の {@code generate(String)} で呼ばれ、
 * 応答は {@link AiResponseJsonParser} の共通検査を受ける。</p>
 */
public interface AiJsonModeTextService extends AiTextService {

    /**
     * @param prompt      送信するプロンプト
     * @param requireJson trueならproviderのJSONモードで生成する
     * @return 生成されたテキスト
     */
    String generate(String prompt, boolean requireJson);

    /**
     * JSONモード・用途別出力token上限・token usageを同時に扱う呼出し
     * （#724 AI-06＋AI-07 の整合）。gatewayは通常送信でこちらを呼ぶ。
     * 外部providerは3つ全てを1回のrequestへ反映して上書きすること。
     * 既定実装は、JSONモード時は {@link #generate(String, boolean)}（usageなし）、
     * それ以外は {@link AiTextService#generateWithUsage(String, int)} へ委譲する
     * （test double・JSONモードだけ実装した旧実装用）。
     */
    default AiGenerationResult generateWithUsage(String prompt, int maxOutputTokens, boolean requireJson) {
        if (requireJson) {
            return new AiGenerationResult(generate(prompt, true), null);
        }
        return generateWithUsage(prompt, maxOutputTokens);
    }
}
