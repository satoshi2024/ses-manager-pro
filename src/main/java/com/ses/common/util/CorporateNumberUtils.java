package com.ses.common.util;

/** 法人番号（13桁）の検査用数字の確認。先頭1桁が検査用数字、残り12桁が基礎番号。 */
public final class CorporateNumberUtils {

    private CorporateNumberUtils() {
    }

    /** 13桁の数字で、検査用数字が合っていれば true。 */
    public static boolean isValid(String number) {
        if (number == null || !number.matches("[0-9]{13}")) {
            return false;
        }
        int sum = 0;
        for (int n = 1; n <= 12; n++) {
            int digit = number.charAt(13 - n) - '0';
            sum += digit * (n % 2 == 1 ? 1 : 2);
        }
        return number.charAt(0) - '0' == 9 - sum % 9;
    }
}
