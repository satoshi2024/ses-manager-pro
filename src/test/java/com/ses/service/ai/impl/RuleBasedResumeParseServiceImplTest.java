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
    void Excel以外と読めないExcelはテキスト解析に戻す() {
        assertThat(service.parseDocument("a.pdf", "pdf")).isEmpty();
        verify(gridExtractor, never()).extractGrid("a.pdf", "pdf");
        when(gridExtractor.extractGrid("b.xls", "xls")).thenReturn(Optional.empty());
        assertThat(service.parseDocument("b.xls", "xls")).isEmpty();
    }

    @Test
    void テキストの解析は氏名が無くても仮の名前を入れない() {
        ParsedResumeDto dto = service.parse("Java 5年 の経験");
        assertThat(dto.getEngineer().getFullName()).isNull();
        assertThat(dto.getWarnings()).anyMatch(w -> w.contains("氏名を読み取れませんでした"));

        ParsedResumeDto empty = service.parse("  ");
        assertThat(empty.getWarnings()).containsExactly("テキストが空のため解析できませんでした");
    }
}
