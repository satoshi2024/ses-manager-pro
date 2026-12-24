package com.ses.service.cloudsign;

/**
 * CloudSign書類の件名（title）の生成規則（#1182）。
 *
 * <p>相手に届く件名は社内の契約IDではなく「準委任契約書 C-202701-0004」のように
 * 契約形態＋契約番号で分かるものにする。送信確認画面・queue受付・worker再検証の
 * 三者で同じ規則を使うため、ここに一元化する。
 */
public final class CloudSignDocumentTitle {

    private CloudSignDocumentTitle() {
    }

    /** 契約形態（準委任/請負/派遣等）＋契約番号から件名を作る。形態不明時は「契約書 契約番号」。 */
    public static String of(String contractType, String contractNo) {
        String no = contractNo == null ? "" : contractNo.trim();
        String type = contractType == null ? "" : contractType.trim();
        String base;
        if (type.isEmpty()) {
            base = "契約書";
        } else if (type.endsWith("契約書")) {
            base = type;
        } else if (type.endsWith("契約")) {
            base = type + "書";
        } else {
            base = type + "契約書";
        }
        return no.isEmpty() ? base : base + " " + no;
    }

    /** #1182以前の件名（queue済み行のpayload hash再検証でのみ使う）。 */
    public static String legacyOf(Long contractId) {
        return "SES契約書 " + contractId;
    }
}
