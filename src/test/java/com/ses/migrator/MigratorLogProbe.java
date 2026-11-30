package com.ses.migrator;

import org.slf4j.LoggerFactory;

/** log の固定を実際の process で確かめるための main（試験の子 process だけが使う）。 */
public final class MigratorLogProbe {

    private MigratorLogProbe() {
    }

    public static void main(String[] args) {
        MigratorLogging.pin();
        MigratorConsole console = MigratorConsole.install(SecretRedactor.of(System.getenv()));
        LoggerFactory.getLogger("probe").trace("probe-trace");
        LoggerFactory.getLogger("probe").debug("probe-debug");
        LoggerFactory.getLogger("probe").info("probe-info");
        LoggerFactory.getLogger("org.flywaydb.core.internal.sqlscript").debug("probe-debug");
        LoggerFactory.getLogger("org.flywaydb.core.internal.sqlscript").info("probe-flyway-info");
        LoggerFactory.getLogger("probe").error("probe-error", new IllegalStateException("probe-stack-message"));
        // log も stdout・stderr への直接の出力も、秘密の除去を通る
        String secret = System.getenv(MigratorEnvironment.PASSWORD);
        LoggerFactory.getLogger("probe").info("probe-log-secret {} end", secret);
        System.out.println("probe-out-secret " + secret + " end");
        System.err.println("probe-err-secret " + secret + " end");
        console.finish();
    }
}
