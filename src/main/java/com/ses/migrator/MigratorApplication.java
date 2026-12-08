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
        return Stream.of(List.of(new MigrateCommand(), new VerifyCommand()), JournalCommands.all(), AccountCommands.all(),
                        UploadsCommands.all(), RestoreCommands.all(), List.<MigratorCommand>of(new NetPreflight()))
                .flatMap(List::stream).toList();
    }

    /** 実行し、証拠の1行を最後に出して、終了 code を返す（{@link MigratorShutdown#finish} は呼び出し側が必ず呼ぶ）。 */
    MigratorExit run(String[] args, Map<String, String> environment) {
        String digest = environment.get(MigratorEnvironment.IMAGE_DIGEST);
        boolean digestValid = digest == null || DIGEST.matcher(digest).matches();
        MigratorBuild build = MigratorBuild.detect(classLoader);
        MigratorEvidence evidence = new MigratorEvidence(clock, build, digestValid ? digest : null, console::println);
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
            // 想定していない失敗。message は値を含み得るため使わない。変更を始めたかどうかは shutdown が知っている
            exit = MigratorExit.MIGRATION_FAILED;
            message = "想定していない失敗です: " + SafeFailure.describe(unexpected);
        }
        if (exit == MigratorExit.SUCCESS) {
            log.info("{}", message);
        } else {
            log.error("終了 code {}（{}）: {}", exit.code(), exit.label(), message);
            if (!evidence.hasRecovery()) {
                defaultRecovery(exit, evidence);
            }
            if (exit == MigratorExit.USAGE) {
                console.println(help());
            }
        }
        console.println(evidence.line(exit, message));
        console.finish();
        return exit;
    }

    /** 命令が判断を書かなかった失敗の、次にすること。 */
    private void defaultRecovery(MigratorExit exit, MigratorEvidence evidence) {
        if (shutdown.changesStarted()) {
            // 変更を始めた後の想定していない失敗。どこまで変わったか確かめられていない
            evidence.recovery(null, false, false, "DB の変更を始めた後に、想定していない失敗が起きました。途中まで変わっている可能性があります。そのまま再実行せず、"
                    + "schema を削除せず、まず verify（保全の記録の DB は journal verify）で状態を確かめ、その案内に従ってください。verify も失敗する時は、"
                    + "証拠の行を製品の提供元へ送ってください");
        } else if (exit == MigratorExit.USAGE) {
            evidence.recovery(false, false, false, "この実行では DB を変えていません。引数と環境変数を直して、実行してください");
        } else if (exit == MigratorExit.LOCKED) {
            evidence.recovery(false, false, false, MigratorEvidence.OTHERS);
        } else if (exit == MigratorExit.VERIFICATION_FAILED) {
            evidence.recovery(false, false, true, "この実行では DB を変えていません。app を起動せず、不合格の項目を確かめてください。設定や権限の不合格は、"
                    + "直してから同じ命令を実行し直します。それ以外は、証拠の行を製品の提供元へ送ってください");
        } else {
            evidence.recovery(false, false, true, "この実行では DB を変えていません。上の理由を直してから、同じ命令を実行し直してください");
        }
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
        return text.append("\n検査は1項目1行（").append(MigratorEvidence.CHECK_PREFIX.strip()).append("）、最後の1行（")
                .append(MigratorEvidence.PREFIX.strip()).append("）が結果のまとめの JSON です。").toString();
    }
}
