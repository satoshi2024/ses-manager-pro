package com.ses.service.impl;

import com.ses.mapper.ExternalMappingMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

/** #1854 番号の採番と、#1853 削除した対応づけの作り直し。同時実行は GlReviewPostingMySqlTest で確かめる。 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class DocumentNumberSequenceTest {

    @Autowired private DocumentNumberSequence sequence;
    @Autowired private ExternalMappingMapper mappingMapper;
    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    void 登録済みの最大値の次から始まり種類と月ごとに分かれる() {
        assertThat(sequence.next(DocumentNumberSequence.QUOTATION, "209801", 0)).isEqualTo(1);
        assertThat(sequence.next(DocumentNumberSequence.QUOTATION, "209801", 1)).isEqualTo(2);
        assertThat(sequence.next(DocumentNumberSequence.SALES_ORDER, "209801", 41)).isEqualTo(42);
        assertThat(sequence.next(DocumentNumberSequence.QUOTATION, "209802", 0)).isEqualTo(1);
        // 採番の行より進んだ番号が登録されていたら、その次を使う
        assertThat(sequence.next(DocumentNumberSequence.QUOTATION, "209801", 9)).isEqualTo(10);
    }

    @Test
    void 対応づけは作り直しても何度でも削除できる() {
        for (int i = 0; i < 3; i++) {
            jdbcTemplate.update("INSERT INTO m_external_mapping (connection_id, object_type, internal_code, external_id, deleted_flag) "
                    + "VALUES (985301, 'ACCOUNT_ITEM', 'SALES', 'EXT-1', 0)");
            Long id = jdbcTemplate.queryForObject("SELECT id FROM m_external_mapping WHERE connection_id = 985301 "
                    + "AND deleted_flag = 0", Long.class);
            mappingMapper.purgeDeletedTwins(985301L, "ACCOUNT_ITEM", "SALES");
            assertThat(mappingMapper.deleteById(id)).isEqualTo(1);
        }
    }
}
