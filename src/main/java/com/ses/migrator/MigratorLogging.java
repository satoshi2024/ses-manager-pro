package com.ses.migrator;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.core.joran.spi.JoranException;
import org.slf4j.ILoggerFactory;
import org.slf4j.LoggerFactory;

import java.net.URL;

/**
 * log を専用の設定 file（{@value #RESOURCE}。INFO・stdout だけ・例外の stack を出さない）に固定する。
 *
 * <p>Spring を使わないので、何もしなければ logback の既定（DEBUG）になり、Flyway は DEBUG で実行する SQL の文（初期管理者の hash を
 * 含む文）を出す。{@code main} の最初の行で固定し、設定 file は変数も自動の再読込みも持たないため、環境変数や system property
 * （{@code -Dlogback.configurationFile}・{@code -Dlogging.level…}）では下げられない。
 */
final class MigratorLogging {

    static final String RESOURCE = "migrator/logback-migrator.xml";

    private MigratorLogging() {
    }

    static void pin() {
        // 最初の LoggerFactory の呼出しの自動設定も同じ file にする（外から渡された値を上書きする）
        System.setProperty("logback.configurationFile", RESOURCE);
        ILoggerFactory factory = LoggerFactory.getILoggerFactory();
        URL resource = MigratorLogging.class.getClassLoader().getResource(RESOURCE);
        if (!(factory instanceof LoggerContext context) || resource == null) {
            throw new IllegalStateException("migrator の log の設定を読めません");
        }
        context.reset();
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        try {
            configurator.doConfigure(resource);
        } catch (JoranException invalid) {
            throw new IllegalStateException("migrator の log の設定を読めません");
        }
        Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        if (root.getLevel() != Level.INFO) {
            throw new IllegalStateException("migrator の log を INFO に固定できません");
        }
    }
}
