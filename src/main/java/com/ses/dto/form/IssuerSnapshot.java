package com.ses.dto.form;

import java.util.ArrayList;
import java.util.List;

/**
 * 発行時点の発行者情報snapshot（#823）。
 * 帳票ヘッダの issuer_snapshot_json にJSONで固定し、再発行時は当時の値を使う。
 * 振込先は顧客上書き適用後の値を入れる（bank_account_snapshot_json も同じ形）。
 *
 * @param bankInfoLegacy 旧 company.bank-info の自由文。口座項目が無い場合だけ振込先として使う
 * @param defaultRemarks 帳票種別に対応する既定備考（解決済みの1件）
 */
public record IssuerSnapshot(
        Long legalEntityId,
        String legalName,
        String postalCode,
        String addressLine1,
        String addressLine2,
        String phone,
        String fax,
        String representativeTitle,
        String representativeName,
        String registrationNumber,
        String bankName,
        String branchName,
        String accountType,
        String accountNumber,
        String accountHolderKana,
        String bankInfoLegacy,
        Long logoDocumentId,
        Long sealDocumentId,
        String defaultRemarks,
        String staffName,
        Integer logoVersionNo,
        Integer sealVersionNo) {

    /** 版番号を持たない旧snapshot・legacy解決用（画像は最新版で描く）。 */
    public IssuerSnapshot(Long legalEntityId, String legalName, String postalCode,
                          String addressLine1, String addressLine2, String phone, String fax,
                          String representativeTitle, String representativeName,
                          String registrationNumber, String bankName, String branchName,
                          String accountType, String accountNumber, String accountHolderKana,
                          String bankInfoLegacy, Long logoDocumentId, Long sealDocumentId,
                          String defaultRemarks, String staffName) {
        this(legalEntityId, legalName, postalCode, addressLine1, addressLine2, phone, fax,
                representativeTitle, representativeName, registrationNumber, bankName, branchName,
                accountType, accountNumber, accountHolderKana, bankInfoLegacy, logoDocumentId,
                sealDocumentId, defaultRemarks, staffName, null, null);
    }

    /** 担当者名だけを差し替えた複製（発行時snapshotの担当者名を使う再発行用。#858項目5）。 */
    public IssuerSnapshot withStaffName(String staffName) {
        return new IssuerSnapshot(legalEntityId, legalName, postalCode, addressLine1, addressLine2,
                phone, fax, representativeTitle, representativeName, registrationNumber,
                bankName, branchName, accountType, accountNumber, accountHolderKana,
                bankInfoLegacy, logoDocumentId, sealDocumentId, defaultRemarks, staffName,
                logoVersionNo, sealVersionNo);
    }

    /** 振込先1行。口座項目があれば組み立て、無ければ旧自由文を返す（どちらも無ければ空文字）。 */
    public String bankLine() {
        List<String> parts = new ArrayList<>();
        for (String value : new String[]{bankName, branchName, accountType, accountNumber, accountHolderKana}) {
            if (value != null && !value.isBlank()) {
                parts.add(value.trim());
            }
        }
        if (!parts.isEmpty()) {
            return String.join(" ", parts);
        }
        return bankInfoLegacy == null ? "" : bankInfoLegacy.trim();
    }

    /** 住所1行（住所1・2を空白で連結。郵便番号は含まない）。 */
    public String addressLine() {
        List<String> parts = new ArrayList<>();
        for (String value : new String[]{addressLine1, addressLine2}) {
            if (value != null && !value.isBlank()) {
                parts.add(value.trim());
            }
        }
        return String.join(" ", parts);
    }
}
