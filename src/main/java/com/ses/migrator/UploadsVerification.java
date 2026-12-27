package com.ses.migrator;

import com.ses.migrator.UploadReferences.Kind;
import com.ses.migrator.UploadReferences.Reference;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/**
 * DB が参照する全ての file と、版の directory の実体の照合（読むだけ）。
 *
 * <p>app が動いていてもよい: DB を先に読み、実体を後で見る。その間に app が消した物を「無い」と言わないように、問題の見つかった参照は、最後に行と
 * 実体を読み直してから数える。symlink は辿らない。保存名が版の directory の外を指す時は、開かずに誤りとして数える。</p>
 *
 * <p>memory: 参照は id の順に読み、名前は 128 bit の hash だけを持つ（{@link NameSet}）。一覧は種類ごとに {@value #MAX_LISTED} 件まで、読み直す候補は
 * {@value #MAX_RECHECKED} 件まで（越えた分は読み直さずに数える）。</p>
 */
final class UploadsVerification {

    /** 参照の無い file を「孤児の清掃の対象になる古さ」と見る時間（app の清掃の既定と同じ）。 */
    static final Duration GRACE = Duration.ofHours(24);
    static final int MAX_LISTED = 100;
    static final int MAX_RECHECKED = 1_000;
    private static final int LISTED_PER_LINE = 20;
    private static final int MAX_DIRECTORIES = 10_000;
    /** 版の directory の中の、DB の行を持たない作業用の directory（取込の台帳）。 */
    private static final String LEDGER = "import-stage-ledger";
    private static final String QUARANTINE = "quarantine";
    private static final String PUBLISHED = "published";
    private static final String DOCUMENTS = "documents";
    private static final String CONTRACTS = "contracts";
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9._-]{0,254}");
    private static final Duration SETTLE = Duration.ofSeconds(2);

    /** 参照と実体の食い違い（全て不合格）。 */
    enum Problem {

        MISSING("参照のある file が無い"),
        SIZE("大きさが記録と違う"),
        HASH("内容（SHA-256）が記録と違う"),
        AREA("隔離・公開の置き場所が記録と違う"),
        NAME("保存名が、版の directory の中を指さない"),
        IRREGULAR("通常の file ではない物（symlink など）がある");

        private final String label;

        Problem(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    /** 参照の無い file など（記録だけ）。 */
    enum Extra {

        OLD("参照の無い file（" + GRACE.toHours() + " 時間より古い）"),
        RECENT("参照の無い file（" + GRACE.toHours() + " 時間以内。保存の途中を含む）"),
        DELETED("論理削除された行だけが参照する file"),
        QUARANTINED_MISSING("隔離の記録だけがあり、実体が無い");

        private final String label;

        Extra(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    private record Candidate(Reference reference, Problem problem) {
    }

    private final UploadReferences references;
    private final Path version;
    private final Clock clock;
    private final boolean showNames;
    private final BooleanSupplier stopping;
    private final Runnable settle;

    private final NameSet stored = new NameSet();
    private final NameSet names = new NameSet();
    private final NameSet documents = new NameSet();
    private final NameSet contracts = new NameSet();
    private final NameSet known = new NameSet();
    private final List<Candidate> candidates = new ArrayList<>();
    private final Map<Problem, Long> problems = new EnumMap<>(Problem.class);
    private final Map<Extra, Long> extras = new EnumMap<>(Extra.class);
    private final Map<Object, List<String>> listed = new LinkedHashMap<>();
    /** 途中の directory の判定（文書は key ごとに directory があるため、最近の物だけを持つ）。 */
    private final Map<Path, Boolean> realDirectories = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Path, Boolean> eldest) {
            return size() > MAX_DIRECTORIES;
        }
    };
    private long checked;
    private long hashed;
    private long files;

    UploadsVerification(UploadReferences references, Path version, Clock clock, boolean showNames, BooleanSupplier stopping) {
        this(references, version, clock, showNames, stopping, () -> {
            try {
                Thread.sleep(SETTLE.toMillis());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    UploadsVerification(UploadReferences references, Path version, Clock clock, boolean showNames, BooleanSupplier stopping, Runnable settle) {
        this.references = references;
        this.version = version;
        this.clock = clock;
        this.showNames = showNames;
        this.stopping = stopping;
        this.settle = settle;
    }

    /** 照合して、結果を証拠に書く。 */
    void run(MigratorEvidence evidence, String group) throws SQLException, IOException, MigratorException {
        for (Problem problem : Problem.values()) {
            problems.put(problem, 0L);
        }
        for (Extra extra : Extra.values()) {
            extras.put(extra, 0L);
        }
        // 記録のある保存名を先に集める（業務の表の参照は、記録が無い物だけを実体で確かめる）
        for (Kind kind : Kind.values()) {
            references.live(kind, this::reference);
        }
        for (Kind kind : Kind.values()) {
            references.known(kind, reference -> {
                stopped();
                known.add(kind.contract() ? String.valueOf(contractPath(reference.name())) : reference.name().strip());
            });
        }
        walk();
        recheck();
        report(evidence, group);
    }

    private void reference(Reference reference) throws MigratorException {
        stopped();
        checked++;
        String name = reference.name().strip();
        if (name.isEmpty()) {
            return;
        }
        boolean recorded = reference.kind() != Kind.DOCUMENT && documents.contains(name);
        switch (reference.kind()) {
            case STORED -> stored.add(name);
            case DOCUMENT, LABOR_AGREEMENT, LABOR_AGREEMENT_WAGE_CHECK, CLIENT_TREATMENT, TREATMENT_MATERIAL -> documents.add(name);
            case CONTRACT, CONTRACT_SIGNED, CONTRACT_CERTIFICATE -> contracts.add(String.valueOf(contractPath(name)));
            default -> {
                // 業務の表。孤児の清掃と同じく、file 名として守る
            }
        }
        if (reference.kind().protectedByCleanup()) {
            names.add(name);
        }
        if (reference.kind().documentKey() && recorded) {
            return; // 文書の版の照合で確かめている（二度数えない）
        }
        Problem problem = problem(reference);
        if (problem == null) {
            return;
        }
        if (candidates.size() < MAX_RECHECKED) {
            candidates.add(new Candidate(reference, problem));
        } else {
            count(problem, name);
        }
    }

    /** 1つの参照と実体の食い違い（無ければ {@code null}）。 */
    private Problem problem(Reference reference) throws MigratorException {
        String name = reference.name().strip();
        try {
            return switch (reference.kind()) {
                case STORED -> storedProblem(name, "PUBLISHED".equals(reference.state()));
                case DOCUMENT, LABOR_AGREEMENT, LABOR_AGREEMENT_WAGE_CHECK, CLIENT_TREATMENT, TREATMENT_MATERIAL -> documentProblem(reference, name);
                case CONTRACT, CONTRACT_SIGNED, CONTRACT_CERTIFICATE -> {
                    String path = contractPath(name);
                    yield path == null ? Problem.NAME : contentProblem(resolve(path), reference);
                }
                default -> businessProblem(reference, name);
            };
        } catch (IOException unreadable) {
            throw new MigratorException(MigratorExit.VERIFICATION_FAILED, "file を読めません（" + SafeFailure.describe(unreadable)
                    + "）。EFS の mount と access point を確かめてください");
        }
    }

    private Problem storedProblem(String name, boolean published) throws IOException {
        if (name.indexOf('/') >= 0) {
            // 契約書の PDF は、隔離・公開の directory を通らず、契約ごとの directory に置かれる
            Path path = resolve(name);
            return path == null || !name.startsWith(CONTRACTS + "/") ? Problem.NAME : regular(path) ? null : published ? Problem.MISSING : quarantinedMissing(name);
        }
        Path inPublished = resolve(PUBLISHED + "/" + name);
        Path inQuarantine = resolve(QUARANTINE + "/" + name);
        if (inPublished == null || inQuarantine == null) {
            return Problem.NAME;
        }
        if (published) {
            return regular(inPublished) ? null : regular(inQuarantine) || regular(version.resolve(name)) ? Problem.AREA : Problem.MISSING;
        }
        // scan に合格していない file が公開の directory に在れば、記録に関わらず取り違え
        return regular(inPublished) ? Problem.AREA : regular(inQuarantine) ? null : quarantinedMissing(name);
    }

    private Problem quarantinedMissing(String name) {
        note(Extra.QUARANTINED_MISSING, name);
        return null;
    }

    private Problem documentProblem(Reference reference, String key) throws IOException {
        Path published = resolve(DOCUMENTS + "/" + PUBLISHED + "/" + key);
        Path quarantined = resolve(DOCUMENTS + "/" + QUARANTINE + "/" + key);
        if (published == null || quarantined == null) {
            return Problem.NAME;
        }
        if (!regular(published)) {
            return regular(quarantined) ? Problem.AREA : Problem.MISSING;
        }
        return contentProblem(published, reference);
    }

    /** 業務の表の参照。隔離・公開の記録があれば、在るか・置き場所はそちらで確かめている（二度数えない）。大きさと内容は、記録のある物だけここで確かめる。 */
    private Problem businessProblem(Reference reference, String name) throws IOException {
        boolean recorded = stored.contains(name);
        if (name.indexOf('/') >= 0 || resolve(name) == null) {
            return recorded ? null : Problem.NAME;
        }
        for (Path path : List.of(version.resolve(PUBLISHED).resolve(name), version.resolve(name), version.resolve(QUARANTINE).resolve(name))) {
            if (regular(path)) {
                return contentProblem(path, reference);
            }
        }
        return recorded ? null : Problem.MISSING;
    }

    private Problem contentProblem(Path path, Reference reference) throws IOException {
        if (path == null) {
            return Problem.NAME;
        }
        if (!regular(path)) {
            return Problem.MISSING;
        }
        if (reference.size() != null && Files.size(path) != reference.size()) {
            return Problem.SIZE;
        }
        if (reference.sha256() == null || reference.sha256().isBlank()) {
            return null;
        }
        try {
            return reference.sha256().strip().toLowerCase(Locale.ROOT).equals(sha256(path)) ? null : Problem.HASH;
        } catch (NoSuchFileException vanished) {
            return Problem.MISSING;
        }
    }

    /** 契約書の path（絶対 path で記録されている）の、版の directory からの相対の path。決めた形でなければ {@code null}。 */
    static String contractPath(String recorded) {
        String path = recorded.strip().replace('\\', '/');
        int start = path.startsWith(CONTRACTS + "/") ? 0 : path.lastIndexOf("/" + CONTRACTS + "/") + 1;
        String relative = path.substring(start);
        return relative.matches(CONTRACTS + "/[0-9]+/[A-Za-z0-9][A-Za-z0-9._-]*") ? relative : null;
    }

    /** 版の directory の中の path。外を指す・使えない文字を含む名前なら {@code null}。 */
    private Path resolve(String relative) {
        Path path = version;
        for (String segment : relative.split("/", -1)) {
            if (!SEGMENT.matcher(segment).matches()) {
                return null;
            }
            path = path.resolve(segment);
        }
        return path;
    }

    /** 版の directory の中の、途中も含めて symlink を1つも通らない通常の file か（通る物は、外を読まずに「無い」と数える）。 */
    private boolean regular(Path path) {
        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && directories(path.getParent());
    }

    private boolean directories(Path directory) {
        if (directory == null || directory.equals(version)) {
            return directory != null;
        }
        Boolean known = realDirectories.get(directory);
        if (known == null) {
            known = Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) && directories(directory.getParent());
            realDirectories.put(directory, known);
        }
        return known;
    }

    private String sha256(Path path) throws IOException {
        try (InputStream in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
                hashed += read;
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** 実体を1つずつ見て、参照の無い物を数える。 */
    private void walk() throws IOException, MigratorException {
        Instant old = clock.instant().minus(GRACE);
        MigratorException[] stop = new MigratorException[1];
        Files.walkFileTree(version, new SimpleFileVisitor<>() {

            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                return directory.equals(version.resolve(LEDGER)) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                try {
                    stopped();
                } catch (MigratorException stopped) {
                    stop[0] = stopped;
                    return FileVisitResult.TERMINATE;
                }
                files++;
                String relative = version.relativize(file).toString().replace('\\', '/');
                if (!attributes.isRegularFile()) {
                    count(Problem.IRREGULAR, relative);
                } else if (!referenced(relative)) {
                    note(deleted(relative) ? Extra.DELETED : attributes.lastModifiedTime().toInstant().isBefore(old) ? Extra.OLD : Extra.RECENT, relative);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException failure) throws IOException {
                if (failure instanceof NoSuchFileException) {
                    return FileVisitResult.CONTINUE;
                }
                throw failure;
            }
        });
        if (stop[0] != null) {
            throw stop[0];
        }
    }

    /** 参照のある file か（孤児の清掃と同じ判断。root・quarantine・published は file 名で、文書は key で、契約書は path で見る）。 */
    private boolean referenced(String relative) {
        String documentKey = documentKey(relative);
        if (documentKey != null) {
            return documents.contains(documentKey);
        }
        String name = flatName(relative);
        return name != null ? names.contains(name) : contracts.contains(relative) || names.contains(relative);
    }

    private boolean deleted(String relative) {
        String documentKey = documentKey(relative);
        String name = documentKey != null ? documentKey : flatName(relative);
        return known.contains(name == null ? relative : name);
    }

    private static String documentKey(String relative) {
        for (String area : List.of(PUBLISHED, QUARANTINE)) {
            String prefix = DOCUMENTS + "/" + area + "/";
            if (relative.startsWith(prefix)) {
                return relative.substring(prefix.length());
            }
        }
        return null;
    }

    /** 保存名だけで見る置き場所（root・quarantine・published の直下）の file 名。 */
    private static String flatName(String relative) {
        for (String prefix : List.of(PUBLISHED + "/", QUARANTINE + "/", "")) {
            if (relative.startsWith(prefix) && relative.indexOf('/', prefix.length()) < 0) {
                return relative.substring(prefix.length());
            }
        }
        return null;
    }

    /** 問題の見つかった参照を読み直す（読んだ後に app が消した・移した物を数えない）。 */
    private void recheck() throws SQLException, MigratorException {
        if (candidates.isEmpty()) {
            return;
        }
        settle.run();
        realDirectories.clear();
        for (Candidate candidate : candidates) {
            stopped();
            Reference now = references.again(candidate.reference());
            Problem problem = now == null ? null : problem(now);
            if (problem != null) {
                count(problem, now.name().strip());
            }
        }
    }

    private void count(Problem problem, String name) {
        problems.merge(problem, 1L, Long::sum);
        list(problem, name);
    }

    private void note(Extra extra, String name) {
        extras.merge(extra, 1L, Long::sum);
        list(extra, name);
    }

    private void list(Object kind, String name) {
        List<String> entries = listed.computeIfAbsent(kind, ignored -> new ArrayList<>());
        if (entries.size() < MAX_LISTED) {
            entries.add(showNames ? name : NameSet.shortHash(name));
        }
    }

    private void stopped() throws MigratorException {
        if (stopping.getAsBoolean()) {
            throw new MigratorException(MigratorExit.VERIFICATION_FAILED, "停止の信号を受けたため、確認を途中で終わります（何も変えていません）");
        }
    }

    private void report(MigratorEvidence evidence, String group) {
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("references", checked);
        counts.put("files", files);
        counts.put("hashedBytes", hashed);
        problems.forEach((problem, count) -> {
            counts.put(problem.name().toLowerCase(Locale.ROOT), count);
            evidence.check(group, problem.label() + "ことが無い", count == 0, count + " 件",
                    "復元の作業の途中でないこと、別の版の directory を指していないことを確かめてください。file を足したり消したりせずに、証拠の行を製品の"
                            + "提供元へ送ってください");
        });
        extras.forEach((extra, count) -> {
            counts.put(extra.name().toLowerCase(Locale.ROOT), count);
            evidence.observe(group, extra.label(), count + " 件（合否にしない。消さないでください）");
        });
        evidence.schema("uploads", counts);
        listed.forEach((kind, entries) -> {
            String label = kind instanceof Problem problem ? problem.label() : ((Extra) kind).label();
            for (int from = 0; from < entries.size(); from += LISTED_PER_LINE) {
                evidence.observe(group, label + "（" + (showNames ? "保存名" : "保存名の hash") + "、" + MAX_LISTED + " 件まで）",
                        String.join(" ", entries.subList(from, Math.min(entries.size(), from + LISTED_PER_LINE))));
            }
        });
    }
}
