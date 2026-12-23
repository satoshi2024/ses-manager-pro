package com.ses.service.compliance;

import com.ses.entity.DispatchOffice;

import java.util.List;
import java.util.Objects;

/**
 * 契約に使える派遣元事業所の判定（#1020）。
 * 契約と違う法人の事業所名・許可番号が帳票へ出ないよう、選択肢・保存時の検査・既定の補完・
 * 印字のすべてがここの規則を使う。
 */
public final class DispatchOfficeSelector {

    private DispatchOfficeSelector() {
    }

    /** 契約の法人と同じか、法人が未設定の事業所だけを使える。 */
    public static boolean isUsable(DispatchOffice office, Long contractLegalEntityId) {
        return office.getLegalEntityId() == null
                || office.getLegalEntityId().equals(contractLegalEntityId);
    }

    /**
     * 事業所が未選択の契約に使う1件を決める。順に、契約と同じ法人の既定、使える事業所が1件だけならその1件、
     * 同じ法人の事業所が無い時の法人未設定の既定。決まらなければnull（推測で選ばない）。
     *
     * @param active 有効（ACTIVE）な事業所
     */
    public static DispatchOffice defaultOf(List<DispatchOffice> active, Long contractLegalEntityId) {
        List<DispatchOffice> usable = active.stream()
                .filter(office -> isUsable(office, contractLegalEntityId)).toList();
        List<DispatchOffice> sameEntity = usable.stream()
                .filter(office -> Objects.equals(office.getLegalEntityId(), contractLegalEntityId)).toList();
        DispatchOffice sameEntityDefault = firstDefault(sameEntity);
        if (sameEntityDefault != null) {
            return sameEntityDefault;
        }
        if (usable.size() == 1) {
            return usable.get(0);
        }
        return sameEntity.isEmpty() ? firstDefault(usable) : null;
    }

    private static DispatchOffice firstDefault(List<DispatchOffice> offices) {
        return offices.stream()
                .filter(office -> Integer.valueOf(1).equals(office.getDefaultFlag()))
                .findFirst().orElse(null);
    }
}
