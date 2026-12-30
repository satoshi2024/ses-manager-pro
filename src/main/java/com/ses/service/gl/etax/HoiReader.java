package com.ses.service.gl.etax;

import com.ses.entity.gl.EtaxFormColumn;
import com.ses.service.gl.etax.EtaxIssue.Code;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 出来た勘定科目内訳明細書のCSVを読み直し、レイアウトの決まりと、明細の合計に合うかを確かめる。 */
public final class HoiReader {

    private HoiReader() {
    }

    /**
     * @param expected 比べる合計（明細の額の列の合計。区分をまたぐ）。比べない様式は null
     */
    public static List<EtaxIssue> verify(byte[] file, HoiForm form, BigDecimal expected) {
        List<EtaxIssue> issues = new ArrayList<>();
        String text;
        try {
            text = EtaxText.CSV_CHARSET.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(file)).toString();
        } catch (CharacterCodingException e) {
            return List.of(EtaxIssue.of(Code.DETAIL_FILE_ROW, form.code(), 0));
        }
        Map<String, Map<Integer, BigDecimal>> sums = new HashMap<>();
        Map<String, Boolean> closed = new HashMap<>();
        BigDecimal total = BigDecimal.ZERO;
        int previous = -1;
        int no = 0;
        for (String line : text.split("\r\n")) {
            no++;
            String[] v = line.split(",", -1);
            HoiForm.Section s = form.section(v[0]);
            boolean totalRow = v.length > 1 && "1".equals(v[1]);
            int order = form.sections().indexOf(s);
            if (s == null || v.length != s.columns().size() || order < previous || closed.containsKey(s.code())
                    || !(totalRow ? s.hasTotalRow() : "0".equals(v[1])) || !EtaxText.unusable(line).isEmpty()) {
                issues.add(EtaxIssue.of(Code.DETAIL_FILE_ROW, form.code(), no));
                continue;
            }
            previous = order;
            boolean ok = true;
            Map<Integer, BigDecimal> sum = sums.computeIfAbsent(s.code(), k -> new HashMap<>());
            for (int i = 2; i < v.length; i++) {
                EtaxFormColumn c = s.columns().get(i);
                if (v[i].isEmpty()) {
                    // 合計の行の額は、明細に1つでも額があれば要る
                    ok &= !(totalRow && c.inTotalRow() && sum.containsKey(i));
                    continue;
                }
                ok &= EtaxText.length(v[i]) <= c.getMaxLength() && HoiValues.shape(c, v[i])
                        && (!"ZENKAKU".equals(c.getDataType()) || v[i].equals(EtaxText.fullWidth(v[i])))
                        && !(totalRow && !c.inTotalRow());
                if ("AMOUNT".equals(c.getDataType()) && HoiValues.shape(c, v[i])) {
                    BigDecimal value = new BigDecimal(v[i]);
                    if (totalRow) {
                        ok &= value.compareTo(sum.getOrDefault(i, BigDecimal.ZERO)) == 0;
                    } else {
                        sum.merge(i, value, BigDecimal::add);
                    }
                }
            }
            int reg = s.index(HoiRules.REG_NO);
            int corp = s.index(HoiRules.CORP_NO);
            ok &= reg < 0 || corp < 0 || v[reg].isEmpty() || v[corp].isEmpty();
            if (!ok) {
                issues.add(EtaxIssue.of(Code.DETAIL_FILE_ROW, form.code(), no));
            }
            if (totalRow) {
                closed.put(s.code(), true);
            }
        }
        for (HoiForm.Section s : form.sections()) {
            HoiRules.SectionRule rule = HoiRules.of(form.code(), s.code());
            if (sums.containsKey(s.code()) && s.hasTotalRow() && !closed.containsKey(s.code())) {
                issues.add(EtaxIssue.of(Code.DETAIL_FILE_ROW, form.code(), no));
            }
            if (!rule.unchecked() || s.index(HoiRules.OFFICER_PAY) >= 0) {
                total = total.add(sums.getOrDefault(s.code(), Map.of())
                        .getOrDefault(s.index(rule.amount()), BigDecimal.ZERO));
            }
        }
        if (expected != null && total.compareTo(expected) != 0) {
            issues.add(EtaxIssue.of(Code.DETAIL_TOTAL_MISMATCH, form.code(), total.toPlainString(),
                    expected.toPlainString()));
        }
        return issues;
    }
}
