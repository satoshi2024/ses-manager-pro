package com.ses.service.impl;

import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 契約（{@code t_contract}）の INSERT が当たった一意の制約。{@code ContractServiceImpl#saveWithBusinessRules} が、採番の番号の衝突だけを
 * 再試行し、それ以外の一意の制約の衝突を原因ごとのエラーにするために使う（ENT-CONTRACT-NO）。
 * <p>
 * 一意の制約の名前は、原因の chain にある {@link SQLException} の文言から取り出す。
 * <ul>
 *   <li>MySQL: {@code Duplicate entry '<値>' for key 't_contract.<制約>'}（8.0.19 より前は表の名前が付かない）。値は利用者が入れた契約番号の
 *       ことがあり、引用符や {@code for key '...'} を含みうるので、文言の末尾の {@code for key '...'} だけを読む。</li>
 *   <li>H2: {@code "PUBLIC.<index> ON PUBLIC.T_CONTRACT(<列> NULLS FIRST) VALUES ( ... )"}。前に付く説明は JVM の locale で訳される
 *       （試験は ja_JP）ので読まない。index の説明は値より前にあるので、最初に現れた物だけを読む。列の一意（V1 の
 *       {@code contract_no VARCHAR(50) UNIQUE}）は H2 では index に名前が付かない（{@code CONSTRAINT_INDEX_*}）ので、列の名前でも見分ける。</li>
 * </ul>
 * Spring の例外や MyBatis の例外の文言は SQL の文（列の名前を含む）を含むので読まない。取り出せない時は {@link #UNKNOWN}（呼ぶ側は以前の
 * 振る舞い＝番号の衝突として扱う）。
 */
enum ContractUniqueKey {

    /** 契約番号（V1 の {@code contract_no} の列の UNIQUE。MySQL の index の名前は {@code contract_no}）。 */
    CONTRACT_NO,
    /** 注文明細（V1・V80・V81 の {@code uk_contract_order_line}。論理削除した行も含む DB 全体）。 */
    ORDER_LINE,
    /** 提案（V18 の {@code uk_contract_active_proposal}。論理削除していない行の {@code proposal_id}。DB 全体）。 */
    ACTIVE_PROPOSAL,
    /** 自動更新の元の契約（V18 の {@code uk_contract_active_renewal_source}。論理削除していない行の {@code renewed_from_contract_id}）。 */
    ACTIVE_RENEWAL_SOURCE,
    /** 取り出せない、または上のどれでもない（主キーなど）。 */
    UNKNOWN;

    private static final String TABLE = "t_contract";

    /** MySQL: 文言の末尾の {@code for key '...'}。 */
    private static final Pattern MYSQL_KEY = Pattern.compile("for key '([^']*)'\\s*$");

    /** H2: 最初に現れる {@code <schema>.<index> ON <schema>.<表>(<最初の列>}。識別子が引用符で囲まれる形も読む。 */
    private static final Pattern H2_INDEX = Pattern.compile(
            "(?:\"?\\w+\"?\\.)?\"?(\\w+)\"? ON (?:\"?\\w+\"?\\.)?\"?(\\w+)\"?\\(\"?(\\w+)");

    static ContractUniqueKey violatedBy(Throwable failure) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure; cause != null && visited.add(cause); cause = cause.getCause()) {
            if (cause instanceof SQLException && cause.getMessage() != null) {
                ContractUniqueKey key = fromDriverMessage(cause.getMessage());
                if (key != UNKNOWN) {
                    return key;
                }
            }
        }
        return UNKNOWN;
    }

    static ContractUniqueKey fromDriverMessage(String message) {
        Matcher mysql = MYSQL_KEY.matcher(message.strip());
        if (mysql.find()) {
            String key = mysql.group(1).toLowerCase(Locale.ROOT);
            int dot = key.lastIndexOf('.');
            if (dot >= 0 && !TABLE.equals(key.substring(0, dot))) {
                return UNKNOWN;
            }
            return byName(key.substring(dot + 1));
        }
        Matcher h2 = H2_INDEX.matcher(message);
        if (h2.find()) {
            if (!TABLE.equals(h2.group(2).toLowerCase(Locale.ROOT))) {
                return UNKNOWN;
            }
            ContractUniqueKey byIndex = byName(h2.group(1).toLowerCase(Locale.ROOT));
            return byIndex != UNKNOWN ? byIndex : byColumn(h2.group(3).toLowerCase(Locale.ROOT));
        }
        return UNKNOWN;
    }

    private static ContractUniqueKey byName(String name) {
        return switch (name) {
            case "contract_no" -> CONTRACT_NO;
            case "uk_contract_order_line" -> ORDER_LINE;
            case "uk_contract_active_proposal" -> ACTIVE_PROPOSAL;
            case "uk_contract_active_renewal_source" -> ACTIVE_RENEWAL_SOURCE;
            default -> UNKNOWN;
        };
    }

    private static ContractUniqueKey byColumn(String column) {
        return switch (column) {
            case "contract_no" -> CONTRACT_NO;
            case "order_line_id" -> ORDER_LINE;
            case "active_proposal_id" -> ACTIVE_PROPOSAL;
            case "active_renewed_from_contract_id" -> ACTIVE_RENEWAL_SOURCE;
            default -> UNKNOWN;
        };
    }
}
