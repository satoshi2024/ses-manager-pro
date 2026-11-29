package com.ses.migrator;

import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * migrator 自身の Flyway の callback。既存の callback（{@code ops/flyway/flyway-prod.conf}）に足して登録する。
 *
 * <ul>
 *   <li>{@code BEFORE_MIGRATE}: DDL の lock を取った後（既存の {@code BackupDdlFreezeLock} の次）、補償の DDL を行い得る
 *       {@code LegacyDatabaseFlywayCallback} の前に、検査の内容を読み直す（検査から lock までの間に別の作業が DB を変えていれば止める）。
 *       合えば、変更を始める印（{@link MigrationMark}）を DB に書く。</li>
 *   <li>{@code BEFORE_EACH_MIGRATE}: 停止の信号を受けていれば、次の変更を始めない（Flyway はこの event の失敗で失敗の行を書かない）。</li>
 *   <li>{@code AFTER_MIGRATE}: lock を返す前に、適用が終わった印に替える（{@link #applied()}）。</li>
 * </ul>
 *
 * <p>「この実行で DB を変え得たか」（{@link #begun()}）は、適用の記録の件数ではなく、ここを通ったかで決める。記録を書く接続が切れると、
 * 変更は確定しているのに成功の行も失敗の行も残らないため。</p>
 */
final class MigrationGate implements Callback {

    /** 同じ event の callback は名前の昇順に動く: AdminInitialPasswordHashCheck → BackupDdlFreezeLock → これ → LegacyDatabaseFlywayCallback。 */
    static final String NAME = "DatabaseRecheck";
    /** {@code AFTER_MIGRATE} で BackupDdlFreezeLock（lock を返す）より前に動く名前。 */
    static final String APPLIED_NAME = "AppliedMark";

    /** DB に触れる処理。 */
    interface Step {
        void run(Connection connection) throws MigratorException, SQLException;
    }

    private final MigratorShutdown shutdown;
    private final Step recheck;
    private final Step begin;
    private final Step end;
    private boolean begun;
    private int started;
    private MigratorException refusal;

    /**
     * @param recheck lock を取った後の読み直し（合わなければ {@link MigratorException}）
     * @param begin   変更を始める印を書く
     * @param end     適用が終わった印に替える
     */
    MigrationGate(MigratorShutdown shutdown, Step recheck, Step begin, Step end) {
        this.shutdown = shutdown;
        this.recheck = recheck;
        this.begin = begin;
        this.end = end;
    }

    /** この実行で DB を変え得たか（変更を始める印を書こうとした時から {@code true}）。 */
    boolean begun() {
        return begun;
    }

    /** 始めた変更の数。 */
    int started() {
        return started;
    }

    /** ここで止めた理由（止めていなければ {@code null}）。 */
    MigratorException refusal() {
        return refusal;
    }

    @Override
    public boolean supports(Event event, Context context) {
        return event == Event.BEFORE_MIGRATE || event == Event.BEFORE_EACH_MIGRATE;
    }

    @Override
    public boolean canHandleInTransaction(Event event, Context context) {
        return true;
    }

    @Override
    public void handle(Event event, Context context) {
        if (event == Event.BEFORE_MIGRATE) {
            run(recheck, context);
            begun = true;
            run(begin, context);
        } else if (event == Event.BEFORE_EACH_MIGRATE) {
            if (shutdown.stopping()) {
                refuse(new MigratorException(MigratorExit.MIGRATION_FAILED,
                        "停止の信号を受けたため、次の変更を始めずに止めました（" + started + " 件の変更を始めた後）"));
            }
            started++;
        }
    }

    @Override
    public String getCallbackName() {
        return NAME;
    }

    /** 適用が終わった印に替える callback（{@code AFTER_MIGRATE}）。 */
    Callback applied() {
        return new Applied(this);
    }

    /** 無名 class にしない（Flyway は設定 file の callback と重なるかを class の正式な名前で比べ、名前の無い class では例外になる）。 */
    private static final class Applied implements Callback {

        private final MigrationGate gate;

        private Applied(MigrationGate gate) {
            this.gate = gate;
        }

        @Override
        public boolean supports(Event event, Context context) {
            return event == Event.AFTER_MIGRATE;
        }

        @Override
        public boolean canHandleInTransaction(Event event, Context context) {
            return true;
        }

        @Override
        public void handle(Event event, Context context) {
            gate.run(gate.end, context);
        }

        @Override
        public String getCallbackName() {
            return APPLIED_NAME;
        }
    }

    private void run(Step step, Context context) {
        try {
            step.run(context.getConnection());
        } catch (MigratorException refused) {
            refuse(refused);
        } catch (SQLException failure) {
            refuse(new MigratorException(begun ? MigratorExit.MIGRATION_FAILED : MigratorExit.TARGET_MISMATCH,
                    "DB の状態を読み直せない、または作業の印を書けません（" + SafeFailure.describe(failure) + "）"));
        }
    }

    private void refuse(MigratorException reason) {
        refusal = reason;
        // message は出力に使わない（理由は refusal が持つ）
        throw new FlywayException("migrator refused");
    }
}
