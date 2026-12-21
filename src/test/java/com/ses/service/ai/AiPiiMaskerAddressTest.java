package com.ses.service.ai;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * #880 AIチャット自由入力の住所伏せ字と、既存3種（mail・電話・郵便番号）の漏れ補強。
 * 都道府県名だけ・市区町村名だけ・一般語は伏せないことも固定する。
 */
class AiPiiMaskerAddressTest {

    @Test
    void 都道府県市区町村番地の住所を伏せる() {
        // issueの再現入力（連絡先3種＋住所）。
        String masked = AiPiiMasker.maskContacts(
                "選択した要員を提案するメールを書いて。連絡先は taro@example.com / 100-0001 / "
                        + "03-0000-0000 東京都千代田区1-1。");
        assertFalse(masked.contains("千代田"), masked);
        assertFalse(masked.contains("taro@example.com"), masked);
        assertFalse(masked.contains("100-0001"), masked);
        assertFalse(masked.contains("03-0000-0000"), masked);

        assertEquals("[MASKED]へ送る",
                AiPiiMasker.maskContacts("東京都千代田区丸の内1-1-1へ送る"));
        assertEquals("[MASKED]",
                AiPiiMasker.maskContacts("大阪府大阪市北区梅田2丁目3番4号"));
        assertEquals("[MASKED]",
                AiPiiMasker.maskContacts("神奈川県横浜市西区みなとみらい2-2-1"));
        assertEquals("[MASKED]",
                AiPiiMasker.maskContacts("北海道札幌市中央区北1条西2丁目"));
        assertEquals("[MASKED]",
                AiPiiMasker.maskContacts("長野県北安曇郡白馬村北城1234-5"));
        // 都道府県が無くても市区町村＋町名＋番地は住所として伏せる。
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("千代田区丸の内1-1-1"));
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("港区赤坂9-7-1"));
        // 全角数字・全角ハイフンもNFKC後に伏せる。
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("東京都千代田区１－１"));
    }

    @Test
    void 都道府県名だけや一般語は伏せない() {
        for (String safe : List.of(
                "東京都の案件は3-5件あります",
                "東京都千代田区の案件は3-5件",
                "新宿区の案件3-5件",
                "株式市場3-5%下落",
                "対象区域3-5",
                "東京都内勤務、月額70-80万円",
                "大阪市内の案件、単価60-70万円",
                "勤務地は東京都、リモート可",
                "2026-09-08開始、稼働率80%",
                "新宿駅から徒歩5分")) {
            assertEquals(safe, AiPiiMasker.maskContacts(safe), "誤検知しない: " + safe);
            assertEquals(List.of(), AiPiiMasker.findUnmaskedPii(safe, Map.of()),
                    "PII検出もしない: " + safe);
        }
    }

    @Test
    void 郵便番号と電話の漏れパターンを補強する() {
        // 〒無しの郵便番号（3桁-4桁）。
        assertEquals("郵便番号は[MASKED]です", AiPiiMasker.maskContacts("郵便番号は100-0001です"));
        // ハイフン無しの携帯番号・国番号付き。
        assertEquals("電話は[MASKED]です", AiPiiMasker.maskContacts("電話は09012345678です"));
        assertEquals("電話は[MASKED]です", AiPiiMasker.maskContacts("電話は+819012345678です"));
    }

    @Test
    void 住所は未maskPIIとして検出される() {
        assertEquals(List.of(AiPiiMasker.PII_ADDRESS),
                AiPiiMasker.findUnmaskedPii("東京都千代田区1-1", Map.of()));
        assertEquals(List.of(AiPiiMasker.PII_POSTAL_CODE),
                AiPiiMasker.findUnmaskedPii("100-0001", Map.of()));
    }
}
