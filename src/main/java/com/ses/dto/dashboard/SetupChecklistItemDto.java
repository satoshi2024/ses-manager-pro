package com.ses.dto.dashboard;

/**
 * 初期設定のチェックリストの1項目（#1602）。
 *
 * @param key          項目のコード。画面の文言は {@code dashboard.setup.<key>} と {@code dashboard.setup.<key>.desc}
 * @param done         設定が済んでいるか
 * @param missingCount 足りない件数（件数で表せない項目は 0）
 * @param link         設定する画面
 * @param optional     使う会社だけに要る設定か（未設定でも他の業務は止まらない）
 */
public record SetupChecklistItemDto(String key, boolean done, long missingCount, String link, boolean optional) {
}
