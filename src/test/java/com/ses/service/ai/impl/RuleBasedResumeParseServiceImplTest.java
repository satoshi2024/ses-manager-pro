package com.ses.service.ai.impl;

import com.ses.dto.resume.ParsedResumeDto;
import com.ses.service.DocumentGridExtractor;
import com.ses.service.ai.ResumeParseService;
import com.ses.service.resume.parse.ResumeGridParser;
import com.ses.service.resume.parse.SkillNameNormalizer;
import com.ses.service.resume.parse.SkillVocabularyProvider;
import com.ses.service.resume.parse.StationDictionary;
import com.ses.service.resume.parse.TextGridBuilder;
import com.ses.service.resume.parse.WorkbookGrid;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuleBasedResumeParseServiceImplTest {

    private DocumentGridExtractor gridExtractor;
    private RuleBasedResumeParseServiceImpl service;

    @BeforeEach
    void setUp() {
        gridExtractor = mock(DocumentGridExtractor.class);
        SkillVocabularyProvider vocabulary = mock(SkillVocabularyProvider.class);
        when(vocabulary.current()).thenReturn(SkillNameNormalizer.defaultInstance());
        service = new RuleBasedResumeParseServiceImpl(gridExtractor, new ResumeGridParser(new StationDictionary()), vocabulary);
    }

    @Test
    void Excelは表の構造のまま解析する() {
        WorkbookGrid grid = TextGridBuilder.build("氏名\tテスト 三郎\nJava\t◎");
        when(gridExtractor.extractGrid("a.xlsx", "xlsx")).thenReturn(Optional.of(grid));

        ResumeParseService.DocumentParse result = service.parseDocument("a.xlsx", "XLSX").orElseThrow();

        assertThat(result.extractedText()).contains("テスト 三郎");
        assertThat(result.parsed().getEngineer().getFullName()).isEqualTo("テスト 三郎");
        assertThat(result.parsed().getSkills()).extracting(ParsedResumeDto.SkillPart::getName).containsExactly("Java");
        assertThat(service.providerLabel()).isEqualTo("local-rule");
    }

    @Test
    void 表を持たない形式と格子を作れないファイルはテキスト解析に戻す() {
        assertThat(service.parseDocument("a.txt", "txt")).isEmpty();
        verify(gridExtractor, never()).extractGrid("a.txt", "txt");
        // 読めない docx も格子が返らないのでテキスト解析に戻る
        when(gridExtractor.extractGrid("a.docx", "docx")).thenReturn(Optional.empty());
        assertThat(service.parseDocument("a.docx", "docx")).isEmpty();
        when(gridExtractor.extractGrid("b.xls", "xls")).thenReturn(Optional.empty());
        assertThat(service.parseDocument("b.xls", "xls")).isEmpty();
        // 罫線の無い PDF は格子が返らないのでテキスト解析に戻る
        when(gridExtractor.extractGrid("c.pdf", "pdf")).thenReturn(Optional.empty());
        assertThat(service.parseDocument("c.pdf", "pdf")).isEmpty();
    }

    @Test
    void 罫線のあるPDFは格子から解析する() {
        WorkbookGrid grid = TextGridBuilder.build("氏名\tテスト 四郎\nPython\t○");
        when(gridExtractor.extractGrid("d.pdf", "pdf")).thenReturn(Optional.of(grid));

        ResumeParseService.DocumentParse result = service.parseDocument("d.pdf", "PDF").orElseThrow();

        assertThat(result.parsed().getEngineer().getFullName()).isEqualTo("テスト 四郎");
        assertThat(result.parsed().getSkills()).extracting(ParsedResumeDto.SkillPart::getName).containsExactly("Python");
    }

    @Test
    void Wordは段落と表の格子から解析する() {
        WorkbookGrid grid = TextGridBuilder.build("氏名\tテスト 五郎\nGo\t◎");
        when(gridExtractor.extractGrid("e.docx", "docx")).thenReturn(Optional.of(grid));

        ResumeParseService.DocumentParse result = service.parseDocument("e.docx", "docx").orElseThrow();

        assertThat(result.parsed().getEngineer().getFullName()).isEqualTo("テスト 五郎");
        assertThat(result.parsed().getSkills()).extracting(ParsedResumeDto.SkillPart::getName).containsExactly("Go");
    }

    @Test
    void テキストの解析は氏名が無くても仮の名前を入れない() {
        ParsedResumeDto dto = service.parse("Java 5年 の経験");
        assertThat(dto.getEngineer().getFullName()).isNull();
        assertThat(dto.getWarnings()).anyMatch(w -> w.contains("氏名を読み取れませんでした"));

        ParsedResumeDto empty = service.parse("  ");
        assertThat(empty.getWarnings()).containsExactly("テキストが空のため解析できませんでした");
    }

    /** #1185: 氏名セル内の括弧ふりがなを分け、スキルが空なら警告する。 */
    @Test
    void 氏名の括弧ふりがなを分けてスキル空を警告する() {
        ParsedResumeDto dto = service.parse(
                "氏名\t見本 花江（ミホン ハナエ）\n性別\t女性\n生年月日\t1996-11-03\n経験年数\t5年\n希望単価\t650,000円");

        assertThat(dto.getEngineer().getFullName()).isEqualTo("見本 花江");
        assertThat(dto.getEngineer().getFullNameKana()).isEqualTo("ミホン ハナエ");
        assertThat(dto.getSkills()).isEmpty();
        assertThat(dto.getWarnings()).anyMatch(w -> w.contains("スキルを読み取れませんでした"));
    }

    @Test
    void 格子解析が実行時例外になってもテキスト解析に戻して警告する() {
        WorkbookGrid grid = TextGridBuilder.build("氏名\tテスト 六郎\nJava\t◎");
        when(gridExtractor.extractGrid("f.xlsx", "xlsx")).thenReturn(Optional.of(grid));
        ResumeGridParser failing = mock(ResumeGridParser.class);
        SkillVocabularyProvider vocabulary = mock(SkillVocabularyProvider.class);
        when(vocabulary.current()).thenReturn(SkillNameNormalizer.defaultInstance());
        // 格子の解析だけが落ち、テキスト（行と列に分け直した格子）の解析は通る
        ResumeGridParser real = new ResumeGridParser(new StationDictionary());
        when(failing.parse(org.mockito.ArgumentMatchers.eq(grid), org.mockito.ArgumentMatchers.any()))
                .thenThrow(new IllegalStateException("格子解析の不具合"));
        when(failing.parse(org.mockito.ArgumentMatchers.argThat(g -> g != grid),
                org.mockito.ArgumentMatchers.any()))
                .thenAnswer(invocation -> real.parse(invocation.getArgument(0), invocation.getArgument(1)));
        RuleBasedResumeParseServiceImpl fallbackService =
                new RuleBasedResumeParseServiceImpl(gridExtractor, failing, vocabulary);

        ResumeParseService.DocumentParse result = fallbackService.parseDocument("f.xlsx", "xlsx").orElseThrow();

        assertThat(result.parsed().getEngineer().getFullName()).isEqualTo("テスト 六郎");
        assertThat(result.parsed().getWarnings())
                .anyMatch(w -> w.contains("表の構造からの解析に失敗したため、テキストから読み取りました"));
    }
}
