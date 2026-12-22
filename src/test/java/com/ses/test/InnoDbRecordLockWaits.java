package com.ses.test;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * performance_schemaのInnoDB record lock待機を、{@code LOCK_DATA}の値に依存せずに特定する実MySQL試験用helper。
 *
 * <p>背景（CI run 43337400941 shard 1 と seed 73854703259 の再現）：{@code data_locks.LOCK_DATA}は、InnoDBが対象pageを
 * latch待ちなしで参照できたときだけ鍵値を返し、そうでなければNULLになる（MySQL 8.0 reference manual の
 * {@code data_locks}表の説明では「pageがbuffer poolに無い場合はNULL」。実装はpageをtry-getで取得し、取得できなければNULL）。
 * 実際に待機WAITING・保持GRANTEDの両lockが{@code key=null}で観測された。鍵値の完全一致を待機確認の必須条件にすると、
 * 実際には待機しているのに確認できず期限切れになる非決定性が生じる。infimum/supremum疑似recordはpageを参照せず
 * 文字列が決まるため、この問題は無い。CI run 43457549091 shard 2 でも、{@code LOCK_DATA}の等値結合を条件にした
 * privacy試験が、待機中なのに待機辺を1件も観測できず（observed=[]）失敗した。
 *
 * <p>本helperは次の組合せで「同一recordでの待機」を確定する。
 * <ol>
 *   <li>構造：OBJECT_SCHEMA=DATABASE()・OBJECT_NAME・INDEX_NAME・LOCK_TYPE=RECORD・LOCK_MODE・LOCK_STATUS。</li>
 *   <li>接続対：{@code data_lock_waits}の両transactionを持つ接続が期待接続と一致し、互いに異なる。</li>
 *   <li>record同一性（blocker基準）：blockerが主キー等の一意条件で1行だけを{@code FOR UPDATE}（共有なら{@code FOR SHARE}）し、
 *       当該indexの行のrecord lock（排他ならX / X,REC_NOT_GAP。supremumのgap lockは数えない）をちょうど1件だけ保持して
 *       いることを毎回確認し、待機辺のblocking lockがそのlockであることを要求する。保持lockが1件なら、それは一意条件で
 *       選んだその行のlockである。</li>
 *   <li>record同一性（requester基準）：requesterが主キー一点のUPDATE/FK子insertである場合、InnoDBのtransactionが同時に
 *       待機するlockは1件だけなので、その待機lockは当該行である（呼出側の文の形で保証する）。</li>
 *   <li>鍵値：LOCK_DATAが見えている側は期待鍵（と相手側の見えている鍵）に一致しなければならない。誤った行の待機を
 *       証拠として受け入れない。NULLは「不可視」として扱い、1〜4で判定する。</li>
 * </ol>
 *
 * <p>page構造の変化（分割・再編成・統合）への備え。どの項目もtableが1pageに収まる間は起きにくく、先に実行した試験が残す
 * 削除行の数とpurgeの時刻で変わるため、偶発失敗になる（MySQL 8.4.13で再現。CI run 50945340705・50970648646）。
 * <ul>
 *   <li>record lockの{@code THREAD_ID}は所有者を示さない。InnoDBはrecord lockを作り直すことがあり、作り直されたlockは
 *       その処理をしたthread（purge threadなら{@code PROCESSLIST_ID}はNULL）を指す。所有transactionは変わらないため、
 *       接続は作り直されないTABLE lock（意図lock）から求める。</li>
 *   <li>lock IDはpage番号・heap番号を含むため変わる。取得済みのIDとは比較せず、毎回読み直して待機辺と照合する。</li>
 *   <li>page分割では行のlockがgap lockとして隣のpageのsupremumに引き継がれ、modeは{@code X}（共有なら{@code S}）になる。
 *       行のlock要求を待たせないため、行を数える判定からは除く。</li>
 * </ul>
 *
 * <p>importcenter・privacy・migration・report・trainingなどの実MySQL試験で共有するため、共通test packageに置く。
 */
public final class InnoDbRecordLockWaits {
    public static final Set<String> EXCLUSIVE_RECORD_MODES = Set.of("X", "X,REC_NOT_GAP");
    public static final Set<String> EXCLUSIVE_NON_GAP_MODE = Set.of("X,REC_NOT_GAP");
    /** supremum疑似recordの{@code LOCK_DATA}。pageを参照せず決まる文字列なので、NULLにならない。 */
    private static final String SUPREMUM = "supremum pseudo-record";

