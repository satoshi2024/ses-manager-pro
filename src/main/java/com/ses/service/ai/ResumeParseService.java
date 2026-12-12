package com.ses.service.ai;

import com.ses.dto.resume.ParsedResumeDto;

import java.util.Optional;

/**
 * スキルシートのテキストから構造化データを解析するサービスインターフェース。
 */
public interface ResumeParseService {

    /**
     * 抽出テキストを構造化データ（ParsedResumeDto）に変換する。
     *
     * @param extractedText 抽出されたプレーンテキスト
     * @return AIまたは規則解析による構造化結果
     * @throws com.ses.common.exception.BusinessException 解析失敗時
     */
    ParsedResumeDto parse(String extractedText);

    /**
     * ファイルを表の構造のまま解析する（Excel のスキルシート向け）。対応しない形式・実装では空を返し、
     * 呼び出し側はテキスト抽出と {@link #parse(String)} に戻る。
     *
     * @param storedFileName 保存ファイル名
     * @param ext            拡張子
     * @return 抽出テキストと解析結果
     */
    default Optional<DocumentParse> parseDocument(String storedFileName, String ext) {
        return Optional.empty();
    }

    /**
     * 解析結果に記録する解析元（{@code ai_provider}）。null なら設定の {@code ai.provider} を使う。
     */
    default String providerLabel() {
        return null;
    }

    /**
     * 解析結果に記録する解析方式（{@code ai_model}）。null なら設定の {@code ai.model} を使う。
     */
    default String modelLabel() {
        return null;
    }

    /** 表の構造から解析した結果と、確認画面・保存用の抽出テキスト。 */
    record DocumentParse(String extractedText, ParsedResumeDto parsed) {
    }
}
