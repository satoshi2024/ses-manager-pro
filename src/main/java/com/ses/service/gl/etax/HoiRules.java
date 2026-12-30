package com.ses.service.gl.etax;

import java.math.BigDecimal;
import java.util.List;

/**
 * 勘定科目内訳明細書の、様式ごとの「1行ずつ書く・まとめる」の決まりと、列の役割。
 * 決まりは国税庁の各様式のレイアウトの（注）による（令和6年3月1日以後に終わる事業年度分）。
 */
final class HoiRules {

    enum Rule {
        /** 全部を1行ずつ書く。 */
        ALL,
        /** 50万円以上を1行ずつ。5口に満たないときは多いほうから5口。ほかは一括。 */
        FIFTY_OR_TOP_FIVE,
        /** 50万円以上を1行ずつ。ほかは一括。 */
        FIFTY,
        /** 科目別・相手先別に10万円以上だけを書く。 */
        TEN_ONLY,
        /** 帳簿から行を作らない。人が入れた行だけ。 */
        MANUAL
    }

    /**
     * @param detailType 対象の科目（m_gl_account.detail_statement_type）。帳簿から作らない区分は null
     * @param interest 期中の利息の列（残高が無くても3万円以上なら書く）
     * @param unchecked 決算書の科目の額と比べない区分
     */
    record SectionRule(String form, String section, String detailType, Rule rule, String account, String name,
                       String address, String amount, String memo, String interest, boolean unchecked) {
    }

    static final BigDecimal FIFTY = new BigDecimal("500000");
    static final BigDecimal TEN = new BigDecimal("100000");
    static final BigDecimal INTEREST = new BigDecimal("30000");
    static final int TOP = 5;
    /** 税金の還付金を見分ける語。 */
    static final String REFUND = "還付";

    static final String REG_NO = "登録番号";
    static final String CORP_NO = "法人番号";
    static final String OFFICER_PAY = "役員給与計";
    static final String EMPLOYEE_PART = "左の内訳・使用人職務分";
    static final String BALANCE = "期末現在高";
    static final String PARTNER = "相手先・名称（氏名）";
    static final String PARTNER_ADDRESS = "相手先・所在地（住所）";

    static final List<SectionRule> SECTIONS = List.of(
            new SectionRule("HOI010", "1", "HOI010", Rule.ALL, null, "金融機関名", null, BALANCE, null, null, false),
            new SectionRule("HOI030", "3", "HOI030", Rule.FIFTY_OR_TOP_FIVE, "科目", PARTNER, PARTNER_ADDRESS, BALANCE,
                    null, null, false),
            new SectionRule("HOI040", "4-1", "HOI040-1", Rule.FIFTY, "科目", PARTNER, PARTNER_ADDRESS, BALANCE, "摘要",
                    null, false),
            new SectionRule("HOI040", "4-2", "HOI040-2", Rule.FIFTY, null, "貸付先・名称（氏名）", "貸付先・所在地（住所）",
                    BALANCE, null, "期中の受取利息額", false),
            new SectionRule("HOI090", "9-1", "HOI090-1", Rule.FIFTY_OR_TOP_FIVE, "科目", PARTNER, PARTNER_ADDRESS, BALANCE,
                    "摘要", null, false),
            new SectionRule("HOI090", "9-2", null, Rule.MANUAL, null, null, null, BALANCE, null, null, false),
            new SectionRule("HOI090", "9-3", null, Rule.MANUAL, null, null, null, BALANCE, null, null, false),
            new SectionRule("HOI100", "10-1", "HOI100-1", Rule.FIFTY, "科目", PARTNER, PARTNER_ADDRESS, BALANCE, "摘要",
                    null, false),
            new SectionRule("HOI100", "10-2", null, Rule.MANUAL, null, null, null, BALANCE, null, null, false),
            new SectionRule("HOI110", "11", "HOI110", Rule.FIFTY, null, "借入先・名称（氏名）", "借入先・所在地（住所）",
                    BALANCE, null, "期中の支払利子額", false),
            new SectionRule("HOI141", "14-1", null, Rule.MANUAL, null, "氏名", null, OFFICER_PAY, null, null, true),
            new SectionRule("HOI141", "14-2", null, Rule.MANUAL, null, "氏名", null, OFFICER_PAY, null, null, true),
            new SectionRule("HOI141", "14-3", null, Rule.MANUAL, null, null, null, "計・総額", null, null, true),
            new SectionRule("HOI150", "15-1", "HOI150-1", Rule.ALL, null, "貸主の名称（氏名）", "貸主の所在地（住所）",
                    "支払賃借料", null, null, false),
            new SectionRule("HOI150", "15-2", null, Rule.MANUAL, null, "支払先の名称（氏名）", "支払先の所在地（住所）",
                    "支払金額", null, null, true),
            new SectionRule("HOI150", "15-3", null, Rule.MANUAL, null, "支払先の名称（氏名）", "支払先の所在地（住所）",
                    "使用料等・支払金額", null, null, true),
            new SectionRule("HOI160", "16-1", "HOI160-1", Rule.TEN_ONLY, "科目", PARTNER, PARTNER_ADDRESS, "金額",
                    "取引の内容", null, false),
            new SectionRule("HOI160", "16-2", "HOI160-2", Rule.TEN_ONLY, "科目", PARTNER, PARTNER_ADDRESS, "金額",
                    "取引の内容", null, false));

    private HoiRules() {
    }

    static SectionRule of(String form, String section) {
        return SECTIONS.stream().filter(s -> s.form().equals(form) && s.section().equals(section)).findFirst()
                .orElseThrow(() -> new IllegalStateException("様式の決まりがありません: " + form + " " + section));
    }
}
