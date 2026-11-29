package com.ses.migrator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 命令行。{@code <命令の語…> --名前=値 …} の形だけを受け付ける。未知・重複・余分・空の値は全て
 * {@link MigratorExit#USAGE} で拒む（既定値で補わない）。値は message に出さない。
 *
 * @param command 命令（語を空白1つで繋いだもの。例 {@code "journal migrate"}）
 */
record MigratorArguments(String command, Map<String, String> options) {

    private static final Pattern WORD = Pattern.compile("[a-z][a-z-]*");
    private static final Pattern OPTION = Pattern.compile("--([a-z][a-z-]*)=(.+)", Pattern.DOTALL);

    MigratorArguments {
        options = Map.copyOf(options);
    }

    static MigratorArguments parse(String[] args) throws MigratorException {
        List<String> words = new ArrayList<>();
        Map<String, String> options = new LinkedHashMap<>();
        for (String argument : args) {
            if (argument.startsWith("-")) {
                Matcher option = OPTION.matcher(argument);
                if (argument.equals("--help") && args.length == 1) {
                    return new MigratorArguments(MigratorApplication.HELP, Map.of());
                }
                if (!option.matches()) {
                    throw usage("引数は --名前=値 の形で書きます（値を空にしない。空白で区切らない）");
                }
                if (options.putIfAbsent(option.group(1), option.group(2)) != null) {
                    throw usage("引数 --" + option.group(1) + " が2回あります");
                }
            } else {
                if (!options.isEmpty() || !WORD.matcher(argument).matches()) {
                    throw usage("命令の後に余分な語があります（--名前=値 だけを書きます）");
                }
                words.add(argument);
            }
        }
        if (words.isEmpty()) {
            throw usage("命令がありません");
        }
        return new MigratorArguments(String.join(" ", words), options);
    }

    /** 命令が受け付ける名前だけか。 */
    void allowOnly(Set<String> names) throws MigratorException {
        Set<String> unknown = new TreeSet<>(options.keySet());
        unknown.removeAll(names);
        if (!unknown.isEmpty()) {
            throw usage(command + " が受け付けない引数があります: --" + String.join("・--", unknown));
        }
    }

    /** 必須の引数。 */
    String required(String name) throws MigratorException {
        String value = options.get(name);
        if (value == null) {
            throw usage(command + " には引数 --" + name + "=<値> が必要です");
        }
        return value;
    }

    String optional(String name) {
        return options.get(name);
    }

    private static MigratorException usage(String message) {
        return new MigratorException(MigratorExit.USAGE, message);
    }
}
