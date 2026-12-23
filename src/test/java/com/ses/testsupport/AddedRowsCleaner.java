package com.ses.testsupport;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * commit が要るため {@code @Transactional} にできない試験が、共有H2に足した行だけを消す。
 * 作った時点の各表の最大IDを覚え、{@link #clean()} でそれより後の行を渡した順に消す（子の表を先に渡す）。
 */
public final class AddedRowsCleaner {

    private final JdbcTemplate jdbc;
    private final Map<String, Long> before = new LinkedHashMap<>();

    public AddedRowsCleaner(JdbcTemplate jdbc, String... tables) {
        this.jdbc = jdbc;
        for (String table : tables) {
            before.put(table, jdbc.queryForObject("SELECT COALESCE(MAX(id), 0) FROM " + table, Long.class));
        }
    }

    public void clean() {
        before.forEach((table, id) -> jdbc.update("DELETE FROM " + table + " WHERE id > ?", id));
    }
}
