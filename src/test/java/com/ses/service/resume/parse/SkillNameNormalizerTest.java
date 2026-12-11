package com.ses.service.resume.parse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SkillNameNormalizerTest {

    private final SkillNameNormalizer normalizer = SkillNameNormalizer.defaultInstance();

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Strtus2|Struts|FUZZY",
            "WebShpere|WebSphere|FUZZY",
            "Jekins|Jenkins|FUZZY",
            "SpringMBoot|Spring Boot|FUZZY",
            "Andriod|Android|FUZZY",
            "Java17|Java|VERSION",
            "VUE|Vue.js|ALIAS",
            "PLSQL|PL/SQL|ALIAS",
            "MｙSQL|MySQL|EXACT",
            "SQLSERVER|SQL Server|EXACT",
            "spring boot|Spring Boot|EXACT"
    })
    void 表記ゆれと綴り誤りを正式名に寄せる(String raw, String expected, SkillNameNormalizer.Kind kind) {
        SkillNameNormalizer.Resolution resolution = normalizer.resolve(raw);
        assertThat(resolution.name()).isEqualTo(expected);
        assertThat(resolution.kind()).isEqualTo(kind);
    }

    @Test
    void 辞書に無い名前は補正しない() {
        SkillNameNormalizer.Resolution resolution = normalizer.resolve("社内独自フレームワーク");
        assertThat(resolution.kind()).isEqualTo(SkillNameNormalizer.Kind.UNKNOWN);
        assertThat(resolution.name()).isEqualTo("社内独自フレームワーク");
        // 短い英字は綴り補正の対象外（C と Go のような取り違えを避ける）
        assertThat(normalizer.resolve("Gp").kind()).isEqualTo(SkillNameNormalizer.Kind.UNKNOWN);
        // 頭文字の違う短い名前は別の技術（Jest は REST ではない）
        assertThat(normalizer.resolve("Jest").kind()).isEqualTo(SkillNameNormalizer.Kind.UNKNOWN);
    }

    @Test
    void マスタの表記と承認済みの別名を優先する() {
        SkillNameNormalizer withMaster = normalizer.withMaster(List.of("SpringBoot", "社内FW"), Map.of("社内フレーム", "社内FW"));
        assertThat(withMaster.resolve("Spring Boot").name()).isEqualTo("SpringBoot");
        assertThat(withMaster.resolve("Springboot3").name()).isEqualTo("SpringBoot");
        assertThat(withMaster.resolve("社内フレーム").name()).isEqualTo("社内FW");
    }

    @Test
    void 本文からスキル名を拾う() {
        assertThat(normalizer.findMentions("JavaとSpring Bootで開発。JavaScriptも少し。"))
                .containsExactly("Java", "Spring Boot", "JavaScript");
    }
}
