package com.ses.backup.quiesce;

/**
 * 動いている（または止まったと確かめられない）app の instance を信号表から数える読取りの SQL。移行用の image（{@code com.ses.migrator}）が
 * 更新の前（検査の時と、DDL の lock を取った後の2回）に、app が全て止まっていることを確かめるために使う（image は PROCESS 権限を持たず、
 * 他の利用者の接続を見られない）。失敗の後には、app が一度も動いていない（利用者の data が無い）ことの証明の一部にも使う。
 *
 * <p>信号表の名前はこの package の外に書かない（{@code BackupQuiesceControlPoolUsageTest}）ため、SQL をここに置く。判定は配備の手順書
 * §2 の4（{@code status <> 'STOPPED'} の行は、最後の heartbeat から {@value #DEAD_SECONDS} 秒を過ぎるまで動いているものとして扱う）と
 * 同じで、停止口（{@code gate_state = 'DISABLED'}）の instance も heartbeat を続けるため同じ判定にする。時刻は DB の UTC で比べる。</p>
 */
public final class BackupQuiesceRunningInstances {

    /** 最後の heartbeat からこの秒数を過ぎた instance は止まったものとする（{@code QUIESCE_DEAD_SECONDS} と同じ）。 */
    public static final int DEAD_SECONDS = 300;

    /** 信号表（無ければ確かめられない）。 */
    public static final String TABLE = "sys_backup_quiesce_instance";

    /** 動いている、または止まったと確かめられない instance の数。 */
    public static final String COUNT_SQL = "SELECT COUNT(*) FROM " + TABLE + " WHERE status <> 'STOPPED' "
            + "AND (last_beat_at IS NULL OR TIMESTAMPDIFF(SECOND, last_beat_at, UTC_TIMESTAMP(6)) <= " + DEAD_SECONDS + ")";

    private BackupQuiesceRunningInstances() {
    }
}
