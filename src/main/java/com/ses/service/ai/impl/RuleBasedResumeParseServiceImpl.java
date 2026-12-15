package com.ses.service.ai.impl;

import com.ses.dto.resume.ParsedResumeDto;
import com.ses.service.DocumentGridExtractor;
import com.ses.service.ai.ResumeParseService;
import com.ses.service.resume.parse.ResumeGridParser;
import com.ses.service.resume.parse.SkillVocabularyProvider;
import com.ses.service.resume.parse.TextGridBuilder;
import com.ses.service.resume.parse.WorkbookGrid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * スキルシートの規則解析（AI を使わない取込）。ai.provider が gemini 以外のとき使う（@ConditionalOnExpression）。
 *
 * <p>Excel（xlsx/xls）は表の構造のまま読み、凡例付きのスキル表・業務経歴の表・基本情報のラベルを解析する。
 * PDF は罫線からセルの格子を復元して（{@link com.ses.service.resume.parse.PdfGridReader}）同じ規則で読む。
 * Word（docx）は本文の段落と表を順に格子へ積んで（{@link com.ses.service.resume.parse.DocxGridReader}）同じ規則で読む。
 * 罫線の無い PDF・読めない docx・テキストは、抽出テキストを行と列（TAB・連続空白）に分けて同じ規則で読む。
 * 読み取れなかった項目は空にし、補正・推定・未読取の箇所は注記（FieldNote）に残して確認画面で直せるようにする。</p>
 */
@Slf4j
@Service
@ConditionalOnExpression("!'gemini'.equalsIgnoreCase('${ai.provider:mock}') && !'openai-compatible'.equalsIgnoreCase('${ai.provider:mock}')")
public class RuleBasedResumeParseServiceImpl implements ResumeParseService {

    /** ai_provider に記録する値 */
    public static final String PROVIDER = "local-rule";
    /** ai_model に記録する値（解析規則の版） */
    public static final String MODEL = "resume-grid-v1";
    /** 保存する抽出テキストの上限（テキスト抽出と同じ） */
    private static final int MAX_TEXT_CHARS = 60_000;

    private final DocumentGridExtractor documentGridExtractor;
    private final ResumeGridParser resumeGridParser;
    private final SkillVocabularyProvider skillVocabularyProvider;

    public RuleBasedResumeParseServiceImpl(DocumentGridExtractor documentGridExtractor,
                                           ResumeGridParser resumeGridParser,
                                           SkillVocabularyProvider skillVocabularyProvider) {
        this.documentGridExtractor = documentGridExtractor;
        this.resumeGridParser = resumeGridParser;
        this.skillVocabularyProvider = skillVocabularyProvider;
    }

    @Override
    public ParsedResumeDto parse(String extractedText) {
        if (extractedText == null || extractedText.isBlank()) {
            ParsedResumeDto empty = new ParsedResumeDto();
            empty.setEngineer(new ParsedResumeDto.EngineerPart());
            empty.setSkills(new ArrayList<>());
            empty.setCareers(new ArrayList<>());
            empty.setWarnings(new ArrayList<>(List.of("テキストが空のため解析できませんでした")));
            return empty;
        }
        return parseText(extractedText,
                "表の構造を持たない形式のため、テキストから読み取りました。表の項目を確認してください");
    }

    @Override
    public Optional<DocumentParse> parseDocument(String storedFileName, String ext) {
        String normalized = ext == null ? "" : ext.trim().toLowerCase(Locale.ROOT);
        if (!"xlsx".equals(normalized) && !"xls".equals(normalized) && !"pdf".equals(normalized) && !"docx".equals(normalized)) {
            return Optional.empty();
        }
        Optional<WorkbookGrid> grid = documentGridExtractor.extractGrid(storedFileName, normalized);
        if (grid.isEmpty()) {
            return Optional.empty();
        }
        String text = grid.get().toPlainText();
        if (text.length() > MAX_TEXT_CHARS) {
            text = text.substring(0, MAX_TEXT_CHARS);
        }
        if (text.isBlank()) {
            return Optional.empty();
        }
        ParsedResumeDto parsed;
        try {
            parsed = resumeGridParser.parse(grid.get(), skillVocabularyProvider.current());
        } catch (RuntimeException e) {
            // 格子の組み立てはできているのに規則解析だけが落ちた場合、ジョブ全体を失敗にせず
            // 格子から起こしたテキストの解析に落とす（劣化は警告で確認者に伝える）。
            // Error はここでは捕まえず、呼び出し側でジョブの失敗として記録する。
            log.warn("表の構造からの解析に失敗したためテキスト解析に戻します: ext={}", normalized, e);
            parsed = parseText(text,
                    "表の構造からの解析に失敗したため、テキストから読み取りました。表の項目を確認してください");
        }
        log.info("スキルシートを表の構造から解析しました: skills={}, careers={}, warnings={}",
                parsed.getSkills().size(), parsed.getCareers().size(), parsed.getWarnings().size());
        return Optional.of(new DocumentParse(text, parsed));
    }

    /** テキストを行と列に分けて解析し、先頭に読み取り方の警告を付ける。 */
    private ParsedResumeDto parseText(String extractedText, String warning) {
        ParsedResumeDto dto = resumeGridParser.parse(TextGridBuilder.build(extractedText),
                skillVocabularyProvider.current());
        dto.getWarnings().add(0, warning);
        return dto;
    }

    @Override
    public String providerLabel() {
        return PROVIDER;
    }

    @Override
    public String modelLabel() {
        return MODEL;
    }
}
