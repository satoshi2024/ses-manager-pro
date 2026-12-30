package com.ses.service.gl.eltax;

import com.ses.entity.gl.GlFixedAsset;

import java.time.LocalDate;

/**
 * 償却資産申告の対象かどうかの判定（AC-16 #1580、段7）。
 *
 * <p>12月通知の対象判定は、償却資産一覧・CSV（{@link GlEltaxAssetService}）と
 * 同じ判定をそのまま使う（判定を2つ持たない）。</p>
 * <ul>
 *   <li>台帳の上書き {@code eltReportFlag} があれば最優先（1=対象、0=対象外）。
 *       車両（種類5）や一括償却でも、上書きで対象にできる。</li>
 *   <li>上書きが無ければ初期値判定: 無形・繰延・一括償却（LUMP_SUM_3Y）・
 *       費用化（EXPENSE）・車両（種類5）は対象外、少額特例（SME_IMMEDIATE）は
 *       取得価額10万円以上だけ対象、通常償却の有形資産は対象（償却済みも含む）。</li>
 *   <li>いずれも、基準日（申告する年の1月1日）に持っていることが前提
 *       （供用開始日が基準日以前で、処分日が無いか基準日より後）。</li>
 * </ul>
 */
public final class GlDepreciableAssetEligibility {

    private GlDepreciableAssetEligibility() {
    }

    /** 基準日（申告する年の1月1日）時点で償却資産申告の対象か。 */
    public static boolean isReportable(GlFixedAsset asset, LocalDate asOf) {
        if (asset == null || asOf == null) {
            return false;
        }
        return GlEltaxAssetService.heldOn(asset, asOf)
                && GlEltaxAssetService.decision(asset).report();
    }
}
