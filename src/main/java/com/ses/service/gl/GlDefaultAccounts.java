package com.ses.service.gl;

import java.util.List;

/**
 * SES 事業会社向けの初期勘定科目定義（#1566）。
 * 法人ごとの初期設定時に {@code m_gl_account} へ冪等に投入する。
 */
public final class GlDefaultAccounts {

    /** 勘定科目コードの代表定数（自動仕訳・点検・試算表で使用）。 */
    public static final String CODE_CASH = "1110";
    public static final String CODE_BANK = "1120";
    public static final String CODE_AR = "1130";
    public static final String CODE_ACCRUED_REVENUE = "1135";
    public static final String CODE_ADVANCE_PAYMENT = "1160";
    public static final String CODE_INPUT_TAX = "1170";
    public static final String CODE_TAX_REFUND_RECEIVABLE = "1180";
    public static final String CODE_AP = "2110";
    public static final String CODE_ACCOUNTS_PAYABLE_OTHER = "2120";
    public static final String CODE_INCOME_TAX_PAYABLE = "2140";
    public static final String CODE_CONSUMPTION_TAX_PAYABLE = "2150";
    public static final String CODE_SUSPENSE_RECEIPT = "2170";
    public static final String CODE_OUTPUT_TAX = "2180";
    public static final String CODE_RETAINED_EARNINGS = "3130";
    public static final String CODE_SALES = "4110";
    public static final String CODE_MISC_INCOME = "4220";
    public static final String CODE_OUTSOURCING = "5110";
    public static final String CODE_TAXES_AND_DUES = "6240";
    public static final String CODE_DEPRECIATION = "6250";
    public static final String CODE_MISC_LOSS = "7140";
    public static final String CODE_FIXED_ASSET_SALE_GAIN = "7210";
    public static final String CODE_FIXED_ASSET_RETIREMENT_LOSS = "7310";
    public static final String CODE_FIXED_ASSET_SALE_LOSS = "7320";
    public static final String CODE_INCOME_TAX_EXPENSE = "8110";

    private GlDefaultAccounts() {
    }

    public record AccountDef(
            String code,
            String name,
            String nameKana,
            String category,
            String displaySection,
            String normalBalance,
            String subledgerType,
            String defaultTaxCode,
            int sortOrder
    ) {
    }

