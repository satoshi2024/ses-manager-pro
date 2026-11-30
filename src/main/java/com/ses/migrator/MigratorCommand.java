package com.ses.migrator;

import java.util.Set;

/**
 * migrator の1つの命令。後の版で命令を足す時は、実装を {@link MigratorApplication#commands()} に並べる（終了 code・証拠の JSON・
 * 環境変数の検査は共通の枠が行う）。
 */
interface MigratorCommand {

    /** 命令の語（空白1つで繋ぐ。例 {@code "journal migrate"}）。 */
    String name();

    /** 受け付ける引数の名前（{@code --} を除く）。 */
    Set<String> options();

    /** 使う環境変数の名前。 */
    Set<String> environment();

    /** help に出す1行。 */
    String usage();

    /** 実行する。失敗は {@link MigratorException} で終了 code を決める。成功なら証拠に出す1文を返す。 */
    String execute(MigratorContext context) throws MigratorException;
}
