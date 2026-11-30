package com.ses.migrator;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * upload した file の保存先（EFS の access point の root）の形。app は {@code <root>/current} だけを使い、{@code current} は版の directory
 * （初回は {@code v0}）を指す相対・1段の symlink。復元は、新しい版の directory を作ってから {@code current} を1回の rename で切り替える。
 * 形の決まりは配備の手順書 §1.6 の 11 (f) と {@code ops/backup/uploads-cutover.sh} と同じ。
 */
final class UploadsLayout {

    static final String POINTER = "current";
    static final String FIRST_VERSION = "v0";
    /** 版の directory の名前（{@code /} と {@code ..} を含まない）。 */
    static final Pattern VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
    /** image の利用者（Dockerfile。EFS の access point も同じ uid・gid にする）。 */
    static final String OWNER = "10001:10001";
    static final String MODE = "rwxr-x---";
    /** {@code net preflight} の一時 file の名前の始まり（強制終了の時に root に残り得る。形の判断から除く）。 */
    static final String PREFLIGHT = ".ses-preflight-";
    private static final Pattern LEFTOVER = Pattern.compile(Pattern.quote(PREFLIGHT) + "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");

    /** 1つの項目の形（symlink は辿らない）。 */
    record Entry(boolean exists, boolean directory, boolean link, String target, String owner, String mode) {

        static final Entry NONE = new Entry(false, false, false, null, "", "");

        /** 通常の file か（形の判断では、通常の file と、それ以外の特別な物を分けない）。 */
        boolean file() {
            return exists && !directory && !link;
        }
    }

    /** file system の操作（試験で替える）。 */
    interface FileTree {

        Entry entry(Path path) throws IOException;

        List<String> names(Path directory) throws IOException;

        boolean writable(Path directory);

        void createDirectory(Path path) throws IOException;

        void createLink(Path path, String target) throws IOException;
    }

