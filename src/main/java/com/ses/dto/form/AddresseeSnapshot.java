package com.ses.dto.form;

/**
 * 発行時点の宛名snapshot（#823 / #824）。
 * 請求書では billing_contact_snapshot_json にJSONで固定する。
 * contactName がある場合は会社名に「御中」を付けず担当者に「様」を付ける（二重敬称にしない）。
 */
public record AddresseeSnapshot(
        String companyName,
        String department,
        String contactName,
        String postalCode,
        String address) {
}
