package com.ses.migrator;

import java.time.Clock;
import java.util.Map;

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
        MigratorExit exit = new MigratorApplication(MigratorApplication.commands(), console, redactor, shutdown,
                MigratorMain.class.getClassLoader(), Clock.systemUTC()).run(args, environment);
        System.exit(exit.code());
    }
}
