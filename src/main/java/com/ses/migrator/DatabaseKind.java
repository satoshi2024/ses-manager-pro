package com.ses.migrator;

import com.ses.config.ProductionBackupDdlFreezeFlywayCallback;

import java.util.Set;

/** 扱う DB の種類。設定 file・履歴表・権限・lock と、決めた権限で見られる物の範囲が違う。 */
enum DatabaseKind {

    /** 業務の DB。 */
    APPLICATION(FlywayJob.APPLICATION, DatabasePrivileges.MIGRATOR, ProductionBackupDdlFreezeFlywayCallback.LOCK_NAME, true, "event",
            "utf8mb4_unicode_ci"),
    /** 保全の記録の DB（Journal）。決めた 9 権限には trigger・routine を見る権限が無い。 */
    JOURNAL(FlywayJob.JOURNAL, DatabasePrivileges.JOURNAL_MIGRATOR, "ses_migrator_journal", false, "trigger・routine・event",
            "utf8mb4_0900_bin");

    /** どちらの schema も同じ文字集合。 */
    static final String CHARACTER_SET = "utf8mb4";

    private final String resource;
    private final Set<String> privileges;
    private final String lockName;
    private final boolean seesTriggersAndRoutines;
    private final String unseen;
    private final String collation;

    DatabaseKind(String resource, Set<String> privileges, String lockName, boolean seesTriggersAndRoutines, String unseen, String collation) {
        this.resource = resource;
        this.privileges = privileges;
        this.lockName = lockName;
        this.seesTriggersAndRoutines = seesTriggersAndRoutines;
        this.unseen = unseen;
        this.collation = collation;
    }

    /** schema の照合順序。 */
    String collation() {
        return collation;
    }

    /** Flyway の設定 file（JAR の中）。 */
    String resource() {
        return resource;
    }

    String historyTable() {
        return FlywayJob.historyTable(resource);
    }

    Set<String> privileges() {
        return privileges;
    }

    /** DB の変更の間に持つ名前付き lock。 */
    String lockName() {
        return lockName;
    }

    /** {@code information_schema} の triggers・routines が、決めた権限で見えるか（見えなければ 0 件でも「無い」と言えない）。 */
    boolean seesTriggersAndRoutines() {
        return seesTriggersAndRoutines;
    }

    /** 決めた権限では見えず、確かめられない物。 */
    String unseen() {
        return unseen;
    }

    /** 見える物（「何も無い」の題名に書く）。 */
    String seen() {
        return seesTriggersAndRoutines ? "table・view・trigger・routine" : "table・view";
    }
}
