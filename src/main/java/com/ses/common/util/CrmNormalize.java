package com.ses.common.util;

import java.text.Normalizer;
import java.util.Locale;

/**
 * CRMの重複候補照合キー。Lead / CustomerContact で同一規則を共有する。
 * trim → NFKC → lower → (会社名は空白除去 / 電話は a-z0-9+@. 以外除去 / email は空白のみ除去)。
 * email はローカル部のハイフン等も区別するため記号を除去しない（#538）。
 */
public final class CrmNormalize {

    private CrmNormalize() {
    }

    /** 会社名用キー。空白のみのゆらぎを吸収する。 */
    public static String companyKey(String value) {
        return searchKey(value, true);
    }

    /** phone 用キー。全角英数・記号ゆらぎを吸収する。 */
    public static String contactKey(String value) {
        return searchKey(value, false);
    }

    /**
     * email 用キー。前後空白・全角半角・大文字小文字の違いだけを同一視し、
     * ハイフン等の記号は別アドレスとして区別する。
     */
    public static String emailKey(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String key = Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", "");
        return key.isEmpty() ? null : key;
    }

    public static String searchKey(String value, boolean company) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT);
        String key = company
                ? normalized.replaceAll("\\s+", "")
                : normalized.replaceAll("[^a-z0-9+@.]", "");
        return key.isEmpty() ? null : key;
    }
}
