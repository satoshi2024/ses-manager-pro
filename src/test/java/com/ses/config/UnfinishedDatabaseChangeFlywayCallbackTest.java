package com.ses.config;

import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.flywaydb.core.api.configuration.Configuration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.EnumSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 保全の記録の DB（Journal）の専用 Flyway job が、移行用の image の変更の途中では始めないこと（DB 不要。接続は mock）。設定 file への登録は
 * {@code PrivacyJournalFlywayJobConfigurationTest}、実 MySQL での動きは {@code MigratorMySqlTest}。
 */
class UnfinishedDatabaseChangeFlywayCallbackTest {

    private static final String TABLE = "flyway_schema_history_privacy_journal";

    private final UnfinishedDatabaseChangeFlywayCallback callback = new UnfinishedDatabaseChangeFlywayCallback();
    private Context context;
    private Configuration configuration;
    private PreparedStatement statement;
    private ResultSet row;

    @BeforeEach
    void setUp() throws SQLException {
        configuration = mock(Configuration.class);
        when(configuration.getTable()).thenReturn(TABLE);
        statement = mock(PreparedStatement.class);
        row = mock(ResultSet.class);
        when(statement.executeQuery()).thenReturn(row);
        Connection connection = mock(Connection.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        context = mock(Context.class);
        when(context.getConfiguration()).thenReturn(configuration);
        when(context.getConnection()).thenReturn(connection);
    }

    @Test
    void migrateとrepairの前だけを扱いSpringのbeanにしない() {
        EnumSet<Event> handled = EnumSet.of(Event.BEFORE_MIGRATE, Event.BEFORE_REPAIR);
        for (Event event : Event.values()) {
            assertThat(callback.supports(event, context)).as(event.name()).isEqualTo(handled.contains(event));
        }
        assertThat(AnnotatedElementUtils.hasAnnotation(UnfinishedDatabaseChangeFlywayCallback.class, Component.class)).isFalse();
    }

    @Test
    void 途中の印があれば始めず印が無いか適用の終わりの印なら始める() throws SQLException {
        for (String comment : new String[]{"SES_MIGRATOR|upgrade|APPLYING|1|2|", "SES_MIGRATOR|fresh|APPLYING||1|元の注記", "SES_MIGRATOR|"}) {
            comment(comment);
            assertThatThrownBy(() -> callback.handle(Event.BEFORE_MIGRATE, context)).as(comment).isInstanceOf(FlywayException.class)
                    .hasMessageStartingWith(DatabaseChangeMark.UNFINISHED_PREFIX).hasMessageContaining("migration は1件も適用していません");
        }
        for (String comment : new String[]{null, "", "運用の注記", "SES_MIGRATOR|upgrade|APPLIED|1|1|"}) {
            comment(comment);
            assertThatCode(() -> callback.handle(Event.BEFORE_MIGRATE, context)).as(String.valueOf(comment)).doesNotThrowAnyException();
        }
        verify(statement, org.mockito.Mockito.atLeastOnce()).setString(1, TABLE);
    }

    @Test
    void 印を読めなければ始めず移行用のimage自身の実行では止めない() throws SQLException {
        when(statement.executeQuery()).thenThrow(new SQLException("jdbc:mysql://host/secret", "08S01", 0));
        assertThatThrownBy(() -> callback.handle(Event.BEFORE_MIGRATE, context)).isInstanceOf(FlywayException.class)
                .hasMessageContaining("印を読めない").hasMessageNotContaining("secret");

        when(configuration.getCallbacks()).thenReturn(new Callback[]{mock(DatabaseChangeMark.Writer.class)});
        assertThatCode(() -> callback.handle(Event.BEFORE_MIGRATE, context)).doesNotThrowAnyException();
    }

    /** 履歴表の comment（{@code null} は表が無い）。 */
    private void comment(String comment) throws SQLException {
        when(row.next()).thenReturn(comment != null);
        when(row.getString(1)).thenReturn(comment);
    }
}
