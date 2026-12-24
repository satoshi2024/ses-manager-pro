package com.ses.common.util;

import org.springframework.dao.DataAccessResourceFailureException;

import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTransientConnectionException;

/**
 * DB接続・transaction基盤の障害かどうかを判定する（#1244）。
 *
 * <p>接続poolが枯渇すると、権限判定のSQLも接続を取れずに失敗する。これを
 * 「権限なし（403）」として返すと、権限のある利用者に誤った案内が出るうえ、
 * 障害の切り分けもできない。基盤障害は権限の有無とは別物として扱い、
 * 呼び出し側は503（一時的に利用できない）で返す。アクセス自体は許可しない
 * （fail-closedのまま、理由だけを正しく伝える）。</p>
 *
 * <p>MyBatis経由の失敗は {@code PersistenceException} や
 * {@code MyBatisSystemException} に包まれ、causeに {@link SQLException}
 * （pool待ちtimeoutは {@code SQLTransientConnectionException}）を持つため、
 * cause chain全体を見る。</p>
 */
public final class InfrastructureFailures {

    private InfrastructureFailures() {
    }

    public static boolean isInfrastructureFailure(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            // 接続取得・接続断だけを基盤障害とする。制約違反・SQL文法エラー等の
            // 恒久的な不具合まで503に化けさせると切り分けを妨げるため、広く拾わない。
            if (current instanceof DataAccessResourceFailureException
                    || current instanceof SQLTransientConnectionException
                    || current instanceof SQLNonTransientConnectionException
                    || (current instanceof SQLException sql
                            && sql.getSQLState() != null && sql.getSQLState().startsWith("08"))) {
                return true;
            }
            if (current.getCause() == current) {
                return false;
            }
        }
        return false;
    }
}
