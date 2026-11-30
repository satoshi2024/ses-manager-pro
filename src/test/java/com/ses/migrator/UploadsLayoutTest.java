package com.ses.migrator;

import com.ses.migrator.UploadsLayout.Entry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 保存先の形の規則。symlink と所有者は OS によって作れないため、file system の操作を差し替えて確かめる。実際の symlink・uid・mode は、CI の
 * {@code scripts/release/verify-migrator-image.sh} が image の中（uid 10001・Linux）で確かめる。
 */
class UploadsLayoutTest {

    private static final Path ROOT = Path.of("/app/uploads").toAbsolutePath();
    private static final Entry DIRECTORY = new Entry(true, true, false, null, "10001:10001", "rwxr-x---");

    private final Map<Path, Entry> entries = new TreeMap<>(Map.of(ROOT, DIRECTORY));
    private final List<String> lines = new ArrayList<>();
    private boolean writable = true;
    private Path failing;

    @Test
    void 空の保存先にv0とcurrentを作り確認が合格する() throws Exception {
        assertThat(layout().init()).isEqualTo(2);
        assertThat(entries).containsOnlyKeys(ROOT, ROOT.resolve("v0"), ROOT.resolve("current"));
        assertThat(entries.get(ROOT.resolve("current")).target()).as("相対で1段").isEqualTo("v0");
        assertThat(check()).isEqualTo(ROOT.resolve("v0"));
        assertThat(failed()).isEmpty();
    }

    /** 2回目・前の版・途中まで使われた保存先には、何もしない。 */
    @Test
    void 空でない保存先には何もせずに拒む() throws Exception {
        for (List<String> names : List.of(List.of("v0", "current"), List.of("v0", "v1"), List.of("current"), List.of("documents"), List.of("v1"),
                List.of("lost+found"))) {
            entries.clear();
            entries.put(ROOT, DIRECTORY);
            names.forEach(name -> entries.put(ROOT.resolve(name), DIRECTORY));
            Map<Path, Entry> before = Map.copyOf(entries);
            refused("空ではありません");
            assertThat(entries).isEqualTo(before);
        }
        // v0 に file がある
        entries.clear();
        entries.put(ROOT, DIRECTORY);
        entries.put(ROOT.resolve("v0"), DIRECTORY);
        entries.put(ROOT.resolve("v0/published"), DIRECTORY);
        refused("空ではありません");
        // v0 が symlink・file
        for (Entry strange : List.of(new Entry(true, false, true, "v9", "10001:10001", "rwxrwxrwx"), new Entry(true, false, false, null, "10001:10001", "rw-r-----"))) {
            entries.clear();
            entries.put(ROOT, DIRECTORY);
            entries.put(ROOT.resolve("v0"), strange);
            refused("空ではありません");
        }
    }

    /** network の確認が途中で切れた跡（決めた名前の通常の file）だけは、在っても作る。似た名前・directory・symlink は拒む。 */
    @Test
    void networkの確認の跡だけなら作り似た物は拒む() throws Exception {
        String leftover = ".ses-preflight-3e11fa47-71ca-11e1-9e33-c80aa9429562";
        Entry file = new Entry(true, false, false, null, "10001:10001", "rw-r-----");
        entries.put(ROOT.resolve(leftover), file);
        assertThat(layout().init()).isEqualTo(2);
        assertThat(check()).isEqualTo(ROOT.resolve("v0"));
        assertThat(failed()).isEmpty();
        assertThat(String.join("\n", lines)).contains("一時 file の跡");
        for (Map.Entry<String, Entry> strange : Map.of(leftover + "x", file, ".ses-preflight-", file, ".ses-preflight-data", file, leftover, DIRECTORY).entrySet()) {
            entries.clear();
            entries.put(ROOT, DIRECTORY);
            entries.put(ROOT.resolve(strange.getKey()), strange.getValue());
            refused("空ではありません");
            assertThat(entries).hasSize(2);
        }
        entries.clear();
        entries.put(ROOT, DIRECTORY);
        entries.put(ROOT.resolve(leftover), new Entry(true, false, true, "/etc/passwd", "10001:10001", "rwxrwxrwx"));
        refused("空ではありません");
    }

    /** 途中で切れた跡（空の v0 だけ）からは、続きだけを作る。 */
    @Test
    void 途中で切れた跡からは続きだけを作る() throws Exception {
        failing = ROOT.resolve("current");
        assertThatThrownBy(() -> layout().init()).isInstanceOf(IOException.class);
        failing = null;
        assertThat(entries).containsOnlyKeys(ROOT, ROOT.resolve("v0"));

        assertThat(layout().init()).isEqualTo(1);
        assertThat(check()).isEqualTo(ROOT.resolve("v0"));
    }

