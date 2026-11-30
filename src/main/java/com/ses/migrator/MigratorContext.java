package com.ses.migrator;

/** 命令に渡す、検査済みの入力と共通の部品。 */
record MigratorContext(MigratorArguments arguments, MigratorEnvironment environment, MigratorEvidence evidence,
                       MigratorShutdown shutdown, SecretRedactor redactor) {
}
