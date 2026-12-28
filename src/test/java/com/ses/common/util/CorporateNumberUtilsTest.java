package com.ses.common.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CorporateNumberUtilsTest {

    @Test
    void 検査用数字が合う13桁だけを受け付ける() {
        // 国税庁が公開している法人番号（国税庁）
        assertTrue(CorporateNumberUtils.isValid("7000012050002"));
        assertFalse(CorporateNumberUtils.isValid("7000012050003"));
        assertFalse(CorporateNumberUtils.isValid("1234567890123"));
        assertFalse(CorporateNumberUtils.isValid("123"));
        assertFalse(CorporateNumberUtils.isValid(null));
    }
}
