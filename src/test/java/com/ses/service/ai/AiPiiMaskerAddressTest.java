package com.ses.service.ai;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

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
    void 空白入りや番号のみや単独数字の住所も伏せる() {
        // 空白入り（半角・全角・ハイフン周りの空白）。
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("東京都 千代田区 丸の内 1-1"));
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("東京都　千代田区　丸の内　1 - 1"));
        assertEquals("[MASKED]へ送る", AiPiiMasker.maskContacts("千代田区 丸の内 1-1へ送る"));
        // 番・号のみ（丁目なし）。
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("千代田区丸の内1番"));
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("千代田区丸の内1号"));
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("大阪府大阪市北区梅田2番3号"));
        // 単独数字の番地。
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("千代田区丸の内1"));
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("港区赤坂9"));
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("東京都千代田区123"));
        // 漢数字の丁目・番・号（混在含む）。
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("千代田区丸の内一丁目"));
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("千代田区丸の内一丁目二番三号"));
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("新宿区西新宿二丁目8番1号"));
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("千代田区丸の内一丁目2番3号"));
        // U+2010ハイフン。
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("東京都千代田区丸の内1\u20101"));
        // 札幌式の条・東西表記（丁目なし・市区町村なし・漢数字含む）。
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("北海道札幌市中央区北1条西2"));
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("札幌市中央区北1条西2"));
        assertEquals("[MASKED]へ送る", AiPiiMasker.maskContacts("北1条西2へ送る"));
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("札幌市中央区北一条西二丁目"));
        assertEquals(List.of(AiPiiMasker.PII_ADDRESS),
                AiPiiMasker.findUnmaskedPii("東京都 千代田区 丸の内 1-1", Map.of()));
        assertEquals(List.of(AiPiiMasker.PII_ADDRESS),
                AiPiiMasker.findUnmaskedPii("北1条西2", Map.of()));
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
                "新宿駅から徒歩5分",
                // 単独数字でも件数・日付・金額は番地とみなさない。
                "千代田区の案件は3件",
                "新宿区の案件3件",
                "大阪市内60万円",
                "千代田区2026年開始",
                "千代田区丸の内2026年開始",
                "千代田区の案件は2026-09-08開始",
                "案件は3件、単価60-70万円",
                "2026年9月8日開始",
                "北1条の案件")) {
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
    void 町名内部のがを含む住所も伏せる() {
        // 霞が関・自由が丘・雑司が谷のように町名内部に「が」を含む住所。
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("東京都千代田区霞が関3-1-1"));
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("目黒区自由が丘1-1"));
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("豊島区雑司が谷1-1"));
        assertEquals(List.of(AiPiiMasker.PII_ADDRESS),
                AiPiiMasker.findUnmaskedPii("東京都千代田区霞が関3-1-1", Map.of()));
        // 助詞の「が」は跨がない（一般文を住所と誤認しない）。
        for (String safe : List.of(
                "千代田区が3-5件の案件",
                "新宿区が人気で1-2月は忙しい",
                "千代田区丸の内が3件あります")) {
            assertEquals(safe, AiPiiMasker.maskContacts(safe), "誤検知しない: " + safe);
            assertEquals(List.of(), AiPiiMasker.findUnmaskedPii(safe, Map.of()),
                    "PII検出もしない: " + safe);
        }
    }

    @Test
    void 郵便番号と住所の連写も残さない() {
        // 住所が郵便番号の後半を飲み込んで「〒100-」を残さない。
        assertEquals("[MASKED][MASKED]",
                AiPiiMasker.maskContacts("〒100-0001東京都千代田区丸の内1-1"));
        assertEquals("[MASKED][MASKED]",
                AiPiiMasker.maskContacts("100-0001千代田区丸の内1-1"));
        // U+2010ハイフンの郵便番号も伏せる（住所・電話とそろえる）。
        assertEquals("郵便番号は[MASKED]です", AiPiiMasker.maskContacts("郵便番号は100\u20100001です"));
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("〒100\u20100001"));
    }

    @Test
    void ハイフン範囲や日付や金額は伏せない() {
        for (String safe : List.of(
                "大阪市3-5件",
                "新宿区1-2月",
                "港区9-17時",
                "大阪市北区60-70万円",
                "中央区2026-09-08",
                "千代田区丸の内2026-09-08",
                "大阪市3-5名",
                "新宿区3-5ヶ月")) {
            assertEquals(safe, AiPiiMasker.maskContacts(safe), "誤検知しない: " + safe);
            assertEquals(List.of(), AiPiiMasker.findUnmaskedPii(safe, Map.of()),
                    "PII検出もしない: " + safe);
        }
        // 番地の後に一般文が続く通常の住所は伏せ続ける。
        assertEquals("[MASKED]の案件は3件",
                AiPiiMasker.maskContacts("千代田区丸の内1-1の案件は3件"));
        assertEquals("[MASKED]へ送る", AiPiiMasker.maskContacts("千代田区丸の内1-1へ送る"));
    }

    @Test
    void 割倍位駅等の数量表現は伏せない() {
        for (String safe : List.of(
                "千代田区3割", "千代田区1-3割", "千代田区2倍", "千代田区2-3倍",
                "千代田区1位", "千代田区3-4位", "千代田区3駅", "千代田区5-6駅",
                "千代田区2路線", "千代田区3棟", "千代田区5戸", "千代田区3個",
                "千代田区50パーセント", "千代田区3拠点", "千代田区3店舗")) {
            assertEquals(safe, AiPiiMasker.maskContacts(safe), "誤検知しない: " + safe);
            assertEquals(List.of(), AiPiiMasker.findUnmaskedPii(safe, Map.of()),
                    "PII検出もしない: " + safe);
        }
        // 住所そのものは伏せ続ける。
        assertEquals("[MASKED]", AiPiiMasker.maskContacts("千代田区丸の内1-1"));
    }

    @Test
    void 空白連続や市区町村文字の繰り返しで遅くならない() {
        // ReDoS回帰: 空白2000個・「市」5000個等が秒単位かからないこと。
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            AiPiiMasker.maskContacts("千代田区" + " ".repeat(2000));
            AiPiiMasker.maskContacts("千代田区" + " ".repeat(2000) + "1");
            AiPiiMasker.maskContacts("市".repeat(5000));
            AiPiiMasker.maskContacts("町".repeat(5000) + "1");
            AiPiiMasker.findUnmaskedPii("千代田区" + " ".repeat(2000), Map.of());
        });
    }

    @Test
    void 住所は未maskPIIとして検出される() {
        assertEquals(List.of(AiPiiMasker.PII_ADDRESS),
                AiPiiMasker.findUnmaskedPii("東京都千代田区1-1", Map.of()));
        assertEquals(List.of(AiPiiMasker.PII_POSTAL_CODE),
                AiPiiMasker.findUnmaskedPii("100-0001", Map.of()));
    }
}
