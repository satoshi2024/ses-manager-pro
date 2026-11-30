package com.ses.migrator;

/**
 * migrator を決まった終了 code で終わらせる失敗。{@code message} は log と証拠の JSON にそのまま出すため、値・hash・password・接続先の
 * 認証情報・SQL の文を入れない。driver や Flyway の例外の message はこれらを含み得るので、原因の例外を持たせず、必要な分類だけを
 * {@link SafeFailure} で文にして渡す。
 */
final class MigratorException extends Exception {

    private static final long serialVersionUID = 1L;

    private final MigratorExit exit;

    MigratorException(MigratorExit exit, String message) {
        super(message, null, false, false);
        this.exit = exit;
    }

    MigratorExit exit() {
        return exit;
    }
}
