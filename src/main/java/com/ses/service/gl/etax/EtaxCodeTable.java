package com.ses.service.gl.etax;

import com.ses.entity.gl.GlEtaxCode;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 1つの版の勘定科目コード表。 */
public final class EtaxCodeTable {

    /** コードと枝番（「10A100010-1」）。 */
    public record Parsed(String base, Integer branch) {
    }

    private static final Pattern CODE = Pattern.compile("(\\d{2}[A-Z]\\d{6}|[A-Z]{2}\\d{4})(?:-([1-9]\\d{0,3}))?");

    private final String version;
    private final Map<String, GlEtaxCode> byKey = new HashMap<>();

    public EtaxCodeTable(String version, Collection<GlEtaxCode> rows) {
        this.version = version;
        rows.forEach(row -> byKey.put(row.getStatementType() + ":" + row.getCode(), row));
    }

    public String version() {
        return version;
    }

    public boolean isEmpty() {
        return byKey.isEmpty();
    }

    public GlEtaxCode find(String statementType, String code) {
        return byKey.get(statementType + ":" + code);
    }

    /** 表に必ずあるコード。無ければ、seedとプログラムが合っていない。 */
    public GlEtaxCode require(String statementType, String code) {
        GlEtaxCode row = find(statementType, code);
        if (row == null) {
            throw new IllegalStateException("勘定科目コード表に無いコードです: " + statementType + " " + code);
        }
        return row;
    }

    /** 形が違うときは null。 */
    public static Parsed parse(String code) {
        Matcher m = CODE.matcher(code == null ? "" : code.trim());
        return m.matches() ? new Parsed(m.group(1), m.group(2) == null ? null : Integer.valueOf(m.group(2))) : null;
    }
}
