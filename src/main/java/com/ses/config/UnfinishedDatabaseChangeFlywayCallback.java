package com.ses.config;

import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;

import java.sql.SQLException;

/**
 * 移行用の image の変更が途中で終わった印（{@link DatabaseChangeMark}）があれば、専用の Flyway job（Maven）を始めない。保全の記録の DB
 * （Journal）の job（{@code ops/flyway/flyway-privacy-journal.conf}）が使う。業務の DB の job では、DDL 凍結の callback
 * （{@link ProductionBackupDdlFreezeFlywayCallback}）が lock を取った後に同じ検査を行う。
 *
 * <p>DB を読むだけで、何も書かない。Spring の bean にしない（dev・test の起動時 migrate では動かさない）。</p>
 */
public class UnfinishedDatabaseChangeFlywayCallback implements Callback {

    @Override
    public boolean supports(Event event, Context context) {
        return event == Event.BEFORE_MIGRATE || event == Event.BEFORE_REPAIR;
    }

    @Override
    public boolean canHandleInTransaction(Event event, Context context) {
        return true;
    }

    @Override
    public void handle(Event event, Context context) {
        if (DatabaseChangeMark.writing(context.getConfiguration())) {
            return;
        }
        String comment;
        try {
            comment = DatabaseChangeMark.read(context.getConnection(), context.getConfiguration().getTable());
        } catch (SQLException failure) {
            // 例外の message は接続先を含み得るため使わない
            throw new FlywayException("前の DB の変更の印を読めないため migration を始めません（SQLSTATE " + failure.getSQLState() + "、code "
                    + failure.getErrorCode() + "）。migration は1件も適用していません");
        }
        if (DatabaseChangeMark.applying(comment)) {
            throw new FlywayException(DatabaseChangeMark.unfinishedMessage());
        }
    }

    @Override
    public String getCallbackName() {
        return "UnfinishedDatabaseChange";
    }
}
