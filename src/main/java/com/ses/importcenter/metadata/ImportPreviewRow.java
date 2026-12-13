package com.ses.importcenter.metadata;

import java.util.List;
import java.util.Map;

/**
 * preview 1行。行番号・行参照・判定・却下理由（項目付き）に加え、{@link ImportPreviewMasker}でマスクした値だけを返す。
 * 原文の個人情報（担当者名・連絡先・住所・備考）はマスク前の値を返さない。
 *
 * <p>{@code sourceRowHash} は保存済みsource行hash（鍵の無いSHA-256）ではなく、鍵付きHMACの行参照
 * （{@link ImportSourceRowReference}）である。同じjobのerror exportの値と一致し、平文から計算し直すことはできない。
 * {@code findings} は理由codeと対象項目（#391。画面は表示名へ写す）。{@code findingCodes} は互換のため残す。
 */
public record ImportPreviewRow(long sourceRowNumber, String sourceRowHash, String disposition,
                               List<String> findingCodes, Map<String, String> fields,
                               List<Finding> findings) {
    public ImportPreviewRow {
        findingCodes = findingCodes == null ? List.of() : List.copyOf(findingCodes);
        fields = fields == null ? Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(fields));
        findings = findings == null ? List.of() : List.copyOf(findings);
    }

    public ImportPreviewRow(long sourceRowNumber, String sourceRowHash, String disposition,
                            List<String> findingCodes, Map<String, String> fields) {
        this(sourceRowNumber, sourceRowHash, disposition, findingCodes, fields,
                findingCodes == null ? List.of()
                        : findingCodes.stream().map(code -> new Finding(code, null)).toList());
    }

    /** 却下理由1件。{@code field} は対象項目のcanonical名（特定できない場合はnull）。 */
    public record Finding(String code, String field) { }
}
