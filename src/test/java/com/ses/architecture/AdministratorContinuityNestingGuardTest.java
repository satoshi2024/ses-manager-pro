package com.ses.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 管理者の継続性 guard の入れ子の呼出しの関係（ENT-FE-C4。c3b P3-2）。
 *
 * <p>{@code AdministratorContinuityGuard} は、同じ transaction の入れ子を外側の判定に任せる。外側が判定を省いた（対象に管理者がいない）時に、
 * 内側で<b>別の</b>管理者を変更すると、判定がどこでも行われない。今の入れ子は、利用者の作成・更新から同じ利用者の権限 group を再割当する
 * 2か所だけであることを原文で固定する。呼出しを足す時は、guard の Javadoc の「制限」を読み、入れ子で別の利用者を変更しないことを確かめてから
 * この一覧へ足す。</p>
 *
 * <p>外部 ID の登録の解除（ENT-AUTH-F2）は、解除する登録の利用者1人を対象に判定を開き、その中で別の guard 付きの操作を呼ばない。</p>
 */
class AdministratorContinuityNestingGuardTest {

    private static final Path MAIN = Paths.get("src/main/java");
    private static final String GUARD = "com/ses/service/security/AdministratorContinuityGuard.java";
    private static final String USERS = "com/ses/service/impl/SysUserServiceImpl.java";
    private static final String GROUPS = "com/ses/service/security/impl/PermissionGroupManagementServiceImpl.java";
    private static final String ENGINEERS = "com/ses/service/impl/EngineerServiceImpl.java";
    private static final String RESIGNATION = "com/ses/service/lifecycle/ResignationGateChecker.java";
    private static final String GROUP_API = "com/ses/controller/api/PermissionGroupApiController.java";
    private static final String USER_API = "com/ses/controller/api/UserApiController.java";
    private static final String EMPLOYEE_ACCOUNTS = "com/ses/service/EmployeeAccountCreationService.java";
    private static final String EXTERNAL_IDENTITIES = "com/ses/service/impl/ExternalIdentityProvisioningServiceImpl.java";

    @Test
    void guardを呼ぶのは五つのclassだけで対象の利用者も変わらない() throws IOException {
        assertThat(calls("\\.\\s*(?:lockAndCapture|captureLocked)\\s*\\(([^;]*?)\\);")).containsExactlyInAnyOrderEntriesOf(Map.of(
                USERS, List.of("operation, targetUserId == null ? java.util.List.of() : java.util.List.of(targetUserId)"),
                GROUPS, List.of("\"PERMISSION_GROUP_REPLACE\", List.of(userId)"),
                ENGINEERS, List.of("\"ENGINEER_DELETE\", lockedUser"),
                RESIGNATION, List.of("\"RESIGNATION_COMPLETE\", user"),
                // 外部 ID の登録の解除（ENT-AUTH-F2）: 解除する登録の利用者1人だけを対象にし、判定の中で別の guard 付きの操作を呼ばない
                EXTERNAL_IDENTITIES, List.of("\"OIDC_BINDING_REVOKE\", List.of(expectedUserId)")));
        // 引数を改行で書いても、method 参照にしても見落とさない
        assertThat(files("lockAndCapture|captureLocked")).containsExactlyInAnyOrder(GUARD, USERS, GROUPS, ENGINEERS, RESIGNATION,
                EXTERNAL_IDENTITIES);
        assertThat(calls("\\blockAdministratorContinuity\\(([^;{]*?)\\);")).containsExactlyEntriesOf(Map.of(USERS,
                List.of("\"USER_CREATE\", null", "\"USER_UPDATE\", id", "\"USER_STATUS\", id", "\"USER_DELETE\", id")));
    }

