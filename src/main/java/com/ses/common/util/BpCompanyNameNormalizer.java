package com.ses.common.util;

import java.text.Normalizer;
import java.util.Locale;

/**
 * BP会社名の正規化（重複候補判定・仮BP冪等生成で共有する）。
 * NFKC・大文字化し、法人格表記と空白のゆらぎを除く。
 */
public final class BpCompanyNameNormalizer {

    private BpCompanyNameNormalizer() {
    }

    public static String normalize(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return "";
        }
        String normalized = Normalizer.normalize(rawName, Normalizer.Form.NFKC);
        normalized = normalized.toUpperCase(Locale.ROOT);
        normalized = normalized.replaceAll("株式会社|\\(株\\)|（株）", "")
                .replaceAll("合同会社|\\(同\\)|（同）", "")
                .replaceAll("有限会社|\\(有\\)|（有）", "")
                .replaceAll("\\s+", "");
        return normalized;
    }
}
