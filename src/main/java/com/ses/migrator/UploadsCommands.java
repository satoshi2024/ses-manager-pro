package com.ses.migrator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.Set;

/**
 * upload した file の保存先（EFS）の命令。{@code uploads init} は初回だけ形を作り、{@code uploads status} は形を、{@code uploads verify} は DB の参照と
 * 実体の一致を確かめる（読むだけ）。復元の時の版の切替え（stage・switch）は、ここでは作らない。
 */
final class UploadsCommands {

    static final String ROOT = "uploads-root";
    static final String NAMES = "names";
    static final String GROUP = "file の保存先";
    private static final String SHOW = "show";
    private static final Logger log = LoggerFactory.getLogger(UploadsCommands.class);

    /** 3つの命令は同じ task definition で実行する（使わない命令に在っても拒まない）。 */
    private static final Set<String> ENVIRONMENT = Set.of(MigratorEnvironment.URL, MigratorEnvironment.APP_USER, MigratorEnvironment.APP_PASSWORD);

    private UploadsCommands() {
    }

    static List<MigratorCommand> all() {
        return List.of(new Init(), new Status(), new Verify());
    }

    private static Path root(MigratorContext context) throws MigratorException {
        String value = context.arguments().required(ROOT);
        try {
            Path path = Path.of(value);
            if (path.isAbsolute() && path.normalize().equals(path) && path.getParent() != null) {
                return path;
            }
        } catch (InvalidPathException invalid) {
            // 下で拒む
        }
        throw new MigratorException(MigratorExit.USAGE, "--" + ROOT + " は、保存先を mount した絶対 path を書きます（例 /app/uploads）");
    }

    private static MigratorException unreadable(IOException failure) {
        return new MigratorException(MigratorExit.VERIFICATION_FAILED, "保存先を読めません（" + SafeFailure.describe(failure)
                + "）。EFS の mount と access point を確かめてください");
    }

    private static final String INTERRUPTED = "保存先の形を作る途中で失敗しました。EFS の access point と権限を確かめてから、同じ命令をもう一度実行してください"
            + "（空の v0 だけが在る時は、続きを作ります）。DB は変えていません（snapshot から戻さないでください）";

    /** {@code uploads init}。 */
    static final class Init implements MigratorCommand {

        @Override
        public String name() {
            return "uploads init";
        }

        @Override
        public Set<String> options() {
            return Set.of(ROOT);
        }

        @Override
        public Set<String> environment() {
            return ENVIRONMENT;
        }

        @Override
        public String usage() {
            return "uploads init --uploads-root=<保存先の path>\n      空の保存先に、初回の形（v0 と current）を作る（app を初めて起動する前に1度だけ）";
        }

        @Override
        public String execute(MigratorContext context) throws MigratorException {
            MigratorEvidence evidence = context.evidence();
            UploadsLayout layout = new UploadsLayout(root(context), UploadsLayout.REAL);
            int created;
            try {
                context.shutdown().beginChanges();
                evidence.recovery(null, false, true, INTERRUPTED);
                created = layout.init();
            } catch (MigratorException refused) {
                evidence.recovery(false, false, true, "何も変えていません。上の理由を確かめてください");
                throw refused;
            } catch (IOException | UnsupportedOperationException failure) {
                throw new MigratorException(MigratorExit.MIGRATION_FAILED, "保存先の形を作れません（" + SafeFailure.describe(failure) + "）");
            }
            evidence.phase(MigratorEvidence.AFTER);
            evidence.recovery(Boolean.TRUE, false, false, "保存先の形を作りましたが、確認が合格していません。不合格の項目を直してから、uploads status を実行してください。"
                    + "DB は変えていません");
            try {
                layout.check(evidence, GROUP);
            } catch (IOException failure) {
                throw unreadable(failure);
            }
            DatabaseChecks.requirePassed(evidence, MigratorExit.VERIFICATION_FAILED, "作った保存先の形が期待と違います");
            log.info("保存先の形を作りました（{} 項目）", created);
            return "保存先の形を作り、確かめました";
        }
    }

    /** {@code uploads status}。 */
    static final class Status implements MigratorCommand {

        @Override
        public String name() {
            return "uploads status";
        }

        @Override
        public Set<String> options() {
            return Set.of(ROOT);
        }

