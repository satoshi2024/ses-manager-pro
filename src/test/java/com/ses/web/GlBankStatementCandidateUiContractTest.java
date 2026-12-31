package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 銀行明細の対応づけ候補の画面契約（#1663）。
 * 同BP・同額の候補を対象月・要員・案件・日付で区別でき、
 * 金額不一致の候補は分けて畳んで出すことを固定する。
 */
class GlBankStatementCandidateUiContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 候補に対象月と要員と案件と日付とIDを出す() throws IOException {
        String js = read("static/js/modules/gl-bank-statements.js");
        assertThat(js).contains(
                "c.targetMonth",
                "c.personName",
                "c.projectName",
                "c.date",
                "gl.bank.candidateTargetMonth",
                "gl.bank.candidatePaidDate",
                "candidateDetail(c)");
    }

    @Test
    void 金額不一致候補は分けて畳み金額一致を先に出す() throws IOException {
        String js = read("static/js/modules/gl-bank-statements.js");
        assertThat(js).contains(
                "isAmountMismatch",
                "gl.bank.amountMatch",
                "gl.bank.amountMismatch",
                "gl.bank.amountMismatchCandidates",
                "gl.bank.candidatesTruncated",
                "candidatesTruncated",
                "<details");
    }
}