    /** 実際の file system。 */
    static final FileTree REAL = new FileTree() {

        @Override
        public Entry entry(Path path) throws IOException {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                return Entry.NONE;
            }
            boolean link = Files.isSymbolicLink(path);
            boolean directory = !link && Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS);
            String owner = "";
            String mode = "";
            if (FileSystems.getDefault().supportedFileAttributeViews().contains("unix")) {
                Map<String, Object> unix = Files.readAttributes(path, "unix:uid,gid,permissions", LinkOption.NOFOLLOW_LINKS);
                owner = unix.get("uid") + ":" + unix.get("gid");
                @SuppressWarnings("unchecked")
                var permissions = (java.util.Set<java.nio.file.attribute.PosixFilePermission>) unix.get("permissions");
                mode = PosixFilePermissions.toString(permissions);
            }
            return new Entry(true, directory, link, link ? Files.readSymbolicLink(path).toString() : null, owner, mode);
        }

        @Override
        public List<String> names(Path directory) throws IOException {
            List<String> names = new ArrayList<>();
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
                for (Path entry : entries) {
                    names.add(entry.getFileName().toString());
                }
            }
            return names.stream().sorted().toList();
        }

        @Override
        public boolean writable(Path directory) {
            return Files.isWritable(directory);
        }

        @Override
        public void createDirectory(Path path) throws IOException {
            FileAttribute<?>[] attributes = FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
                    ? new FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(MODE))} : new FileAttribute<?>[0];
            Files.createDirectory(path, attributes);
        }

        @Override
        public void createLink(Path path, String target) throws IOException {
            Files.createSymbolicLink(path, Path.of(target));
        }
    };

    private final Path root;
    private final FileTree files;

    UploadsLayout(Path root, FileTree files) {
        this.root = root;
        this.files = files;
    }

    /** 形を確かめて証拠に書く（読むだけ）。形が合えば版の directory、合わなければ {@code null}。 */
    Path check(MigratorEvidence evidence, String group) throws IOException {
        Entry rootEntry = files.entry(root);
        boolean mounted = rootEntry.directory();
        evidence.check(group, "保存先の root が directory である", mounted, describe(rootEntry), "EFS の mount と access point を確かめてください");
        if (!mounted) {
            return null;
        }
        Entry pointer = files.entry(root.resolve(POINTER));
        boolean linked = pointer.link() && VERSION.matcher(pointer.target()).matches();
        evidence.check(group, POINTER + " が、相対で1段の名前を指す symlink である", linked, describe(pointer),
                pointer.exists() ? "app が " + POINTER + " を実体の directory として作った可能性があります。中を消さずに、製品の提供元へ問い合わせてください"
                        : "uploads init を実行してください（app を起動する前に）");
        if (!linked) {
            return null;
        }
        Path version = root.resolve(pointer.target());
        Entry versionEntry = files.entry(version);
        evidence.check(group, "指す先が、実体の directory である", versionEntry.directory(), describe(versionEntry),
                "指す先の版の directory が無いか、symlink です。復元の作業の途中でないことを確かめてください");
        if (!versionEntry.directory()) {
            return null;
        }
        for (Map.Entry<String, Entry> entry : Map.of("保存先の root", rootEntry, "版の directory", versionEntry).entrySet()) {
            boolean owned = entry.getValue().owner().isEmpty() || entry.getValue().owner().equals(OWNER);
            evidence.check(group, entry.getKey() + " の所有者が " + OWNER + " である", owned, describe(entry.getValue()),
                    "EFS の access point の POSIX user と CreationInfo を " + OWNER + " にしてください");
        }
        boolean writable = files.writable(version);
        evidence.check(group, "版の directory に書き込める", writable, writable ? "書ける" : "書けない",
                "EFS の access point・task role・mount の読取り専用の設定を確かめてください");
        List<String> others = files.names(root).stream().filter(name -> !name.equals(POINTER) && !name.equals(pointer.target())).toList();
        long leftovers = leftovers(others);
        evidence.observe(group, "他の項目（前の版の directory など）", others.size() - leftovers + " 件");
        evidence.observe(group, "network の確認の一時 file の跡（" + PREFLIGHT + "…。害は無く、消してもよい）", leftovers + " 件");
        return version;
    }

    /**
     * 初回の形を作る。空の root か、この命令が途中で切れた跡（空の {@code v0} だけ）の時だけ作り、それ以外は何もせずに拒む。
     *
     * @return 作った項目の数
     */
    int init() throws MigratorException, IOException {
        Entry rootEntry = files.entry(root);
        if (!rootEntry.directory()) {
            throw refused("保存先の root が directory ではありません（" + describe(rootEntry) + "）。EFS の mount を確かめてください");
        }
        if (!rootEntry.owner().isEmpty() && !rootEntry.owner().equals(OWNER)) {
            throw refused("保存先の root の所有者が " + OWNER + " ではありません（" + describe(rootEntry) + "）。EFS の access point の POSIX user と "
                    + "CreationInfo を確かめてください");
        }
        // network の確認が途中で切れた跡（決めた名前の通常の file）だけは、在っても空と見なす
        List<String> all = files.names(root);
        long leftovers = leftovers(all);
        List<String> names = new ArrayList<>();
        for (String name : all) {
            if (!LEFTOVER.matcher(name).matches() || !files.entry(root.resolve(name)).file()) {
                names.add(name);
            }
        }
        Path version = root.resolve(FIRST_VERSION);
        boolean interrupted = names.equals(List.of(FIRST_VERSION)) && files.entry(version).directory() && files.names(version).isEmpty();
        if (!names.isEmpty() && !interrupted) {
            throw refused("保存先の root が空ではありません（" + names.size() + " 件" + (leftovers > 0 ? "。network の確認の一時 file の跡 " + leftovers
                    + " 件は数えていません" : "") + "）。何も変えていません。既に作成済みなら uploads status で形を確かめてください");
        }
        int created = 0;
        if (!interrupted) {
            files.createDirectory(version);
            created++;
        }
        files.createLink(root.resolve(POINTER), FIRST_VERSION);
        return created + 1;
    }

    private static long leftovers(List<String> names) {
        return names.stream().filter(name -> LEFTOVER.matcher(name).matches()).count();
    }

    private static MigratorException refused(String message) {
        return new MigratorException(MigratorExit.TARGET_MISMATCH, message);
    }

    /** 形の説明（名前と中身は出さない）。 */
    static String describe(Entry entry) {
        if (!entry.exists()) {
            return "無い";
        }
        List<String> parts = new ArrayList<>();
        parts.add(entry.link() ? "symlink" : entry.directory() ? "directory" : "directory でも symlink でもない");
        if (entry.link()) {
            parts.add(VERSION.matcher(entry.target()).matches() ? "指す先 " + entry.target() : "指す先が相対で1段の名前ではない");
        }
        if (!entry.owner().isEmpty()) {
            parts.add("所有者 " + entry.owner());
            parts.add("mode " + entry.mode());
        }
        return parts.stream().collect(Collectors.joining("、"));
    }
}