        @Override
        public Set<String> environment() {
            return ENVIRONMENT;
        }

        @Override
        public String usage() {
            return "uploads status --uploads-root=<保存先の path>\n      保存先の形・所有者・書込みの可否を確かめる（読むだけ）";
        }

        @Override
        public String execute(MigratorContext context) throws MigratorException {
            Path root = root(context);
            try {
                new UploadsLayout(root, UploadsLayout.REAL).check(context.evidence(), GROUP);
                context.evidence().observe(GROUP, "空き（EFS は上限の無い大きな値になる）", free(root));
            } catch (IOException failure) {
                throw unreadable(failure);
            }
            DatabaseChecks.requirePassed(context.evidence(), MigratorExit.VERIFICATION_FAILED, "保存先の形が期待と違います");
            return "保存先の形が全て合格しました";
        }

        private static String free(Path root) {
            try {
                return java.nio.file.Files.getFileStore(root).getUsableSpace() / (1024 * 1024) + " MiB";
            } catch (IOException | UncheckedIOException unknown) {
                return "分からない";
            }
        }
    }

    /** {@code uploads verify}。 */
    static final class Verify implements MigratorCommand {

        @Override
        public String name() {
            return "uploads verify";
        }

        @Override
        public Set<String> options() {
            return Set.of(ROOT, NAMES, JdbcTarget.EXPECT_HOST, JdbcTarget.EXPECT_SCHEMA);
        }

        @Override
        public Set<String> environment() {
            return ENVIRONMENT;
        }

        @Override
        public String usage() {
            return "uploads verify --uploads-root=<保存先の path> --expect-host=<DB の host> --expect-schema=<schema> [--names=show]\n"
                    + "      DB が参照する全ての file と保存先の実体を照合する（どちらも読むだけ。app が動いていても実行できる）";
        }

        @Override
        public String execute(MigratorContext context) throws MigratorException {
            MigratorEvidence evidence = context.evidence();
            Path root = root(context);
            String names = context.arguments().optional(NAMES);
            if (names != null && !names.equals(SHOW)) {
                throw new MigratorException(MigratorExit.USAGE, "--" + NAMES + " は " + SHOW + " だけです（保存名を証拠に出す。元の file 名は出しません）");
            }
            JdbcTarget target = JdbcTarget.of(context);
            String user = context.environment().required(MigratorEnvironment.APP_USER);
            String password = context.environment().requiredPassword(MigratorEnvironment.APP_PASSWORD);
            Connection connection = null;
            try {
                Path version = new UploadsLayout(root, UploadsLayout.REAL).check(evidence, GROUP);
                DatabaseChecks.requirePassed(evidence, MigratorExit.TARGET_MISMATCH, "保存先の形が期待と違います。照合していません");
                connection = MigratorConnections.openReadOnly(target, user, password);
                DatabaseChecks checks = DatabaseChecks.open(connection, DatabaseKind.APPLICATION, evidence);
                String database = checks.values().get("database");
                evidence.check(DatabaseChecks.TARGET, "接続した schema が期待した schema と同じ", target.schema().equals(database), database,
                        "接続先と期待の値を確かめてください");
                evidence.schema("latestVersion", MigratorConnections.scalar(connection, "SELECT version FROM " + DatabaseKind.APPLICATION.historyTable()
                        + " WHERE version IS NOT NULL AND success = 1 ORDER BY installed_rank DESC LIMIT 1"));
                DatabaseChecks.requirePassed(evidence, MigratorExit.TARGET_MISMATCH, "対象の DB が期待と違います。照合していません");
                log.info("DB の参照と保存先の実体を照合します（読取りだけ）");
                new UploadsVerification(new UploadReferences(connection), version, Clock.systemUTC(), SHOW.equals(names),
                        context.shutdown()::stopping).run(evidence, GROUP);
            } catch (IOException failure) {
                throw unreadable(failure);
            } catch (SQLException | RuntimeException failure) {
                throw DatabaseChecks.unreadable("file の参照", failure);
            } finally {
                MigratorConnections.closeQuietly(connection);
            }
            DatabaseChecks.requirePassed(evidence, MigratorExit.VERIFICATION_FAILED, "DB の参照と保存先の実体が一致しません");
            return "DB の参照と保存先の実体が一致しました";
        }
    }
}
