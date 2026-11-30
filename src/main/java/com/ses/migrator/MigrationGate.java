package com.ses.migrator;

import com.ses.config.DatabaseChangeMark;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

/**
 * migrator 自身の Flyway の callback。既存の callback（{@code ops/flyway/flyway-prod.conf}）に足して登録する。
 *
 * <ul>
 *   <li>{@code BEFORE_MIGRATE}: DDL の lock を取った後（既存の {@code BackupDdlFreezeLock} の次）、補償の DDL を行い得る
 *       {@code LegacyDatabaseFlywayCallback} の前に、検査の内容を読み直す（検査から lock までの間に別の作業が DB を変えていれば止める）。
 *       合えば、変更を始める印（{@link MigrationMark}）を DB に書く。</li>
 *   <li>{@code BEFORE_EACH_MIGRATE}: 停止の信号を受けた・lock を失った時は、次の変更を始めない（Flyway はこの event の失敗で失敗の行を
 *       書かない）。</li>
 *   <li>{@code AFTER_MIGRATE}: lock を返す前に、適用が終わった印に替える（{@link #applied()}）。</li>
 * </ul>
 *
 * <p>「この実行で DB を変え得たか」（{@link #begun()}）は、適用の記録の件数ではなく、ここを通ったかで決める。通常の MySQL（RDS を含む）では、
 * Flyway は変更の実行と適用の記録を<b>同じ接続</b>で行う（{@code MySQLDatabase#useSingleConnection}。別の接続になるのは Percona XtraDB
 * Cluster の strict mode だけ）。その接続が変更の途中で切れると、DDL は確定しているのに、成功の行も失敗の行も残らないため。</p>
 */
final class MigrationGate implements DatabaseChangeMark.Writer {

    /** 同じ event の callback は名前の昇順に動く: AdminInitialPasswordHashCheck → BackupDdlFreezeLock → これ → LegacyDatabaseFlywayCallback。 */
    static final String NAME = "DatabaseRecheck";
    /** {@code AFTER_MIGRATE} で BackupDdlFreezeLock（lock を返す）より前に動く名前。 */
    static final String APPLIED_NAME = "AppliedMark";

    static final String TOO_LONG = "適用の記録の表の comment が長すぎて、作業の印を書けません。DB の管理者が comment を短くしてから（1,850 文字まで）実行してください。"
            + "この実行では何も変えていません";

    /** DB に触れる処理。 */
    interface Step {
        void run(Connection connection) throws MigratorException, SQLException;
    }

    /** DB の変更の lock を持つ接続の番号（誰も持っていなければ {@code null}）。 */
    interface LockHolder {
        Long read(Connection connection) throws SQLException;
    }

    private final MigratorShutdown shutdown;
    private final LockHolder lockHolder;
    private final Step recheck;
    private final Step begin;
    private final Step end;
    private Long holder;
    private boolean begun;
    private boolean finished;
    private boolean lockLostAtEnd;
    private int started;
    private MigratorException refusal;

    /**
     * @param lockHolder lock を持つ接続
     * @param recheck    lock を取った後の読み直し（合わなければ {@link MigratorException}）
     * @param begin      変更を始める印を書く
     * @param end        適用が終わった印に替える
     */
    MigrationGate(MigratorShutdown shutdown, LockHolder lockHolder, Step recheck, Step begin, Step end) {
        this.shutdown = shutdown;
        this.lockHolder = lockHolder;
        this.recheck = recheck;
        this.begin = begin;
        this.end = end;
    }

    /** この実行で DB を変え得たか（変更を始める印を書こうとした時から {@code true}。書けていないと確かめられた時だけ戻す）。 */
    boolean begun() {
        return begun;
    }

    /** 全ての変更の適用が終わったか（残りは、適用が終わった印と事後の確認だけ）。 */
    boolean finished() {
        return finished;
    }