    @Test
    void 保存先が無いか所有者が違えば作らない() throws Exception {
        entries.clear();
        refused("directory ではありません");
        entries.put(ROOT, new Entry(true, false, true, "/mnt/x", "10001:10001", "rwxrwxrwx"));
        refused("directory ではありません");
        entries.put(ROOT, new Entry(true, true, false, null, "0:0", "rwxr-xr-x"));
        refused("所有者");
        assertThat(entries).containsOnlyKeys(ROOT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/app/uploads/v0", "../v0", "v0/x", "./v0", "..", ".", "", "-v0", ".v0", "v 0"})
    void currentは相対で1段の名前だけを指せる(String target) throws Exception {
        entries.put(ROOT.resolve("v0"), DIRECTORY);
        entries.put(ROOT.resolve("current"), new Entry(true, false, true, target, "10001:10001", "rwxrwxrwx"));
        assertThat(check()).isNull();
        assertThat(failed()).containsExactly("current が、相対で1段の名前を指す symlink である");
        assertThat(String.join("\n", lines)).as("指す先の path を出さない").doesNotContain("/app/uploads/v0");
    }

    @Test
    void 形の違いを全て不合格にする() throws Exception {
        // app が current を実体の directory として作った
        entries.put(ROOT.resolve("current"), DIRECTORY);
        assertThat(check()).isNull();
        assertThat(String.join("\n", lines)).contains("中を消さずに");
        // 無い
        entries.remove(ROOT.resolve("current"));
        assertThat(check()).isNull();
        assertThat(String.join("\n", lines)).contains("uploads init");
        // 指す先が無い・symlink
        entries.put(ROOT.resolve("current"), new Entry(true, false, true, "v1", "10001:10001", "rwxrwxrwx"));
        assertThat(check()).isNull();
        entries.put(ROOT.resolve("v1"), new Entry(true, false, true, "v0", "10001:10001", "rwxrwxrwx"));
        assertThat(check()).isNull();
        assertThat(failed()).containsExactly("指す先が、実体の directory である");
        // 所有者・書込み
        entries.put(ROOT.resolve("v1"), new Entry(true, true, false, null, "0:0", "rwxr-xr-x"));
        check();
        assertThat(failed()).containsExactly("版の directory の所有者が 10001:10001 である");
        entries.put(ROOT.resolve("v1"), DIRECTORY);
        writable = false;
        check();
        assertThat(failed()).containsExactly("版の directory に書き込める");
        writable = true;
        assertThat(check()).isEqualTo(ROOT.resolve("v1"));
        assertThat(failed()).isEmpty();
    }

    /** 実際の file system: 形を読むだけの命令は、何も作らない。 */
    @Test
    void 実際のfile_systemでも読むだけである(@org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        new UploadsLayout(root, UploadsLayout.REAL).check(new MigratorEvidence(Clock.systemUTC(), new MigratorBuild(true, null, null, null), null, lines::add), "g");
        try (var files = Files.list(root)) {
            assertThat(files.toList()).isEmpty();
        }
        Files.createDirectory(root.resolve("v0"));
        Files.writeString(root.resolve("file"), "x");
        assertThat(UploadsLayout.REAL.entry(root.resolve("v0")).directory()).isTrue();
        assertThat(UploadsLayout.REAL.entry(root.resolve("file")).directory()).isFalse();
        assertThat(UploadsLayout.REAL.entry(root.resolve("none"))).isEqualTo(Entry.NONE);
        assertThat(UploadsLayout.REAL.names(root)).containsExactly("file", "v0");
    }

    /** 形の決まりは、復元の時に版を切り替える道具と同じ。 */
    @Test
    void 形の決まりは手順書と切替えの道具と同じである() throws Exception {
        String runbook = Files.readString(Path.of(".kiro/specs/production-launch/deploy-runbook.md"));
        assertThat(runbook).contains("`^" + UploadsLayout.VERSION.pattern() + "$`").contains("`current -> v0`");
        String dockerfile = Files.readString(Path.of("Dockerfile"));
        assertThat(dockerfile).contains("groupadd --gid " + UploadsLayout.OWNER.split(":")[1] + " ses").contains("useradd --uid " + UploadsLayout.OWNER.split(":")[0]);
        assertThat(Files.readString(Path.of("infra/ecs/task-definition.prod.json"))).contains("\"/app/uploads/current\"");
    }

    private void refused(String text) {
        assertThatThrownBy(() -> layout().init()).isInstanceOfSatisfying(MigratorException.class,
                failure -> assertThat(failure.exit()).isEqualTo(MigratorExit.TARGET_MISMATCH)).hasMessageContaining(text);
    }

    private Path check() throws IOException {
        lines.clear();
        return layout().check(new MigratorEvidence(Clock.systemUTC(), new MigratorBuild(true, null, null, null), null, lines::add), "g");
    }

    private List<String> failed() {
        return MigratorProcess.checks(String.join("\n", lines)).stream().filter(check -> check.path("ok").isBoolean() && !check.path("ok").asBoolean())
                .map(check -> check.path("title").asText()).toList();
    }

    private UploadsLayout layout() {
        return new UploadsLayout(ROOT, new UploadsLayout.FileTree() {

            @Override
            public Entry entry(Path path) {
                return entries.getOrDefault(path, Entry.NONE);
            }

            @Override
            public List<String> names(Path directory) {
                return entries.keySet().stream().filter(path -> directory.equals(path.getParent())).map(path -> path.getFileName().toString()).sorted().toList();
            }

            @Override
            public boolean writable(Path directory) {
                return writable;
            }

            @Override
            public void createDirectory(Path path) throws IOException {
                add(path, DIRECTORY);
            }

            @Override
            public void createLink(Path path, String target) throws IOException {
                add(path, new Entry(true, false, true, target, "10001:10001", "rwxrwxrwx"));
            }

            private void add(Path path, Entry entry) throws IOException {
                if (path.equals(failing) || entries.containsKey(path)) {
                    throw new IOException("作れない");
                }
                entries.put(path, entry);
            }
        });
    }
}
