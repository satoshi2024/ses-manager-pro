package com.ses.service.resume.parse;

import com.ses.config.UploadProperties;
import com.ses.dto.resume.ParsedResumeDto;
import com.ses.service.ai.ResumeParseService;
import com.ses.service.ai.impl.RuleBasedResumeParseServiceImpl;
import com.ses.service.impl.DocumentTextExtractorImpl;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 合成スキルシートの採点用（tools/resume-synthetic/run.sh から使う）。
 * -Dsynth.dir を付けたときは、取込と同じ振り分けで dir のファイルを読み、読み取り結果を -Dsynth.out の JSON に書く。
 * 付けないとき（CI）は、合成テキスト 1 件を実際に解析して結果を確かめる（何もせず通過にしない）。
 */
class SyntheticResumeScoreTest {
    @Test
    void run() throws Exception {
        String dir = System.getProperty("synth.dir");
        if (dir == null) {
            ResumeGridParser parser = new ResumeGridParser(new StationDictionary());
            parser.setClock(Clock.fixed(LocalDate.of(2026, 12, 1).atStartOfDay(ZoneId.of("Asia/Tokyo")).toInstant(), ZoneId.of("Asia/Tokyo")));
            ParsedResumeDto dto = parser.parse(
                    TextGridBuilder.build("氏名\t架空 太郎\n経験年数\t10年\n稼働可能日\t即日\n"),
                    SkillNameNormalizer.defaultInstance());
            org.assertj.core.api.Assertions.assertThat(dto.getEngineer().getFullName()).isEqualTo("架空 太郎");
            org.assertj.core.api.Assertions.assertThat(dto.getEngineer().getExperienceYears()).isEqualTo(10);
            org.assertj.core.api.Assertions.assertThat(dto.getEngineer().getAvailableDate())
                    .isEqualTo(LocalDate.of(2026, 12, 1));
            return;
        }
        Path base = Files.createTempDirectory("synth");
        UploadProperties upload = mock(UploadProperties.class);
        when(upload.getBasePath()).thenReturn(base.toString());
        DocumentTextExtractorImpl extractor = new DocumentTextExtractorImpl(upload);
        SkillVocabularyProvider vocabulary = mock(SkillVocabularyProvider.class);
        when(vocabulary.current()).thenReturn(SkillNameNormalizer.defaultInstance());
        ResumeGridParser parser = new ResumeGridParser(new StationDictionary());
        parser.setClock(Clock.fixed(LocalDate.of(2026, 12, 1).atStartOfDay(ZoneId.of("Asia/Tokyo")).toInstant(), ZoneId.of("Asia/Tokyo")));
        RuleBasedResumeParseServiceImpl service = new RuleBasedResumeParseServiceImpl(extractor, parser, vocabulary);
        List<Object> out = new ArrayList<>();
        try (var files = Files.list(Path.of(dir))) {
            for (Path p : files.sorted().toList()) {
                String fn = p.getFileName().toString();
                if (!fn.matches(".*\\.(xlsx|xls|docx|pdf)$")) continue;
                String ext = fn.substring(fn.lastIndexOf('.') + 1);
                String stored = UUID.randomUUID() + "." + ext;
                Files.copy(p, base.resolve(stored));
                Optional<ResumeParseService.DocumentParse> s = service.parseDocument(stored, ext);
                ParsedResumeDto dto;
                boolean structured = s.isPresent();
                if (structured) dto = s.get().parsed();
                else dto = service.parse(extractor.extract(stored, ext));
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("file", fn); m.put("structured", structured); m.put("dto", dto);
                out.add(m);
            }
        }
        var om = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules()
                .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        om.writerWithDefaultPrettyPrinter().writeValue(Path.of(System.getProperty("synth.out")).toFile(), out);
    }
}
