package com.ses.migrator;

import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * {@code migrate}: 業務の DB の作成（{@code --mode=fresh}）と更新（{@code --mode=upgrade --from-version=<版>}）。検査（読取りだけ）が
 * 全て合格した時だけ変更を始め、終わったら必ず事後の確認を行う（省く引数は作らない）。
 */
final class MigrateCommand implements MigratorCommand {

    private static final Logger log = LoggerFactory.getLogger(MigrateCommand.class);

    @Override
    public String name() {
        return "migrate";
    }

    @Override
    public Set<String> options() {
        return Set.of(MigrationMode.OPTION, MigrationMode.FROM_VERSION, SchemaVerification.AppUser.OPTION);
    }

    @Override
    public Set<String> environment() {
        Set<String> names = new HashSet<>(MigratorEnvironment.CONNECTION);
        names.addAll(List.of(MigratorEnvironment.ADMIN_HASH, MigratorEnvironment.ADMIN_PASSWORD, MigratorEnvironment.APP_PASSWORD));
        return names;
    }

    @Override
    public String usage() {
        return "migrate --mode=fresh [--app-user=<app 用の DB の利用者>]\n      空の schema に DB を作り、事後の確認を行う\n"
                + "  migrate --mode=upgrade --from-version=<今の DB の版> [--app-user=<app 用の DB の利用者>]\n"
                + "      動いていた DB を、この製品の版へ更新し、事後の確認を行う";
    }

    @Override
    public String execute(MigratorContext context) throws MigratorException {
        MigratorEvidence evidence = context.evidence();
        MigratorEnvironment environment = context.environment();
        MigrationMode mode = MigrationMode.of(context.arguments());
        evidence.mode(mode.word());
        String fromVersion = mode.fromVersion(context.arguments());

        JdbcTarget target = JdbcTarget.parse(environment.required(MigratorEnvironment.URL),
                environment.required(MigratorEnvironment.EXPECTED_HOST), environment.required(MigratorEnvironment.EXPECTED_SCHEMA));
        context.redactor().register(target.trustStorePassword());
        String user = environment.required(MigratorEnvironment.USER);
        String password = environment.required(MigratorEnvironment.PASSWORD);
        SchemaVerification.AppUser app = SchemaVerification.AppUser.of(context, user);
        AdminInitialPassword admin = AdminInitialPassword.fromEnvironment(environment, context.redactor());
        if (admin == null && mode == MigrationMode.FRESH) {
            throw AdminInitialPassword.missing();
        }

        MigrationRun.History before;
        try (Connection connection = MigratorConnections.openReadOnly(target, user, password)) {
            log.info("DB の条件を確かめます（読取りだけ）");
            DatabaseChecks checks = DatabaseChecks.open(connection, evidence);
            checks.target(target);
            checks.privileges(DatabasePrivileges.MIGRATOR, target);
            checks.server(ServerConditions.application(checks.values()));
            if (mode == MigrationMode.FRESH) {
                checks.empty();
            } else {
                checks.upgradable(FlywayJob.APPLICATION, target, user, password, fromVersion);
                checks.applicationsStopped();
            }
            DatabaseChecks.requirePassed(evidence, MigratorExit.TARGET_MISMATCH, "DB の変更の前の条件に合いません。何も変えていません");
            checks.unlocked();
            if (admin == null) {
                admin = AdminInitialPassword.forUpgrade(connection, context.redactor());
            }
            evidence.observe("初期管理者", "password の渡し方", admin.source());
            before = MigrationRun.History.read(connection, FlywayJob.historyTable(FlywayJob.APPLICATION));
        } catch (SQLException failure) {
            throw new MigratorException(MigratorExit.CONNECTION_FAILED,
                    "DB の条件を確かめる接続が切れました（" + SafeFailure.describe(failure) + "）。何も変えていません");
        }

        Flyway flyway = FlywayJob.migration(FlywayJob.APPLICATION, target, user, password, admin.hash());
        context.shutdown().beginChanges();
        log.info("DB の変更を始めます（終わるまで task を止めないでください）");
        boolean changed = new MigrationRun(target, user, password, FlywayJob.APPLICATION, mode, evidence).migrate(flyway, before);
        try {
            new SchemaVerification(target, user, password, evidence).verify(mode, app);
        } catch (MigratorException failure) {
            throw verificationFailed(evidence, changed, failure);
        }
        return "DB の変更と事後の確認が終わりました";
    }

    /** 変更は終わっている。やり直しではなく、何が違うかを調べる段階。 */
    static MigratorException verificationFailed(MigratorEvidence evidence, boolean changed, MigratorException failure) {
        evidence.recovery("changedByThisRun", changed);
        evidence.recovery("recreateSchema", false);
        evidence.recovery("rerunAsIs", false);
        evidence.recovery("next", "DB の変更は終わりましたが、事後の確認が期待と違います。app を起動せず、不合格の項目を確かめてください。"
                + "設定や権限の不合格は、直してから事後の確認（verify）を実行し直します。それ以外は、この証拠の行を製品の提供元へ送ってください");
        return failure.exit() == MigratorExit.VERIFICATION_FAILED ? failure
                : new MigratorException(MigratorExit.VERIFICATION_FAILED, "事後の確認を終えられません。" + failure.getMessage());
    }
}
