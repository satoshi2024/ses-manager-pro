package com.ses.service.gl.etax;

import java.util.Map;

import static java.util.Map.entry;

/**
 * 初期の科目に入れておく、国税庁の勘定科目コードと、勘定科目内訳明細書の対象（AC-13/AC-14 #1577 #1578）。
 *
 * <p>「仮払消費税等」「一括償却資産」、売上原価の中の「外注費」「労務費」は、2019年版のコード表に当たる科目が無いため、
 * 見出しのコードに枝番を付ける。現金と普通預金は、どちらも「現金及び預金」の下に枝番で置く。</p>
 */
public final class GlEtaxDefaults {

    /** 科目コード → 国税庁の勘定科目コード */
    public static final Map<String, String> ACCOUNT_CODES = Map.<String, String>ofEntries(
            entry("1110", "10A100020-1"), entry("1120", "10A100020-2"), entry("1130", "10A100090"),
            entry("1135", "10A100550"), entry("1140", "10A100540"), entry("1150", "10A100840"),
            entry("1160", "10A100850"), entry("1170", "10A100010-1"), entry("1180", "10A100690"),
            entry("1210", "10A210410"), entry("1219", "10A210420"), entry("1220", "10A210010-1"),
            entry("1230", "10A220110"), entry("1240", "10A230650"),
            entry("1310", "10A300020"), entry("1320", "10A300030"),
            entry("2110", "10B100040"), entry("2120", "10B100630"), entry("2130", "10B100160"),
            entry("2140", "10B100640"), entry("2150", "10B100660"), entry("2160", "10B100690"),
            entry("2170", "10B100880"), entry("2180", "10B100890"), entry("2190", "10B100790"),
            entry("2210", "10B200080"),
            entry("3110", "10C110010"), entry("3120", "10C120020"), entry("3130", "10C130370"),
            entry("4110", "10D100030"), entry("4210", "10D200020"), entry("4220", "10D200720"),
            entry("5110", Hot010Builder.OUTSOURCING_COST_CODE), entry("5120", "10E100020-2"),
            entry("6110", "10E200090"), entry("6120", "10E200370"), entry("6130", "10E200540"),
            entry("6140", "10E200140"), entry("6150", "10E201230"), entry("6160", "10E200180"),
            entry("6170", "10E200200"), entry("6180", "10E200690"), entry("6190", "10E200600"),
            entry("6200", "10E200720"), entry("6210", "10E201130"), entry("6220", "10E200630"),
            entry("6230", "10E200240"), entry("6240", "10E200210"), entry("6250", "10E200220"),
            entry("7110", "10E300020"), entry("7120", "10E300700"), entry("7130", "10E300710"),
            entry("7140", "10E300890"), entry("7210", "10D300080"), entry("7310", "10E400110"),
            entry("7320", "10E400080"), entry("8110", "10F100070"));

    /** 科目コード → 勘定科目内訳明細書の対象 */
    public static final Map<String, String> DETAIL_TYPES = Map.<String, String>ofEntries(
            entry("1120", "HOI010"), entry("1130", "HOI030"), entry("1160", "HOI040-1"),
            entry("2110", "HOI090-1"), entry("2120", "HOI090-1"), entry("2130", "HOI090-1"),
            entry("2160", "HOI100-1"), entry("2170", "HOI100-1"),
            entry("2190", "HOI110"), entry("2210", "HOI110"),
            entry("6110", "HOI141-1"), entry("6120", "HOI141-2"), entry("5120", "HOI141-3"),
            entry("6200", "HOI150-1"), entry("4220", "HOI160-1"), entry("7210", "HOI160-1"),
            entry("7140", "HOI160-2"), entry("7310", "HOI160-2"), entry("7320", "HOI160-2"));

    private GlEtaxDefaults() {
    }
}