    public static final List<AccountDef> DEFAULTS = List.of(
            // 流動資産
            new AccountDef("1110", "現金", "ゲンキン", "ASSET", "CURRENT_ASSET", "DEBIT", "NONE", null, 1110),
            new AccountDef("1120", "普通預金", "フツウヨキン", "ASSET", "CURRENT_ASSET", "DEBIT", "BANK_ACCOUNT", null, 1120),
            new AccountDef("1130", "売掛金", "ウリカケキン", "ASSET", "CURRENT_ASSET", "DEBIT", "PARTNER", null, 1130),
            new AccountDef("1135", "未収収益", "ミシュウシュウエキ", "ASSET", "CURRENT_ASSET", "DEBIT", "PARTNER", "OUT_OF_SCOPE", 1135),
            new AccountDef("1140", "前払費用", "マエバライヒヨウ", "ASSET", "CURRENT_ASSET", "DEBIT", "NONE", null, 1140),
            new AccountDef("1150", "立替金", "タテカエキン", "ASSET", "CURRENT_ASSET", "DEBIT", "EMPLOYEE", null, 1150),
            new AccountDef("1160", "仮払金", "カリバライキン", "ASSET", "CURRENT_ASSET", "DEBIT", "EMPLOYEE", null, 1160),
            new AccountDef("1170", "仮払消費税等", "カリバライショウヒゼイトウ", "ASSET", "CURRENT_ASSET", "DEBIT", "NONE", null, 1170),
            new AccountDef("1180", "未収消費税等", "ミシュウショウヒゼイトウ", "ASSET", "CURRENT_ASSET", "DEBIT", "NONE", "OUT_OF_SCOPE", 1180),

            // 固定資産
            new AccountDef("1210", "工具器具備品", "コウグキグビヒン", "ASSET", "FIXED_ASSET", "DEBIT", "FIXED_ASSET", "PUR_10_INV", 1210),
            new AccountDef("1219", "工具器具備品減価償却累計額", "コウグキグビヒンゲンカショウキャクルイケイガク", "ASSET", "FIXED_ASSET", "CREDIT", "FIXED_ASSET", null, 1219),
            new AccountDef("1220", "一括償却資産", "イッカツショウキャクシサン", "ASSET", "FIXED_ASSET", "DEBIT", "FIXED_ASSET", "PUR_10_INV", 1220),
            new AccountDef("1230", "ソフトウェア", "ソフトウェア", "ASSET", "FIXED_ASSET", "DEBIT", "FIXED_ASSET", "PUR_10_INV", 1230),
            new AccountDef("1240", "敷金", "シキキン", "ASSET", "FIXED_ASSET", "DEBIT", "PARTNER", "OUT_OF_SCOPE", 1240),

            // 繰延資産
            new AccountDef("1310", "創立費", "ソウリツヒ", "ASSET", "DEFERRED_ASSET", "DEBIT", "FIXED_ASSET", "OUT_OF_SCOPE", 1310),
            new AccountDef("1320", "開業費", "カイギョウヒ", "ASSET", "DEFERRED_ASSET", "DEBIT", "FIXED_ASSET", "OUT_OF_SCOPE", 1320),

            // 流動負債
            new AccountDef("2110", "買掛金", "カイカケキン", "LIABILITY", "CURRENT_LIABILITY", "CREDIT", "PARTNER", null, 2110),
            new AccountDef("2120", "未払金", "ミバライキン", "LIABILITY", "CURRENT_LIABILITY", "CREDIT", "PARTNER", null, 2120),
            new AccountDef("2130", "未払費用", "ミバライヒヨウ", "LIABILITY", "CURRENT_LIABILITY", "CREDIT", "NONE", null, 2130),
            new AccountDef("2140", "未払法人税等", "ミバライホウジンゼイトウ", "LIABILITY", "CURRENT_LIABILITY", "CREDIT", "NONE", "OUT_OF_SCOPE", 2140),
            new AccountDef("2150", "未払消費税等", "ミバライショウヒゼイトウ", "LIABILITY", "CURRENT_LIABILITY", "CREDIT", "NONE", "OUT_OF_SCOPE", 2150),
            new AccountDef("2160", "預り金", "アズカリキン", "LIABILITY", "CURRENT_LIABILITY", "CREDIT", "NONE", "OUT_OF_SCOPE", 2160),
            new AccountDef("2170", "仮受金", "カリウケキン", "LIABILITY", "CURRENT_LIABILITY", "CREDIT", "NONE", "OUT_OF_SCOPE", 2170),
            new AccountDef("2180", "仮受消費税等", "カリウケショウヒゼイトウ", "LIABILITY", "CURRENT_LIABILITY", "CREDIT", "NONE", null, 2180),
            new AccountDef("2190", "短期借入金", "タンキカリイレキン", "LIABILITY", "CURRENT_LIABILITY", "CREDIT", "PARTNER", "OUT_OF_SCOPE", 2190),

            // 固定負債
            new AccountDef("2210", "長期借入金", "チョウキカリイレキン", "LIABILITY", "FIXED_LIABILITY", "CREDIT", "PARTNER", "OUT_OF_SCOPE", 2210),

            // 純資産
            new AccountDef("3110", "資本金", "シホンキン", "EQUITY", "EQUITY", "CREDIT", "NONE", "OUT_OF_SCOPE", 3110),
            new AccountDef("3120", "資本準備金", "シホンジュンビキン", "EQUITY", "EQUITY", "CREDIT", "NONE", "OUT_OF_SCOPE", 3120),
            new AccountDef("3130", "繰越利益剰余金", "クリコシリエキジョウヨキン", "EQUITY", "EQUITY", "CREDIT", "NONE", "OUT_OF_SCOPE", 3130),

            // 収益
            new AccountDef("4110", "売上高", "ウリアゲダカ", "REVENUE", "REVENUE", "CREDIT", "PARTNER", "SALE_10", 4110),
            new AccountDef("4210", "受取利息", "ウケトリリソク", "REVENUE", "NON_OPERATING_INCOME", "CREDIT", "NONE", "NON_TAXABLE", 4210),
            new AccountDef("4220", "雑収入", "ザツシュウニュウ", "REVENUE", "NON_OPERATING_INCOME", "CREDIT", "NONE", "OUT_OF_SCOPE", 4220),

            // 売上原価（#1564 初期値: 外注費は売上原価）
            new AccountDef("5110", "外注費", "ガイチュウヒ", "EXPENSE", "COST_OF_SALES", "DEBIT", "PARTNER", "PUR_10_INV", 5110),
            new AccountDef("5120", "労務費", "ロウムヒ", "EXPENSE", "COST_OF_SALES", "DEBIT", "NONE", "OUT_OF_SCOPE", 5120),

            // 販管費
            new AccountDef("6110", "役員報酬", "ヤクインホウシュウ", "EXPENSE", "SGA", "DEBIT", "EMPLOYEE", "OUT_OF_SCOPE", 6110),
            new AccountDef("6120", "給料手当", "キュウリョウテアテ", "EXPENSE", "SGA", "DEBIT", "EMPLOYEE", "OUT_OF_SCOPE", 6120),
            new AccountDef("6130", "法定福利費", "ホウテイフクリヒ", "EXPENSE", "SGA", "DEBIT", "NONE", "OUT_OF_SCOPE", 6130),
            new AccountDef("6140", "福利厚生費", "フクリコウセイヒ", "EXPENSE", "SGA", "DEBIT", "NONE", "PUR_10_INV", 6140),
            new AccountDef("6150", "旅費交通費", "リョヒコウツウヒ", "EXPENSE", "SGA", "DEBIT", "EMPLOYEE", "PUR_10_INV", 6150),
            new AccountDef("6160", "通信費", "ツウシンヒ", "EXPENSE", "SGA", "DEBIT", "NONE", "PUR_10_INV", 6160),
            new AccountDef("6170", "消耗品費", "ショウモウヒンヒ", "EXPENSE", "SGA", "DEBIT", "NONE", "PUR_10_INV", 6170),
            new AccountDef("6180", "支払手数料", "シハライテスウリョウ", "EXPENSE", "SGA", "DEBIT", "NONE", "PUR_10_INV", 6180),
            new AccountDef("6190", "支払報酬", "シハライホウシュウ", "EXPENSE", "SGA", "DEBIT", "PARTNER", "PUR_10_INV", 6190),
            new AccountDef("6200", "地代家賃", "チダイヤチン", "EXPENSE", "SGA", "DEBIT", "PARTNER", "PUR_10_INV", 6200),
            new AccountDef("6210", "会議費", "カイギヒ", "EXPENSE", "SGA", "DEBIT", "NONE", "PUR_FOOD_INV", 6210),
            new AccountDef("6220", "研修費", "ケンシュウヒ", "EXPENSE", "SGA", "DEBIT", "NONE", "PUR_10_INV", 6220),
            new AccountDef("6230", "保険料", "ホケンリョウ", "EXPENSE", "SGA", "DEBIT", "NONE", "NON_TAXABLE", 6230),
            new AccountDef("6240", "租税公課", "ソゼイコウカ", "EXPENSE", "SGA", "DEBIT", "NONE", "OUT_OF_SCOPE", 6240),
            new AccountDef("6250", "減価償却費", "ゲンカショウキャクヒ", "EXPENSE", "SGA", "DEBIT", "FIXED_ASSET", "OUT_OF_SCOPE", 6250),

            // 営業外費用・その他
            new AccountDef("7110", "支払利息", "シハライリソク", "EXPENSE", "NON_OPERATING_EXPENSE", "DEBIT", "NONE", "NON_TAXABLE", 7110),
            new AccountDef("7120", "創立費償却", "ソウリツヒショウキャク", "EXPENSE", "NON_OPERATING_EXPENSE", "DEBIT", "FIXED_ASSET", "OUT_OF_SCOPE", 7120),
            new AccountDef("7130", "開業費償却", "カイギョウヒショウキャク", "EXPENSE", "NON_OPERATING_EXPENSE", "DEBIT", "FIXED_ASSET", "OUT_OF_SCOPE", 7130),
            new AccountDef("7140", "雑損失", "ザツソンシツ", "EXPENSE", "NON_OPERATING_EXPENSE", "DEBIT", "NONE", "OUT_OF_SCOPE", 7140),
            new AccountDef("7210", "固定資産売却益", "コテイシサンバイキャクエキ", "REVENUE", "EXTRAORDINARY_INCOME", "CREDIT", "FIXED_ASSET", "OUT_OF_SCOPE", 7210),
            new AccountDef("7310", "固定資産除却損", "コテイシサンジョキャクソン", "EXPENSE", "EXTRAORDINARY_EXPENSE", "DEBIT", "FIXED_ASSET", "OUT_OF_SCOPE", 7310),
            new AccountDef("7320", "固定資産売却損", "コテイシサンバイキャクソン", "EXPENSE", "EXTRAORDINARY_EXPENSE", "DEBIT", "FIXED_ASSET", "OUT_OF_SCOPE", 7320),
            new AccountDef("8110", "法人税、住民税及び事業税", "ホウジンゼイジュウミンゼイオヨビジギョウゼイ", "EXPENSE", "INCOME_TAX", "DEBIT", "NONE", "OUT_OF_SCOPE", 8110)
    );
}
