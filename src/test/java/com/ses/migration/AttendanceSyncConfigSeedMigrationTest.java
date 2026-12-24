package com.ses.migration;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1180: 勤怠まわりのシステム設定（連携先・締切日・差異許容・タイムゾーン）は
 * 初期行が無いとシステム設定画面に出ず、freeeへ切り替えられなかった。
 * V258がコード既定と同じ値で初期行を入れ、既存値を上書きしないことを固定する。
 */
class AttendanceSyncConfigSeedMigrationTest {

    @Test
    void V258は勤怠設定の初期行を既存値を上書きせずに入れる() throws Exception {
        String sql = Files.readString(Path.of(
                "src/main/resources/db/migration/V258__attendance_sync_config_seed.sql"));

        assertThat(sql).contains("INSERT IGNORE INTO m_system_config");
        assertThat(sql).contains("('attendance.sync.provider', 'mock'");
        assertThat(sql).contains("('attendance.sync.timezone', 'Asia/Tokyo'");
        assertThat(sql).contains("('attendance.submission-closing-day', '5'");
        assertThat(sql).contains("('attendance.discrepancy.threshold-minutes', '480'");
        // 既存の連携先（APIでfreeeへ切り替え済み等）を既定へ戻さない
        assertThat(sql).doesNotContain("ON DUPLICATE KEY UPDATE");
    }
}