    /**
     * 最後の変更の間に lock を失っていたか（全ての変更は終わっているので失敗にはせず、記録する。次の変更がある時は {@code BEFORE_EACH_MIGRATE}
     * が止める）。
     */
    boolean lockLostAtEnd() {
        return lockLostAtEnd;
    }

    /** 始めた変更の数。 */
    int started() {
        return started;
    }

    /** この実行の lock を持つ接続（取っていなければ {@code null}）。 */
    Long holder() {
        return holder;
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
            before(context.getConnection());
        } else if (event == Event.BEFORE_EACH_MIGRATE) {
            beforeEach(context.getConnection());
        }
    }

    private void before(Connection connection) {
        run(current -> {
            holder = lockHolder.read(current);
            if (holder == null) {
                throw new MigratorException(MigratorExit.CONNECTION_FAILED,
                        "DB の変更の lock を持っていることを確かめられないため、変更を始めませんでした");
            }
            recheck.run(current);
        }, connection);
        if (shutdown.stopping()) {
            refuse(new MigratorException(MigratorExit.MIGRATION_FAILED,
                    "停止の信号を受けたため、DB の変更を始めずに終わります。この実行では何も変えていません"));
        }
        begun = true;
        run(current -> {
            try {
                begin.run(current);
            } catch (MigrationMark.NotWritten busy) {
                begun = false;
                if (shutdown.stopping()) {
                    throw new MigratorException(MigratorExit.MIGRATION_FAILED,
                            "停止の信号を受けたため、DB の変更を始めずに終わります。この実行では何も変えていません");
                }
                if (busy.tooLong()) {
                    throw new MigratorException(MigratorExit.TARGET_MISMATCH, TOO_LONG);
                }
                throw new MigratorException(MigratorExit.LOCKED, "適用の記録の表を他の接続が使っている（transaction の中で読んだまま等）ため、作業の印を"
                        + "書けず、変更を始めませんでした。その接続を終わらせてください");
            }
        }, connection);
    }

    private void beforeEach(Connection connection) {
        if (shutdown.stopping()) {
            refuse(new MigratorException(MigratorExit.MIGRATION_FAILED,
                    "停止の信号を受けたため、次の変更を始めずに止めました（" + started + " 件の変更を始めた後）"));
        }
        run(current -> {
            if (!Objects.equals(holder, lockHolder.read(current))) {
                throw new MigratorException(MigratorExit.MIGRATION_FAILED,
                        "DB の変更の lock を途中で失ったため、次の変更を始めずに止めました（" + started + " 件の変更を始めた後）。DB への接続を途中で切るものが"
                                + "ないことを確かめてください");
            }
        }, connection);
        started++;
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
            gate.finished = true;
            gate.lockLostAtEnd = gate.lost(context.getConnection());
            gate.run(gate.end, context.getConnection());
        }

        @Override
        public String getCallbackName() {
            return APPLIED_NAME;
        }
    }

    private boolean lost(Connection connection) {
        try {
            return !Objects.equals(holder, lockHolder.read(connection));
        } catch (SQLException unreadable) {
            return true;
        }
    }

    private void run(Step step, Connection connection) {
        try {
            step.run(connection);
        } catch (MigratorException refused) {
            refuse(refused);
        } catch (SQLException failure) {
            refuse(finished
                    ? new MigratorException(MigratorExit.VERIFICATION_FAILED, "DB の変更は全て適用しましたが、作業の印を更新できません（"
                    + SafeFailure.describe(failure) + "）")
                    : begun
                    ? new MigratorException(MigratorExit.MIGRATION_FAILED, "作業の印か、DB の変更の lock を確かめられません（"
                    + SafeFailure.describe(failure) + "）")
                    : new MigratorException(MigratorExit.CONNECTION_FAILED, "DB の変更の lock を取った後に、DB の状態を読み直せないため、変更を始めませんでした（"
                    + SafeFailure.describe(failure) + "）"));
        }
    }

    private void refuse(MigratorException reason) {
        refusal = reason;
        // message は出力に使わない（理由は refusal が持つ）
        throw new FlywayException("migrator refused");
    }
}
