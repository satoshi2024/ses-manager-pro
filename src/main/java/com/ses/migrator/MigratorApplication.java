package com.ses.migrator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * migrator の枠。引数 → 環境変数 → 納品する JAR の印の順に確かめ、命令を実行し、最後に証拠の1行を出して終了 code を返す。
 * Spring の context を作らず、profile（{@code SPRING_PROFILES_ACTIVE}）も読まない。
 */
final class MigratorApplication {

    static final String HELP = "help";

    private static final Logger log = LoggerFactory.getLogger(MigratorApplication.class);
    private static final Pattern DIGEST = Pattern.compile("sha256:[0-9a-f]{64}");

    private final List<MigratorCommand> commands;
    private final MigratorConsole console;
    private final SecretRedactor redactor;
    private final MigratorShutdown shutdown;
    private final ClassLoader classLoader;
    private final Clock clock;

    MigratorApplication(List<MigratorCommand> commands, MigratorConsole console, SecretRedactor redactor,
                        MigratorShutdown shutdown, ClassLoader classLoader, Clock clock) {
        this.commands = List.copyOf(commands);
        this.console = console;
        this.redactor = redactor;
        this.shutdown = shutdown;
        this.classLoader = classLoader;
        this.clock = clock;
    }

    /** 納品する命令の一覧（後の版はここへ足す）。 */
    static List<MigratorCommand> commands() {
        return Stream.concat(Stream.of(new MigrateCommand(), new VerifyCommand()), JournalCommands.all().stream()).toList();
    }

    /** 実行し、証拠の1行を最後に出して、終了 code を返す。 */
    MigratorExit run(String[] args, Map<String, String> environment) {
        String digest = environment.get(MigratorEnvironment.IMAGE_DIGEST);
        boolean digestValid = digest == null || DIGEST.matcher(digest).matches();
        MigratorBuild build = MigratorBuild.detect(classLoader);
        MigratorEvidence evidence = new MigratorEvidence(clock, build, digestValid ? digest : null);
        MigratorExit exit;
        String message;
        try {
            MigratorArguments arguments = MigratorArguments.parse(args);
            if (HELP.equals(arguments.command())) {
                arguments.allowOnly(Set.of());
                evidence.command(HELP);
                console.println(help());
                message = "使い方を表示しました";
            } else {
                message = execute(arguments, environment, digestValid, build, evidence);
            }
            exit = MigratorExit.SUCCESS;
        } catch (MigratorException failure) {
            exit = failure.exit();
            message = failure.getMessage();
        } catch (RuntimeException | Error unexpected) {
            // 想定していない失敗。message は値を含み得るため使わない。変更を始める前かどうかは recovery の記録で分かる
            exit = MigratorExit.MIGRATION_FAILED;
            message = "想定していない失敗です: " + SafeFailure.describe(unexpected);
        }
        if (exit == MigratorExit.SUCCESS) {
            log.info("{}", message);
        } else {
            log.error("終了 code {}（{}）: {}", exit.code(), exit.label(), message);
            if (!evidence.hasRecovery() && shutdown.changesStarted()) {
                // 変更を始めた後の想定していない失敗。どこまで変わったか確かめられていない
                evidence.recovery("changedByThisRun", null);
                evidence.recovery("recreateSchema", MigrationMode.FRESH.word().equals(evidence.mode()));
                evidence.recovery("rerunAsIs", false);
                evidence.recovery("next", "DB の変更を始めた後に、想定していない失敗が起きました。途中まで変わっている可能性があります。そのまま再実行せず、"
                        + "初回の作成なら schema を空で作り直し、更新なら作業の前に取った snapshot から DB を戻して、この証拠の行を製品の提供元へ送ってください");
            } else if (!evidence.hasRecovery()) {
                // 変更を始める前に終わった
                evidence.recovery("changedByThisRun", false);
                evidence.recovery("recreateSchema", false);
                evidence.recovery("rerunAsIs", false);
                evidence.recovery("next", "この実行では DB を変えていません。上の理由を直してから、同じ命令を実行し直してください");
            }
            if (exit == MigratorExit.USAGE) {
                console.println(help());
            }
        }
        console.println(evidence.line(exit, message));
        console.finish();
        shutdown.finish(exit.code());
        return exit;
    }

    private String execute(MigratorArguments arguments, Map<String, String> environment, boolean digestValid,
                           MigratorBuild build, MigratorEvidence evidence) throws MigratorException {
        MigratorCommand command = commands.stream().filter(candidate -> candidate.name().equals(arguments.command()))
                .findFirst().orElseThrow(() -> new MigratorException(MigratorExit.USAGE, "知らない命令です"));
        evidence.command(command.name());
        arguments.allowOnly(command.options());
        MigratorEnvironment checked = MigratorEnvironment.checked(environment, command.environment());
        if (!digestValid) {
            throw new MigratorException(MigratorExit.USAGE,
                    "環境変数 " + MigratorEnvironment.IMAGE_DIGEST + " は sha256: と 64 桁の16進で書きます（使わなければ外します）");
        }
        if (!build.release()) {
            throw new MigratorException(MigratorExit.USAGE,
                    "納品された製品の JAR ではありません（開発用の版で DB を変えないため拒みます）。納品された移行用の image で実行してください");
        }
        return command.execute(new MigratorContext(arguments, checked, evidence, shutdown, redactor));
    }

    private String help() {
        StringBuilder text = new StringBuilder("SES Manager Pro の移行用の image\n\n使い方（--名前=値 の形。順は自由）:\n")
                .append("  help\n      この説明を表示する\n");
        for (MigratorCommand command : commands) {
            text.append("  ").append(command.usage()).append('\n');
        }
        text.append("\n終了 code:\n");
        for (MigratorExit exit : MigratorExit.values()) {
            text.append("  ").append(exit.code()).append("  ").append(exit.label()).append('\n');
        }
        return text.append("\n最後の1行（").append(MigratorEvidence.PREFIX.strip()).append("）が実行の証拠の JSON です。").toString();
    }
}
