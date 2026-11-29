package com.ses.migrator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 停止の信号（SIGTERM・SIGINT）の扱い。DB の変更（MySQL の DDL は取り消せない）の途中で process を終わらせないため、信号を受けても
 * 実行中の処理が終わるまで待ち、その結果の終了 code で終わる。変更を始める前に信号を受けた時は、変更を始めずに終わる。
 *
 * <p>ECS は task の停止で SIGTERM を送り、{@code stopTimeout}（Fargate の上限は 120 秒）の後に SIGKILL で終わらせる。それまでに変更が
 * 終わらなければ途中で切れるため、実行中の task は止めない（手順書）。</p>
 */
final class MigratorShutdown {

    private static final Logger log = LoggerFactory.getLogger(MigratorShutdown.class);

    private boolean stopping;
    private boolean changing;
    private boolean finished;
    private int exitCode;

    /** process の終了の前に呼ばれる hook を登録する。 */
    void install() {
        Runtime.getRuntime().addShutdownHook(new Thread(this::awaitAndHalt, "ses-migrator-shutdown"));
    }

    /** DB の変更を始める。停止の信号を受けていれば始めない。 */
    synchronized void beginChanges() throws MigratorException {
        if (stopping) {
            throw new MigratorException(MigratorExit.MIGRATION_FAILED,
                    "停止の信号を受けたため、DB の変更を始めずに終わります。この実行では何も変えていません");
        }
        changing = true;
    }

    /** DB の変更を始めたか（始めた後の想定外の失敗で「変えていない」と書かないため）。 */
    synchronized boolean changesStarted() {
        return changing;
    }

    /** 処理が終わった。 */
    synchronized void finish(int code) {
        finished = true;
        exitCode = code;
        notifyAll();
    }

    /** 停止の信号を受けた（shutdown hook）。処理の終わりを待ち、終了 code を返す。 */
    synchronized int awaitFinish() {
        stopping = true;
        if (!finished) {
            log.warn(changing
                    ? "停止の信号を受けました。DB の変更の途中なので、終わるまで待ちます（強制終了しないでください）"
                    : "停止の信号を受けました。DB の変更を始めずに終わります");
        }
        while (!finished) {
            try {
                wait();
            } catch (InterruptedException ignored) {
                // hook の thread は割込みで止めない（DB の変更の途中で process を終わらせない）
            }
        }
        return exitCode;
    }

    private void awaitAndHalt() {
        // 信号の既定の終了 code（143）ではなく、処理の結果の終了 code で終わる
        Runtime.getRuntime().halt(awaitFinish());
    }
}
