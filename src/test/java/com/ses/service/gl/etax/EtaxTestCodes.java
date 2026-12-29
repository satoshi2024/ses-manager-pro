package com.ses.service.gl.etax;

import com.ses.entity.gl.GlEtaxCode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** V297 のseedをそのまま読む、試験用のコード表。 */
final class EtaxTestCodes {

    private static final Path SEED = Path.of("src/main/resources/db/migration/V297__gl_etax_code_seed.sql");
    private static final Pattern ROW = Pattern.compile("^\\('([^']*)', '([^']*)', '([^']*)', '([^']*)', '([^']*)', "
            + "(\\d+), (\\d), (\\d), (NULL|'[A-Z]+'), '([^']*)', (\\d+)\\)[,;]$");

    private EtaxTestCodes() {
    }

    static EtaxCodeTable table() {
        return new EtaxCodeTable("2019", rows());
    }

    static List<GlEtaxCode> rows() {
        try {
            List<GlEtaxCode> rows = new ArrayList<>();
            for (String line : Files.readAllLines(SEED)) {
                Matcher m = ROW.matcher(line);
                if (m.matches()) {
                    GlEtaxCode c = new GlEtaxCode();
                    c.setTableVersion(m.group(1));
                    c.setIndustryCode(m.group(2));
                    c.setStatementType(m.group(3));
                    c.setCode(m.group(4));
                    c.setLabel(m.group(5));
                    c.setLevelNo(Integer.valueOf(m.group(6)));
                    c.setTitleFlag(Integer.valueOf(m.group(7)));
                    c.setTotalFlag(Integer.valueOf(m.group(8)));
                    c.setRepeatKind("NULL".equals(m.group(9)) ? null : m.group(9).replace("'", ""));
                    c.setSectionName(m.group(10));
                    c.setSortNo(Integer.valueOf(m.group(11)));
                    rows.add(c);
                } else if (line.startsWith("('")) {
                    throw new IllegalStateException("読めない行です: " + line);
                }
            }
            return rows;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
