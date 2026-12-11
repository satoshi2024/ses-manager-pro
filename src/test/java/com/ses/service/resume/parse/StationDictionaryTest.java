package com.ses.service.resume.parse;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StationDictionaryTest {

    private final StationDictionary stations = new StationDictionary();

    @Test
    void 路線と駅名から都道府県と路線を引く() {
        StationDictionary.StationMatch match = stations.lookup("東西線 西葛西駅").orElseThrow();
        assertThat(match.station()).isEqualTo("西葛西");
        assertThat(match.prefecture()).isEqualTo("東京都");
        assertThat(match.line()).contains("東西線");
        assertThat(match.ambiguous()).isFalse();
    }

    @Test
    void 路線と駅名が続けて書かれていても引ける() {
        StationDictionary.StationMatch match = stations.lookup("中央線武蔵小金井").orElseThrow();
        assertThat(match.station()).isEqualTo("武蔵小金井");
        assertThat(match.prefecture()).isEqualTo("東京都");
    }

    @Test
    void 複数路線の駅は路線を空にして要確認とする() {
        StationDictionary.StationMatch match = stations.lookup("新宿三丁目").orElseThrow();
        assertThat(match.prefecture()).isEqualTo("東京都");
        assertThat(match.line()).isNull();
        assertThat(match.ambiguous()).isTrue();
    }

    @Test
    void 駅名データに無い表記は空() {
        assertThat(stations.lookup("どこでもない駅")).isEmpty();
        assertThat(stations.lookup("  ")).isEmpty();
    }
}
