package com.ses.migrator;

import java.util.regex.Pattern;

/** 変更の形。空の schema の初回の作成（{@code fresh}）か、動いていた DB の更新（{@code upgrade}）。省略・自動の判定はしない。 */
enum MigrationMode {

    FRESH("fresh"),
    UPGRADE("upgrade");

    static final String OPTION = "mode";
    static final String FROM_VERSION = "from-version";
    private static final Pattern VERSION = Pattern.compile("[0-9]{1,9}(\\.[0-9]{1,9}){0,3}");

    private final String word;

    MigrationMode(String word) {
        this.word = word;
    }

    String word() {
        return word;
    }

    static MigrationMode of(MigratorArguments arguments) throws MigratorException {
        String value = arguments.required(OPTION);
        for (MigrationMode mode : values()) {
            if (mode.word.equals(value)) {
                return mode;
            }
        }
        throw new MigratorException(MigratorExit.USAGE, "--mode は fresh（空の schema の初回の作成）か upgrade（更新）です");
    }

    /** {@code upgrade} で必須、{@code fresh} では使えない。 */
    String fromVersion(MigratorArguments arguments) throws MigratorException {
        String value = arguments.optional(FROM_VERSION);
        if (this == FRESH) {
            if (value != null) {
                throw new MigratorException(MigratorExit.USAGE, "--from-version は --mode=upgrade の時だけ使います");
            }
            return null;
        }
        if (value == null || !VERSION.matcher(value).matches()) {
            throw new MigratorException(MigratorExit.USAGE, "--mode=upgrade には --from-version=<今の DB の版> が必要です（例 --from-version=203）");
        }
        return value;
    }
}