    @Test
    void 権限groupの再割当を入れ子で呼ぶのは利用者の作成と更新だけで同じ利用者を渡す() throws IOException {
        assertThat(files("replaceAssignments")).containsExactlyInAnyOrder(USERS, GROUP_API, GROUPS,
                "com/ses/service/security/PermissionGroupManagementService.java");
        assertThat(calls("\\.\\s*replaceAssignments\\s*\\(([^;]*?)\\);").get(USERS)).containsExactly(
                "sysUser.getId(), java.util.Set.of(), authentication", "id, java.util.Set.of(), authentication");
    }

    /** 利用者の作成・更新・停止・削除を呼ぶのは画面の API だけ（guard を開いた後の要員の削除・退社の完了・再割当からは呼ばない）。 */
    @Test
    void guardを開いた操作から利用者の管理の操作を呼ばない() throws IOException {
        assertThat(files("\\bSysUserService\\b")).doesNotContain(ENGINEERS, RESIGNATION, GROUPS);
        // 画面の API は、対象が管理者かどうかで、確認と理由を通す経路（AdministratorOperationService）と通常の経路に分けて同じ操作を呼ぶ
        // （ENT-AUTH-E。作成 2・更新 3・停止 3・削除 1）。どれも画面の API の中だけで、guard を開いた操作の中ではない
        assertThat(calls("\\bsysUserService\\s*\\.\\s*((?:createUser|updateUser|updateUserStatus|deleteUser)\\s*\\([^;]*?)\\);"))
                // 要員アカウントの作成と紐付け（#1601）は、画面の API から呼ばれ、guard を開かずに作成を1回呼ぶだけ。
                // 後に続く要員の紐付けは利用者の管理の操作を呼ばない。主所属を付けた作成（#1601）も同じ形で、後に続く所属の登録
                // （OrganizationService#assignUser）は利用者の管理の操作も権限 group の再割当も呼ばない
                .containsExactlyInAnyOrderEntriesOf(Map.of(EMPLOYEE_ACCOUNTS, List.of("createUser(user, authentication",
                        "createUser(user, authentication"),
                        USER_API, List.of(
                        "createUser(created, authentication", "createUser(created, authentication",
                        "updateUser(id, changed, authentication", "updateUser(id, changed, authentication",
                        "updateUser(id, changed, authentication",
                        "updateUserStatus(id, status, authentication", "updateUserStatus(id, status, authentication",
                        "updateUserStatus(id, status, authentication",
                        "deleteUser(id, authentication")));
        for (String file : List.of(ENGINEERS, RESIGNATION)) {
            assertThat(source(MAIN.resolve(file))).as(file).doesNotContain("PermissionGroupManagementService");
        }
    }

    /** file ごとの、引数の原文（空白をそろえる）。 */
    private static Map<String, List<String>> calls(String pattern) throws IOException {
        Pattern compiled = Pattern.compile(pattern);
        Map<String, List<String>> calls = new TreeMap<>();
        for (Path file : javaFiles()) {
            Matcher matcher = compiled.matcher(source(file));
            while (matcher.find()) {
                calls.computeIfAbsent(relative(file), key -> new ArrayList<>())
                        .add(matcher.group(1).replaceAll("\\s+", " ").trim());
            }
        }
        calls.remove(GUARD);
        return calls;
    }

    private static List<String> files(String pattern) throws IOException {
        Pattern compiled = Pattern.compile(pattern);
        List<String> files = new ArrayList<>();
        for (Path file : javaFiles()) {
            if (compiled.matcher(source(file)).find()) {
                files.add(relative(file));
            }
        }
        return files;
    }

    private static List<Path> javaFiles() throws IOException {
        try (Stream<Path> stream = Files.walk(MAIN)) {
            return stream.filter(path -> path.toString().endsWith(".java")).sorted().toList();
        }
    }

    private static String source(Path file) throws IOException {
        return JavaSourceText.withoutComments(Files.readString(file, StandardCharsets.UTF_8));
    }

    private static String relative(Path file) {
        return MAIN.relativize(file).toString().replace('\\', '/');
    }
}
