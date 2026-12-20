package com.ses.service.ai;

/**
 * 通常用途のprovider応答（#724 AI-06）。本文と、providerが返したtoken usage。
 * usageは監査へ記録して利用上限の集計に使う。providerがusageを返さない場合はnullで、
 * その場合の費用は監査上 NOT_MEASURED のままになる（推定で埋めない）。
 * 型は経営Copilotと共通の {@link CopilotProviderUsage} を使う（監査の記録形式をそろえるため）。
 */
public record AiGenerationResult(String text, CopilotProviderUsage usage) {
}