    /**
     * {@code data_lock_waits w}の両端の接続を{@code rth}（待っている側）・{@code bth}（待たせている側）の
     * {@code PROCESSLIST_ID}として結合するSQL断片。接続はtransactionのTABLE lockを作ったthreadから求める。
     * TABLE lockを複数持つtransactionでは同じ行が増えるため、呼出側は{@code DISTINCT}を付ける。
     */
    public static final String JOIN_WAIT_CONNECTIONS = """
            LEFT JOIN performance_schema.data_locks rtl ON rtl.ENGINE=w.ENGINE
              AND rtl.ENGINE_TRANSACTION_ID=w.REQUESTING_ENGINE_TRANSACTION_ID AND rtl.LOCK_TYPE='TABLE'
            LEFT JOIN performance_schema.threads rth ON rth.THREAD_ID=rtl.THREAD_ID
            LEFT JOIN performance_schema.data_locks btl ON btl.ENGINE=w.ENGINE
              AND btl.ENGINE_TRANSACTION_ID=w.BLOCKING_ENGINE_TRANSACTION_ID AND btl.LOCK_TYPE='TABLE'
            LEFT JOIN performance_schema.threads bth ON bth.THREAD_ID=btl.THREAD_ID
            """;

    private static final String EDGE_SELECT = """
            SELECT DISTINCT rth.PROCESSLIST_ID, bth.PROCESSLIST_ID,
                   req.ENGINE_LOCK_ID, req.OBJECT_NAME, req.INDEX_NAME, req.LOCK_TYPE, req.LOCK_MODE,
                   req.LOCK_STATUS, req.LOCK_DATA,
                   blk.ENGINE_LOCK_ID, blk.OBJECT_NAME, blk.INDEX_NAME, blk.LOCK_TYPE, blk.LOCK_MODE,
                   blk.LOCK_STATUS, blk.LOCK_DATA
            FROM performance_schema.data_lock_waits w
            JOIN performance_schema.data_locks req
              ON req.ENGINE=w.ENGINE AND req.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
            JOIN performance_schema.data_locks blk
              ON blk.ENGINE=w.ENGINE AND blk.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID
            """ + JOIN_WAIT_CONNECTIONS;

    private InnoDbRecordLockWaits() {
    }

    /** 接続のtransactionが持つRECORD lock。 */
    public record HeldLock(long connectionId, String lockId, String transactionId, String table, String index,
                           String mode, String lockData) { }

    /**
     * blocker基準の待機確認に使う基準lock。{@code expectedKey}は、見えている鍵値が満たすべき条件（null=条件なし。
     * その場合も見えている鍵どうしの一致は要求する）。{@code modes}は、読み直すときに数えるlockのmode。
     */
    public record PointLock(HeldLock lock, Predicate<String> expectedKey, Set<String> modes) {
        public long connectionId() { return lock.connectionId(); }
        public String table() { return lock.table(); }
        public String index() { return lock.index(); }
        public String lockData() { return lock.lockData(); }
    }

    /**
     * {@code data_lock_waits}の一辺（requesterのWAITING lock → blockerのlock。blockerのlockは通常GRANTEDだが、
     * 待機列で先行するrequesterのWAITING lockを指す辺もある）。
     */
    public record WaitEdge(long requesterConnectionId, long blockerConnectionId,
                           String requesterLockId, String requesterTable, String requesterIndex, String requesterType,
                           String requesterMode, String requesterStatus, String requesterData,
                           String blockerLockId, String blockerTable, String blockerIndex, String blockerType,
                           String blockerMode, String blockerStatus, String blockerData) {
        public String describe() {
            return "requester=" + requesterConnectionId + " " + requesterTable + "/" + requesterIndex + ","
                    + requesterType + "," + requesterMode + "," + requesterStatus + ",key=" + requesterData
                    + "; blocker=" + blockerConnectionId + " " + blockerTable + "/" + blockerIndex + ","
                    + blockerType + "," + blockerMode + "," + blockerStatus + ",key=" + blockerData;
        }
    }

    /** 各pollの前に呼ぶ確認（worker futureが期待より早く終わっていないか等）。 */
    @FunctionalInterface
    public interface PollCheck {
        void run() throws Exception;
    }

    /** 接続のtransactionが所有する、現在のschemaのRECORD lock（GRANTED）。table・index・modeを問わない。 */
    public static List<HeldLock> grantedRecordLocks(JdbcTemplate jdbc, long connectionId) {
        return recordLocksOf(jdbc, connectionId, true);
    }

