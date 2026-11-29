package com.ses.migrator;

import java.time.Clock;
import java.util.Map;
import java.util.function.IntSupplier;

/**
 * 移行用の image の入口。app と同じ製品の JAR を {@code PropertiesLauncher} の {@code loader.main} で起動し、Spring の context を
 * 作らずに DB の作成・更新・事後の確認を行う。source・Maven・repository の無い企業の IT が ECS の one-off task で使う。
 */
public final class MigratorMain {

    private MigratorMain() {
    }

    public static void main(String[] args) {
        // 最初の行で log を INFO・stdout だけに固定する（DEBUG では Flyway が秘密を含む SQL の文を出す）
        MigratorLogging.pin();
        Map<String, String> environment = System.getenv();
        SecretRedactor redactor = SecretRedactor.of(environment);
        MigratorConsole console = MigratorConsole.install(redactor);
        MigratorShutdown shutdown = new MigratorShutdown();
        shutdown.install();
        System.exit(run(shutdown, console, () -> new MigratorApplication(MigratorApplication.commands(), console, redactor, shutdown,
                MigratorMain.class.getClassLoader(), Clock.systemUTC()).run(args, environment).code()));
    }

    /**
     * 実行し、<b>何が起きても</b>処理が終わったことを {@link MigratorShutdown} へ知らせる。知らせないと、終了の hook が処理の終わりを
     * 待ち続け、終了 code も出ないまま止まる。枠の外の失敗（memory 不足等）も、最後の1行を出して終わる。
     */
    static int run(MigratorShutdown shutdown, MigratorConsole console, IntSupplier body) {
        int code = MigratorExit.MIGRATION_FAILED.code();
        try {
            code = body.getAsInt();
        } catch (RuntimeException | Error outside) {
            console.println(MigratorEvidence.fallbackLine(code));
            console.finish();
        } finally {
            shutdown.finish(code);
        }
        return code;
    }
}
