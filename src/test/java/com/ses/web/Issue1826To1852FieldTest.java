package com.ses.web;

import com.ses.common.exception.BusinessException;
import com.ses.dto.ai.MatchScore;
import com.ses.service.ai.MatchScoreCalculator;
import com.ses.service.expense.ExpenseRequestRules;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** #1826〜#1852: 実機テストの不具合のうち、DBを使わない部分。 */
class Issue1826To1852FieldTest {

    private static final Path RESOURCES = Paths.get("src/main/resources");
    private static final Pattern DATALIST = Pattern.compile("<datalist[\\s>]|\\slist=\"[^\"]+\"");
    private static final Pattern COMMENT = Pattern.compile("(?s)/\\*.*?\\*/|<!--.*?-->|(?m)^\\s*//.*$");

    /** #1827: 環境で見え方が変わるブラウザー標準の候補は使わず、data-suggest / SES.autocomplete に揃える。 */
    @Test
    void 画面はdatalistを使わない() throws Exception {
        try (Stream<Path> files = Stream.concat(Files.walk(RESOURCES.resolve("templates")),
                Files.walk(RESOURCES.resolve("static/js")))) {
            List<String> found = files.filter(p -> p.toString().endsWith(".html") || p.toString().endsWith(".js"))
                    .filter(p -> {
                        try {
                            String text = Files.readString(p, StandardCharsets.UTF_8);
                            return DATALIST.matcher(COMMENT.matcher(text).replaceAll("")).find();
                        } catch (java.io.IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    }).map(Path::toString).toList();
            assertThat(found).isEmpty();
        }
    }

    /** #1842: 小数は黙って丸めず断る。 */
    @Test
    void 経費の小数は受け付けない() {
        assertThatCode(() -> ExpenseRequestRules.validateAmount(new BigDecimal("1000.00"))).doesNotThrowAnyException();
        assertThatThrownBy(() -> ExpenseRequestRules.validateAmount(new BigDecimal("1000.5")))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("error.expense.amountInteger"));
    }

    /** #1849: 内訳の合計は総合点と一致する。 */
    @Test
    void マッチングの内訳は総合点と合う() {
        MatchScore score = MatchScoreCalculator.calculate(Set.of(1L, 2L), Set.of(3L), Set.of(1L),
                null, new BigDecimal("600000"), new BigDecimal("700000"), null, null);
        assertThat(score.getMustScore()).isEqualTo(25);
        assertThat(score.getNiceScore()).isZero();
        assertThat(score.getMustScore() + score.getNiceScore() + score.getPriceScore() + score.getDateScore())
                .isEqualTo(score.getTotalScore());
    }

    @Test
    void 画面部品() throws Exception {
        runNode("issue1826-1852-field-test.js");
    }

    /** #1827: 番号・コードの欄を名称でも探せること、複数入力の欄は末尾だけを置き換えること。 */
    @Test
    void 候補の照合() throws Exception {
        runNode("issue1827-autocomplete-label-test.js");
    }

    private static void runNode(String script) throws Exception {
        boolean node = nodeAvailable();
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertThat(node).as("CI環境では Node.js が必須").isTrue();
        }
        assumeTrue(node, "Node.js が利用できないためskipします");
        Process p = new ProcessBuilder("node", "src/test/resources/js/" + script)
                .redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(p.waitFor()).as(out).isZero();
    }

    private static boolean nodeAvailable() {
        try {
            return new ProcessBuilder("node", "--version").redirectErrorStream(true).start().waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
