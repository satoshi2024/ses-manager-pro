package com.ses.dto.contractdocument;

/**
 * テンプレート編集画面の差し込み項目一覧（#829）。
 * ラベル・区分名はサーバ側で利用者言語に解決して返す（JSで文言keyを連結しない）。
 *
 * @param key           {@code {{key}}} のキー
 * @param label         項目名
 * @param category      区分コード（contract / amount / party / engineer / other）
 * @param categoryLabel 区分名
 * @param placeholder   本文へ挿入する記法（{@code {{key}}}）
 */
public record ContractTemplateFieldDto(String key, String label, String category,
                                       String categoryLabel, String placeholder) {
}
