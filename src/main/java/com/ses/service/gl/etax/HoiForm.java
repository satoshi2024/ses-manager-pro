package com.ses.service.gl.etax;

import com.ses.entity.gl.EtaxFormColumn;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 勘定科目内訳明細書の1様式（m_etax_form の行をまとめたもの）。 */
public record HoiForm(String code, String version, List<Section> sections) {

    /** 1枚の中の1区分。columns は項番の順で、先頭の2つはフォーマット区分と行区分。 */
    public record Section(String code, String name, List<EtaxFormColumn> columns) {

        /** 項目名の列の位置（0から）。無ければ -1。 */
        public int index(String columnName) {
            for (int i = 0; i < columns.size(); i++) {
                if (columns.get(i).getColumnName().equals(columnName)) {
                    return i;
                }
            }
            return -1;
        }

        public boolean hasTotalRow() {
            return columns.get(0).inTotalRow();
        }
    }

    public String fileName() {
        return code + "_" + version + ".csv";
    }

    public Section section(String sectionCode) {
        return sections.stream().filter(s -> s.code().equals(sectionCode)).findFirst().orElse(null);
    }

    /** 項番の順に並んだ行から、様式ごとにまとめる。 */
    public static Map<String, HoiForm> of(List<EtaxFormColumn> columns) {
        Map<String, Map<String, List<EtaxFormColumn>>> grouped = new LinkedHashMap<>();
        columns.forEach(c -> grouped.computeIfAbsent(c.getFormCode(), k -> new LinkedHashMap<>())
                .computeIfAbsent(c.getSectionCode(), k -> new ArrayList<>()).add(c));
        Map<String, HoiForm> result = new LinkedHashMap<>();
        grouped.forEach((form, sections) -> {
            List<Section> list = new ArrayList<>();
            sections.forEach((code, cs) -> list.add(new Section(code, cs.get(0).getSectionName(), cs)));
            result.put(form, new HoiForm(form, list.get(0).columns().get(0).getFormVersion(), list));
        });
        return result;
    }
}