    /** {@link #grantedRecordLocks(JdbcTemplate, long)}を、指定table・index・modeに絞ったもの（supremumを含む）。 */
    public static List<HeldLock> grantedRecordLocks(JdbcTemplate jdbc, long connectionId, String table, String index,
                                                    Set<String> modes) {
        return grantedRecordLocks(jdbc, connectionId).stream()
                .filter(lock -> table.equals(lock.table()) && index.equals(lock.index()) && modes.contains(lock.mode()))
                .toList();
    }

    /**
     * {@link #grantedRecordLocks(JdbcTemplate, long, String, String, Set)}から、supremum疑似recordのlockを除いたもの。
     * supremumのlockはgapだけを守り行のlock要求を待たせないため、「行のlockがちょうどN件」を数える判定はこちらを使う。
     */
    public static List<HeldLock> grantedRowLocks(JdbcTemplate jdbc, long connectionId, String table, String index,
                                                 Set<String> modes) {
        return grantedRecordLocks(jdbc, connectionId, table, index, modes).stream()
                .filter(lock -> !SUPREMUM.equals(lock.lockData()))
                .toList();
    }

    /** 接続のtransactionが所有する、現在のschemaのRECORD lock（WAITINGを含む全件）。 */
    public static List<HeldLock> recordLocks(JdbcTemplate jdbc, long connectionId) {
        return recordLocksOf(jdbc, connectionId, false);
    }

