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
    private static final DatabaseKind KIND = DatabaseKind.APPLICATION;

    @Override
    public String name() {
        return "migrate";
    }

    @Override
    public Set<String> options() {
        return Set.of(MigrationMode.OPTION, MigrationMode.FROM_VERSION, JdbcTarget.EXPECT_HOST, JdbcTarget.EXPECT_SCHEMA,
                SchemaVerification.AppUser.OPTION);
    }

    @Override
    public Set<String> environment() {
        Set<String> names = new HashSet<>(MigratorEnvironment.CONNECTION);
        names.addAll(List.of(MigratorEnvironment.ADMIN_HASH, MigratorEnvironment.ADMIN_PASSWORD, MigratorEnvironment.APP_PASSWORD));
        return names;
    }

    @Override
    public String usage() {
        return "migrate --mode=fresh --expect-host=<DB の host> --expect-schema=<schema> [--app-user=<app 用の DB の利用者>]\n"
                + "      空の schema に DB を作り、事後の確認を行う\n"
                + "  migrate --mode=upgrade --from-version=<今の DB の版> --expect-host=<DB の host> --expect-schema=<schema>"
                + " [--app-user=<app 用の DB の利用者>]\n"
                + "      動いていた DB を、この製品の版へ更新し、事後の確認を行う";
    }

    @Override
    public String execute(MigratorContext context) throws MigratorException {
        MigratorEvidence evidence = context.evidence();
        MigratorEnvironment environment = context.environment();
        MigrationMode mode = MigrationMode.of(context.arguments());
        evidence.mode(mode.word());
        String fromVersion = mode.fromVersion(context.arguments());

        JdbcTarget target = JdbcTarget.of(context);
        String user = environment.required(MigratorEnvironment.USER);
        String password = environment.requiredPassword(MigratorEnvironment.PASSWORD);
        SchemaVerification.AppUser app = SchemaVerification.AppUser.of(context, user);
        AdminInitialPassword admin = AdminInitialPassword.fromEnvironment(environment, context.redactor());
        if (admin == null && mode == MigrationMode.FRESH) {
            throw AdminInitialPassword.missing();
        }

        MigrationRun.History before;
        MigrationMark markBefore = null;
        MigrationMode scope = mode;
        String latest;
        String adminBefore = null;
        Connection connection = null;
        try {
            connection = MigratorConnections.openReadOnly(target, user, password);
            log.info("DB の条件を確かめます（読取りだけ）");
            DatabaseChecks checks = DatabaseChecks.open(connection, KIND, evidence);
            checks.environment(target);
            if (app != null) {
                // 変更は取り消せないので、app 用の利用者の誤りも変更の前に見つける
                DatabaseChecks.applicationUser(app, target, evidence);
            }
            if (mode == MigrationMode.FRESH) {
                checks.empty(target, user, password);
            } else {
                SchemaFacts facts = checks.finished(target, user, password);
                markBefore = facts.mark();
                scope = SchemaSituation.scope(facts, mode);
                checks.upgradable(target, user, password, fromVersion);
                checks.applicationsStopped();
            }
            DatabaseChecks.requirePassed(evidence, MigratorExit.TARGET_MISMATCH, "DB の変更の前の条件に合いません。何も変えていません");
            checks.unlocked();
            if (admin == null) {
                admin = AdminInitialPassword.forUpgrade(connection, context.redactor());
                adminBefore = AdminInitialPassword.fingerprint(connection);
            }
            evidence.observe("初期管理者", "password の渡し方", admin.source());
            before = MigrationRun.History.read(connection, KIND.historyTable());
            latest = checks.latest(target, user, password);
        } catch (SQLException failure) {
            throw new MigratorException(MigratorExit.CONNECTION_FAILED,
                    "DB の条件を確かめる接続が切れました（" + SafeFailure.describe(failure) + "）。何も変えていません");
        } finally {
            MigratorConnections.closeQuietly(connection);
        }

        MigrationGate gate = GateSteps.gate(target, user, password, KIND, mode, scope, fromVersion, latest, before, markBefore,
                context.shutdown(), readOnly -> {
            if (mode == MigrationMode.UPGRADE && DatabaseChecks.runningApplications(readOnly) != 0) {
                throw new MigratorException(MigratorExit.TARGET_MISMATCH,
                        "検査の後、変更を始める前に、app が起動しました。app を止めてから実行し直してください。この実行では何も変えていません");
            }
        });
        Flyway flyway = FlywayJob.migration(KIND, target, user, password, admin.hash(), gate);
        context.shutdown().beginChanges();
        log.info("DB の変更を始めます（終わるまで task を止めないでください）");
        new MigrationRun(MigrationRun.Probe.of(target, user, password, KIND, null), KIND, mode, scope, evidence)
                .migrate(flyway, before, markBefore, gate);
        try {
            new SchemaVerification(target, user, password, evidence).verify(scope, app, adminBefore);
        } catch (MigratorException failure) {
            throw verificationFailed(evidence, gate, KIND, scope, failure);
        } catch (RuntimeException | Error failure) {
            throw verificationFailed(evidence, gate, KIND, scope, unexpected(failure));
        }
        return "DB の変更と事後の確認が終わりました";
    }

    static MigratorException unexpected(Throwable failure) {
        return new MigratorException(MigratorExit.VERIFICATION_FAILED, "想定していない失敗です: " + SafeFailure.describe(failure));
    }

    /** 変更は終わっている。やり直しではなく、何が違うかを調べる段階。 */
    static MigratorException verificationFailed(MigratorEvidence evidence, MigrationGate gate, DatabaseKind kind, MigrationMode scope,
                                                MigratorException failure) {
        evidence.recovery(gate.started() > 0 ? Boolean.TRUE : null, false, false,
                "DB の変更は終わりましたが、事後の確認が合格していません。app を起動せず、不合格の項目を確かめてください。migrate を再実行せず、設定や権限の"
                        + "不合格は直してから " + MigrationRun.verify(kind, scope) + " を実行し直し、合格させます。それ以外の不合格は、証拠の行を製品の提供元へ送って"
                        + "ください（直した変更を持つ新しい版の image を受け取れば、--mode=upgrade の更新を続けられます）。schema を削除せず、snapshot からも戻さないでください");
        return failure.exit() == MigratorExit.VERIFICATION_FAILED ? failure
                : new MigratorException(MigratorExit.VERIFICATION_FAILED, "事後の確認を終えられません。" + failure.getMessage());
    }
}
