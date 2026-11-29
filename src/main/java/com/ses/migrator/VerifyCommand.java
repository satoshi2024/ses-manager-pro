package com.ses.migrator;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** {@code verify}: 業務の DB の事後の確認（読取りだけ）。{@code migrate} も成功の後に同じ確認を行う。 */
final class VerifyCommand implements MigratorCommand {

    @Override
    public String name() {
        return "verify";
    }

    @Override
    public Set<String> options() {
        return Set.of(MigrationMode.OPTION, SchemaVerification.AppUser.OPTION);
    }

    @Override
    public Set<String> environment() {
        Set<String> names = new HashSet<>(MigratorEnvironment.CONNECTION);
        // migrate と同じ task definition で実行できるように、初期管理者の password は在っても使わない
        names.addAll(List.of(MigratorEnvironment.ADMIN_HASH, MigratorEnvironment.ADMIN_PASSWORD, MigratorEnvironment.APP_PASSWORD));
        return names;
    }

    @Override
    public String usage() {
        return "verify --mode=fresh|upgrade [--app-user=<app 用の DB の利用者>]\n"
                + "      事後の確認だけを行う（fresh は初回の作成の直後で app を起動する前、upgrade はそれ以外）";
    }

    @Override
    public String execute(MigratorContext context) throws MigratorException {
        MigratorEnvironment environment = context.environment();
        MigrationMode mode = MigrationMode.of(context.arguments());
        context.evidence().mode(mode.word());
        JdbcTarget target = JdbcTarget.parse(environment.required(MigratorEnvironment.URL),
                environment.required(MigratorEnvironment.EXPECTED_HOST), environment.required(MigratorEnvironment.EXPECTED_SCHEMA));
        context.redactor().register(target.trustStorePassword());
        String user = environment.required(MigratorEnvironment.USER);
        String password = environment.required(MigratorEnvironment.PASSWORD);
        SchemaVerification.AppUser app = SchemaVerification.AppUser.of(context, user);
        new SchemaVerification(target, user, password, context.evidence()).verify(mode, app);
        return "事後の確認が全て合格しました";
    }
}