    private static List<HeldLock> recordLocksOf(JdbcTemplate jdbc, long connectionId, boolean grantedOnly) {
        return jdbc.query("""
                        SELECT DISTINCT dl.ENGINE_LOCK_ID, dl.ENGINE_TRANSACTION_ID, dl.OBJECT_NAME, dl.INDEX_NAME,
                               dl.LOCK_MODE, dl.LOCK_DATA
                        FROM performance_schema.data_locks tl
                        JOIN performance_schema.threads th ON th.THREAD_ID=tl.THREAD_ID
                        JOIN performance_schema.data_locks dl
                          ON dl.ENGINE=tl.ENGINE AND dl.ENGINE_TRANSACTION_ID=tl.ENGINE_TRANSACTION_ID
                        WHERE th.PROCESSLIST_ID=? AND tl.LOCK_TYPE='TABLE' AND dl.OBJECT_SCHEMA=DATABASE()
                          AND dl.LOCK_TYPE='RECORD' AND (?=0 OR dl.LOCK_STATUS='GRANTED')
                        """, (rs, row) -> new HeldLock(connectionId, rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6)),
                connectionId, grantedOnly ? 1 : 0);
    }

    /** requester（null=任意）からblockerへの、指定table・indexのrecord lock待機辺。 */
    public static List<WaitEdge> waitEdges(JdbcTemplate jdbc, Long requesterConnectionId, long blockerConnectionId,
                                           String table, String index) {
        long requesterFilter = requesterConnectionId == null ? 0L : requesterConnectionId;
        return queryEdges(jdbc, """
                        WHERE (?=0 OR rth.PROCESSLIST_ID=?) AND bth.PROCESSLIST_ID=?
                          AND req.OBJECT_SCHEMA=DATABASE() AND req.OBJECT_NAME=? AND req.INDEX_NAME=?
                          AND blk.OBJECT_SCHEMA=DATABASE() AND blk.OBJECT_NAME=? AND blk.INDEX_NAME=?
                        """, requesterFilter, requesterFilter, blockerConnectionId, table, index, table, index);
    }

    private static List<WaitEdge> queryEdges(JdbcTemplate jdbc, String condition, Object... args) {
        return jdbc.query(EDGE_SELECT + condition,
                (rs, row) -> new WaitEdge(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9),
                        rs.getString(10), rs.getString(11), rs.getString(12), rs.getString(13), rs.getString(14),
                        rs.getString(15), rs.getString(16)),
                args);
    }

    /**
     * transactionが<b>所有する</b>RECORD lock（GRANTED）を返す。{@code data_locks.THREAD_ID} は使わない
     * （{@code connectionId} は戻り値に記録するだけ）。{@code transactionId} は {@link #transactionIdOf} で求める。
     *
     * <p>InnoDBはpageの分割・再編成・統合でrecord lockの構造を作り直すことがあり、作り直されたlockの{@code THREAD_ID}は
     * その処理をしたthreadになる。purge threadがpageを統合した後は、保持中も待機中もrecord lockがpurge thread
     * （{@code PROCESSLIST_ID}はNULL）を指し、接続IDで絞る結合は1件も返さない（MySQL 8.4.13で再現。CI run 50970648646の
     * 診断も同じ形）。所有transaction（{@code ENGINE_TRANSACTION_ID}）は変わらない。</p>
     */
    public static List<HeldLock> grantedRecordLocksOwnedBy(JdbcTemplate jdbc, long connectionId, long transactionId,
                                                           String table, String index, Set<String> modes) {
        return jdbc.query("""
                        SELECT dl.ENGINE_LOCK_ID, dl.ENGINE_TRANSACTION_ID, dl.OBJECT_NAME, dl.INDEX_NAME,
                               dl.LOCK_MODE, dl.LOCK_DATA
                        FROM performance_schema.data_locks dl
                        WHERE dl.ENGINE_TRANSACTION_ID=? AND dl.OBJECT_SCHEMA=DATABASE() AND dl.OBJECT_NAME=?
                          AND dl.INDEX_NAME=? AND dl.LOCK_TYPE='RECORD' AND dl.LOCK_STATUS='GRANTED'
                        """, (rs, row) -> new HeldLock(connectionId, rs.getString(1), rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6)),
                transactionId, table, index).stream().filter(lock -> modes.contains(lock.mode())).toList();
    }

    /**
     * 主キー等の一意条件で1行だけをUPDATE/{@code FOR UPDATE}したblockerの、その行のlockを所有transaction基準で返す。
     * 数えるのはrecordだけの排他lock（{@code X,REC_NOT_GAP}。一意条件で一致した行に取るlock）とする。pageの分割や
     * purgeがあると、同じtransactionにgap lockが引き継がれる（隣のpageのsupremum pseudo-recordの{@code X}、対象行の
     * {@code X,GAP}）。gap lockは行lockの要求を待たせないため数えない。数える条件に合うlockが1件でない、または
     * 見えている鍵値が期待と違う場合は失敗させる。
     */
    public static PointLock requireSingleRowLockOwnedBy(JdbcTemplate jdbc, long blockerConnectionId, String table,
                                                        String index, Predicate<String> expectedKey, String label)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        Long transactionId = null;
        List<HeldLock> held = List.of();
        while (System.nanoTime() < deadline) {
            transactionId = transactionIdOf(jdbc, blockerConnectionId);
            held = transactionId == null ? List.of() : grantedRecordLocksOwnedBy(jdbc, blockerConnectionId,
                    transactionId, table, index, EXCLUSIVE_NON_GAP_MODE);
            if (held.size() == 1) {
                HeldLock lock = held.get(0);
                if (!keyVisibleAndMatches(lock.lockData(), expectedKey)) {
                    throw new AssertionError(label + "のblockerが期待と異なる行をlockしています: key=" + lock.lockData());
                }
                return new PointLock(lock, expectedKey, EXCLUSIVE_NON_GAP_MODE);
            }
            if (held.size() > 1) break;
            Thread.sleep(25);
        }
        throw new AssertionError(label + "のblockerが" + table + "/" + index
                + "の行の排他lockをちょうど1件保持していることを確認できませんでした: count=" + held.size()
                + " transactionId=" + transactionId);
    }

    /**
     * blocker接続のtransactionが所有するlockへの、別transactionからの待機辺（{@code index}がnullならtable内の全index）。
     * {@code information_schema.innodb_trx}も{@code LOCK_DATA}も使わない。
     */
    public static List<WaitEdge> waitEdgesOwnedBy(JdbcTemplate jdbc, long blockerConnectionId, String table,
                                                  String index) {
        return queryEdges(jdbc, """
                        WHERE bth.PROCESSLIST_ID=? AND w.REQUESTING_ENGINE_TRANSACTION_ID<>w.BLOCKING_ENGINE_TRANSACTION_ID
                          AND req.OBJECT_SCHEMA=DATABASE() AND req.OBJECT_NAME=?
                          AND blk.OBJECT_SCHEMA=DATABASE() AND blk.OBJECT_NAME=?
                          AND (? IS NULL OR (req.INDEX_NAME=? AND blk.INDEX_NAME=?))
                        """, blockerConnectionId, table, table, index, index, index);
    }

    /**
     * 接続のtransactionのENGINE_TRANSACTION_ID。その接続自身が作ったTABLE lock（意図lock）から求める。
     * transactionが無い・lockを持たない・複数に見える場合はnull。
     */
    public static Long transactionIdOf(JdbcTemplate jdbc, long connectionId) {
        List<Long> ids = jdbc.queryForList("""
                        SELECT DISTINCT dl.ENGINE_TRANSACTION_ID
                        FROM performance_schema.data_locks dl
                        JOIN performance_schema.threads th ON th.THREAD_ID=dl.THREAD_ID
                        WHERE th.PROCESSLIST_ID=? AND dl.LOCK_TYPE='TABLE'
                        """, Long.class, connectionId);
        return ids.size() == 1 ? ids.get(0) : null;
    }

    /**
     * 待機を確認できなかったときの切り分け材料（{@link WaitVisibility#explain()} で文にする）。
     * 「権限不足で見えない」と「本当にInnoDBのlock待機が無い」を区別するため、現在のuser・PROCESS権限・
     * performance_schemaのlock表の可読性・blockerのtransaction・待機中lockの件数・blockerへの待機辺の件数・
     * 実行中の他sessionの状態を集める。ここで失敗しても例外は投げない。
     */
    public static WaitVisibility inspectVisibility(JdbcTemplate jdbc, long blockerConnectionId) {
        String user = quietly(() -> jdbc.queryForObject("SELECT CURRENT_USER()", String.class), "?");
        Integer process = quietly(() -> jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.USER_PRIVILEGES
                WHERE PRIVILEGE_TYPE IN ('PROCESS', 'SUPER')
                  AND GRANTEE = CONCAT('''', SUBSTRING_INDEX(CURRENT_USER(), '@', 1), '''@''',
                                       SUBSTRING_INDEX(CURRENT_USER(), '@', -1), '''')
                """, Integer.class), null);
        Integer waiting = quietly(() -> jdbc.queryForObject(
                "SELECT COUNT(*) FROM performance_schema.data_locks WHERE LOCK_STATUS='WAITING'", Integer.class), null);
        boolean readable = waiting != null;
        Long blockerTransaction = readable ? quietly(() -> transactionIdOf(jdbc, blockerConnectionId), null) : null;
        Integer edges = blockerTransaction == null ? Integer.valueOf(0) : quietly(() -> jdbc.queryForObject(
                "SELECT COUNT(*) FROM performance_schema.data_lock_waits WHERE BLOCKING_ENGINE_TRANSACTION_ID=?",
                Integer.class, blockerTransaction), 0);
        List<String> sessions = quietly(() -> jdbc.query("""
                        SELECT PROCESSLIST_ID, PROCESSLIST_STATE, PROCESSLIST_TIME, LEFT(PROCESSLIST_INFO, 60)
                        FROM performance_schema.threads
                        WHERE PROCESSLIST_COMMAND='Query' AND PROCESSLIST_ID IS NOT NULL
                          AND PROCESSLIST_ID<>CONNECTION_ID()
                        """, (rs, row) -> "id=" + rs.getLong(1) + ",state=" + rs.getString(2) + ",time="
                        + rs.getLong(3) + "s,sql=" + rs.getString(4)), List.of());
        return new WaitVisibility(user, process != null && process > 0, readable, blockerTransaction,
                waiting == null ? 0 : waiting, edges == null ? 0 : edges, sessions);
    }

    /** 待機を確認できなかった理由の切り分け（DBに依存しない純関数部分。{@code InnoDbRecordLockWaitsTest} が固定する）。 */
    public record WaitVisibility(String currentUser, boolean processPrivilege, boolean performanceSchemaReadable,
                                 Long blockerTransactionId, int waitingLocks, int edgesToBlocker,
                                 List<String> runningSessions) {
        public WaitVisibility {
            runningSessions = runningSessions == null ? List.of() : List.copyOf(runningSessions);
        }

        public String explain() {
            if (!performanceSchemaReadable) {
                return "権限不足: performance_schemaのlock表を読めない（user=" + currentUser + "）";
            }
            if (!processPrivilege) {
                return "権限不足の可能性: PROCESS権限が無く他sessionの状態を確認できない（user=" + currentUser + "）。"
                        + sessions();
            }
            if (blockerTransactionId == null) {
                return "blockerのtransactionが見えない（lockを持っていない、または終了済み。user=" + currentUser + "）。"
                        + sessions();
            }
            if (waitingLocks == 0) {
                return "InnoDBのlock待機なし（待機中のlock=0件、blocker trx=" + blockerTransactionId + "）。"
                        + sessions();
            }
            if (edgesToBlocker == 0) {
                return "待機中のlockはあるがblockerのlockを待っていない（待機中のlock=" + waitingLocks + "件）。"
                        + sessions();
            }
            return "blockerへの待機辺あり（" + edgesToBlocker + "件）。table・indexの条件が一致していない。" + sessions();
        }

        private String sessions() {
            return runningSessions.isEmpty() ? "実行中の他session: なし"
                    : "実行中の他session: " + String.join(" / ", runningSessions);
        }
    }

    @FunctionalInterface
    private interface Query<T> {
        T run();
    }

    private static <T> T quietly(Query<T> query, T fallback) {
        try {
            return query.run();
        } catch (RuntimeException failure) {
            return fallback;
        }
    }

    /**
     * 指定table・index上の全record lock待機辺（requester・blockerを限定しない）。待機列に並ぶ複数requesterの
     * 待機graphを辿る試験が使う。LOCK_DATAでは結合・絞込みしない。
     */
    public static List<WaitEdge> waitEdgesOnIndex(JdbcTemplate jdbc, String table, String index) {
        return queryEdges(jdbc, """
                        WHERE req.OBJECT_SCHEMA=DATABASE() AND req.OBJECT_NAME=? AND req.INDEX_NAME=?
                          AND blk.OBJECT_SCHEMA=DATABASE() AND blk.OBJECT_NAME=? AND blk.INDEX_NAME=?
                        """, table, index, table, index);
    }

    /**
     * blockerが一意条件で1行だけを排他lockしたことを確認し、その保持lockを返す。行のlockが1件でない、または見えている
     * 鍵値が期待と違う場合は対象行を特定できないため失敗させる（lockは同期的に作られるが念のため短く待つ）。
     */
    public static PointLock requireSinglePointLock(JdbcTemplate jdbc, long blockerConnectionId, String table,
                                                   String index, Predicate<String> expectedKey, String label)
            throws InterruptedException {
        return requireSinglePointLock(jdbc, blockerConnectionId, table, index, EXCLUSIVE_RECORD_MODES, expectedKey,
                label);
    }

    /** {@link #requireSinglePointLock}の、数えるlockのmodeを指定する形（{@code FOR SHARE}の共有lockを基準にする場合）。 */
    public static PointLock requireSinglePointLock(JdbcTemplate jdbc, long blockerConnectionId, String table,
                                                   String index, Set<String> modes, Predicate<String> expectedKey,
                                                   String label) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        List<HeldLock> held = List.of();
        while (System.nanoTime() < deadline) {
            held = grantedRowLocks(jdbc, blockerConnectionId, table, index, modes);
            if (held.size() == 1) {
                HeldLock lock = held.get(0);
                if (!keyVisibleAndMatches(lock.lockData(), expectedKey)) {
                    throw new AssertionError(label + "のblockerが期待と異なる行をlockしています: key=" + lock.lockData());
                }
                return new PointLock(lock, expectedKey, modes);
            }
            if (held.size() > 1) break;
            Thread.sleep(25);
        }
        throw new AssertionError(label + "のblockerが" + table + "/" + index + "の行のlock（" + modes
                + "）をちょうど1件保持していることを確認できませんでした: count=" + held.size() + " "
                + describeWaitsForBlocker(jdbc, blockerConnectionId));
    }

    /**
     * 基準lockを今の状態で取り直す。行のlockが1件でない場合や、見えている鍵値が基準と違う場合は空。
     * lock IDはpageの分割・統合で変わるため取得済みのIDとは比較せず、待機辺は返したlockのIDと照合する。
     */
    public static Optional<HeldLock> currentPointLock(JdbcTemplate jdbc, PointLock anchor) {
        List<HeldLock> held = grantedRowLocks(jdbc, anchor.connectionId(), anchor.table(), anchor.index(),
                anchor.modes());
        if (held.size() != 1) {
            return Optional.empty();
        }
        HeldLock current = held.get(0);
        boolean changedRecord = current.lockData() != null && anchor.lockData() != null
                && !current.lockData().equals(anchor.lockData());
        return changedRecord || !keyVisibleAndMatches(current.lockData(), anchor.expectedKey())
                ? Optional.empty() : Optional.of(current);
    }

    /**
     * blocker基準の待機を待つ。毎poll、blockerが当該indexの行のlockを1件だけ保持し、待機辺のblocking lockが
     * そのlockであることを確認する（lock IDはpage再編成で変わり得るため、取得済みIDの固定比較はしない）。
     */
    public static WaitEdge awaitBlockerAnchoredWait(JdbcTemplate jdbc, PointLock anchor,
                                                    Supplier<Long> expectedRequester, Set<String> requestModes,
                                                    Set<String> blockerModes, long timeoutMillis,
                                                    PollCheck beforeEachPoll, String label) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            beforeEachPoll.run();
            Long requester = expectedRequester == null ? null : expectedRequester.get();
            if (expectedRequester == null || requester != null) {
                List<WaitEdge> anchored = blockerAnchoredWaits(jdbc, anchor, requester, requestModes, blockerModes);
                if (!anchored.isEmpty()) {
                    return anchored.get(0);
                }
            }
            Thread.sleep(25);
        }
        beforeEachPoll.run();
        throw new AssertionError(label + "の対象record lock待機を確認できませんでした: "
                + describeWaitsForBlocker(jdbc, anchor.connectionId()));
    }

    /**
     * blocker基準の待機を1回だけ確認し、条件を満たす待機辺を返す（空=未確認）。独自のpoll loopと診断を持つ呼出側も使う。
     * blockerが当該indexの行のlockを今も1件だけ保持し（見えている鍵値は期待と一致）、requester（null=任意）から
     * の待機辺のblocking lockがそのlockである辺だけを返す。
     */
    public static List<WaitEdge> blockerAnchoredWaits(JdbcTemplate jdbc, PointLock anchor, Long requesterConnectionId,
                                                      Set<String> requestModes, Set<String> blockerModes) {
        Predicate<String> expectedKey = anchor.expectedKey();
        Optional<HeldLock> held = currentPointLock(jdbc, anchor);
        if (held.isEmpty()) {
            return List.of();
        }
        HeldLock current = held.get();
        List<WaitEdge> anchored = new ArrayList<>();
        for (WaitEdge edge : waitEdges(jdbc, requesterConnectionId, anchor.connectionId(), anchor.table(),
                anchor.index())) {
            if (Objects.equals(edge.blockerLockId(), current.lockId())
                    && structurallyMatches(edge, requestModes, blockerModes)
                    && keysConsistent(edge, expectedKey, anchor.lockData(), current.lockData())) {
                anchored.add(edge);
            }
        }
        return anchored;
    }

    /**
     * requesterの待機をlock IDで辿り、holderが保持する対象行の排他lock（{@code holderLockId}）へ到達するか。
     * 待機列に複数requesterが並ぶ場合に使う（{@code waits}は呼出側が構造・鍵値で絞った同一table・index上の辺）。
     *
     * <p>record lockの待機辺は同一recordのlock同士にしか生じず、transactionが同時に待つlockは1件だけである。そのため
     * 辺のblocking lockが他requesterのWAITING lock（待機列で先行する要求）なら、そのlockを起点に辿り続けてよい。
     * holderへの辺は、holderの単一排他lockを指す場合だけ到達とする。他接続のGRANTED lockで行き止まる経路や、holderの
     * 別lockを指す辺は、対象行での待機の証拠にしない。
     */
    public static boolean reachesHolder(List<WaitEdge> waits, long requesterConnectionId, long holderConnectionId,
                                        String holderLockId) {
        Set<String> visited = new HashSet<>();
        ArrayDeque<String> pending = new ArrayDeque<>();
        for (WaitEdge wait : waits) {
            if (wait.requesterConnectionId() == requesterConnectionId && wait.requesterLockId() != null) {
                pending.addLast(wait.requesterLockId());
            }
        }
        while (!pending.isEmpty()) {
            String waitingLockId = pending.removeFirst();
            if (!visited.add(waitingLockId)) continue;
            for (WaitEdge wait : waits) {
                if (!waitingLockId.equals(wait.requesterLockId())) continue;
                if (wait.blockerConnectionId() == holderConnectionId) {
                    if (holderLockId != null && holderLockId.equals(wait.blockerLockId())) return true;
                } else if (wait.blockerLockId() != null) {
                    pending.addLast(wait.blockerLockId());
                }
            }
        }
        return false;
    }

    /**
     * requester基準の待機を待つ。requesterの文が主キー一点（または単一行FK）であることは呼出側が保証する。
     * requester・blockerの接続IDが揃うまでは問い合わせない。
     */
    public static WaitEdge awaitRequesterAnchoredWait(JdbcTemplate jdbc, Supplier<Long> requester,
                                                      Supplier<Long> blocker, String table, String index,
                                                      Set<String> requestModes, Set<String> blockerModes,
                                                      Predicate<String> expectedKey, long timeoutMillis,
                                                      PollCheck beforeEachPoll, String label)
            throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            beforeEachPoll.run();
            Long requesterId = requester.get();
            Long blockerId = blocker.get();
            if (requesterId != null && blockerId != null && !requesterId.equals(blockerId)) {
                for (WaitEdge edge : waitEdges(jdbc, requesterId, blockerId, table, index)) {
                    if (structurallyMatches(edge, requestModes, blockerModes)
                            && keysConsistent(edge, expectedKey, null, null)) {
                        return edge;
                    }
                }
            }
            Thread.sleep(25);
        }
        beforeEachPoll.run();
        Long blockerId = blocker.get();
        throw new AssertionError(label + "の対象record lock待機を確認できませんでした: requester=" + requester.get()
                + " blocker=" + blockerId + "; "
                + (blockerId == null ? "blocker connection id未取得" : describeWaitsForBlocker(jdbc, blockerId)));
    }

    /** 見えている鍵値が期待に合うか。NULL（不可視）と期待なしは合格とする。 */
    public static boolean keyVisibleAndMatches(String lockData, Predicate<String> expectedKey) {
        return lockData == null || expectedKey == null || expectedKey.test(lockData);
    }

    /** LOCK_DATAの単純な数値主キー（例 {@code 123}）が期待値と一致するか。 */
    public static Predicate<String> primaryKey(long id) {
        String expected = Long.toString(id);
        return lockData -> expected.equals(unquote(lockData.trim()));
    }

    /**
     * 複合主キーのLOCK_DATA（例 {@code 'tenant-a', 'subject-b'}。列値は「, 」区切りで、文字列は引用符付き）が、
     * 期待する列値の並びと完全に一致するか。列数・列順・どれか1列の違いはすべて不一致とする。区切りと衝突する
     * 「,」や引用符を含む期待値は誤照合の余地があるため受け付けない。
     */
    public static Predicate<String> compositeKey(String... expectedValues) {
        List<String> expected = List.of(expectedValues);
        for (String value : expected) {
            if (value.isEmpty() || value.contains(",") || value.contains("'")) {
                throw new IllegalArgumentException("LOCK_DATAの区切りと衝突する鍵値は照合できません: " + value);
            }
        }
        return lockData -> {
            String[] parts = lockData.split(",", -1);
            if (parts.length != expected.size()) return false;
            for (int i = 0; i < parts.length; i++) {
                if (!expected.get(i).equals(unquote(parts[i].trim()))) return false;
            }
            return true;
        };
    }

    public static String unquote(String value) {
        if (value.length() >= 2 && value.startsWith("'") && value.endsWith("'")) {
            return value.substring(1, value.length() - 1).replace("''", "'");
        }
        return value;
    }

    /** 失敗時の診断。blockerを待っている全辺を、鍵値（NULLを含む）とともに列挙する。 */
    public static String describeWaitsForBlocker(JdbcTemplate jdbc, long blockerConnectionId) {
        try {
            List<String> details = new ArrayList<>();
            for (WaitEdge edge : queryEdges(jdbc, "WHERE bth.PROCESSLIST_ID=?", blockerConnectionId)) {
                details.add(edge.describe());
            }
            for (HeldLock lock : grantedRecordLocks(jdbc, blockerConnectionId)) {
                details.add("held " + lock.table() + "/" + lock.index() + "," + lock.mode() + ",key=" + lock.lockData());
            }
            return details.isEmpty() ? "blocker=" + blockerConnectionId + "の待機辺・保持lockなし" : details.toString();
        } catch (RuntimeException failure) {
            return "待機診断の取得に失敗しました: " + failure.getClass().getSimpleName();
        }
    }

    private static boolean structurallyMatches(WaitEdge edge, Set<String> requestModes, Set<String> blockerModes) {
        return edge.requesterConnectionId() != edge.blockerConnectionId()
                && "RECORD".equals(edge.requesterType()) && "WAITING".equals(edge.requesterStatus())
                && requestModes.contains(edge.requesterMode())
                && "RECORD".equals(edge.blockerType()) && "GRANTED".equals(edge.blockerStatus())
                && blockerModes.contains(edge.blockerMode())
                && Objects.equals(edge.requesterTable(), edge.blockerTable())
                && Objects.equals(edge.requesterIndex(), edge.blockerIndex());
    }

    /** 見えている鍵値どうし・期待鍵の間に矛盾が無いこと。NULLは比較から外す。 */
    private static boolean keysConsistent(WaitEdge edge, Predicate<String> expectedKey, String anchorKey,
                                          String currentKey) {
        List<String> visible = new ArrayList<>();
        for (String key : new String[]{edge.requesterData(), edge.blockerData(), anchorKey, currentKey}) {
            if (key == null) continue;
            if (expectedKey != null && !expectedKey.test(key)) return false;
            visible.add(key);
        }
        return visible.stream().distinct().count() <= 1;
    }
}
