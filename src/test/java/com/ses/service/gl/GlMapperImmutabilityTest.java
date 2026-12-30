package com.ses.service.gl;

import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.entity.gl.GlEntry;
import com.ses.entity.gl.GlLine;
import com.ses.entity.gl.GlMasterHistory;
import com.ses.entity.gl.GlPeriodEvent;
import com.ses.entity.gl.GlStatement;
import com.ses.mapper.gl.GlAuditExportMapper;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.mapper.gl.GlLineMapper;
import com.ses.mapper.gl.GlMasterHistoryMapper;
import com.ses.mapper.gl.GlPeriodEventMapper;
import com.ses.mapper.gl.GlStatementMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 会計帳簿の追記専用5表が mapper 層で UPDATE / DELETE を拒否することを検証する。 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class GlMapperImmutabilityTest {

    @Autowired private GlMasterHistoryMapper historyMapper;
    @Autowired private GlEntryMapper entryMapper;
    @Autowired private GlLineMapper lineMapper;
    @Autowired private GlPeriodEventMapper eventMapper;
    @Autowired private GlStatementMapper statementMapper;
    @Autowired private GlAuditExportMapper auditExportMapper;
    @Autowired private com.ses.mapper.gl.GlEtaxExportMapper etaxExportMapper;
    @Autowired private com.ses.mapper.gl.EltaxAssetExportMapper eltaxAssetExportMapper;
    @Autowired private com.ses.mapper.gl.EltaxAssetExportLineMapper eltaxAssetExportLineMapper;
    @Autowired private com.ses.mapper.gl.GlSwitchEventMapper switchEventMapper;

    @Test
    void 追記専用mapperはAppendOnlyMapperを継承し更新と削除を拒否する() {
        assertThat(historyMapper).isInstanceOf(AppendOnlyMapper.class);
        assertThat(entryMapper).isInstanceOf(AppendOnlyMapper.class);
        assertThat(lineMapper).isInstanceOf(AppendOnlyMapper.class);
        assertThat(eventMapper).isInstanceOf(AppendOnlyMapper.class);
        assertThat(statementMapper).isInstanceOf(AppendOnlyMapper.class);
        assertThat(auditExportMapper).isInstanceOf(AppendOnlyMapper.class);
        assertThat(etaxExportMapper).isInstanceOf(AppendOnlyMapper.class);
        assertThatThrownBy(() -> etaxExportMapper.updateById(new com.ses.entity.gl.GlEtaxExport()))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> etaxExportMapper.deleteById(1L))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(eltaxAssetExportMapper).isInstanceOf(AppendOnlyMapper.class);
        assertThat(eltaxAssetExportLineMapper).isInstanceOf(AppendOnlyMapper.class);
        assertThatThrownBy(() -> eltaxAssetExportMapper.updateById(new com.ses.entity.gl.EltaxAssetExport()))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> eltaxAssetExportMapper.deleteById(1L))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> eltaxAssetExportLineMapper.updateById(new com.ses.entity.gl.EltaxAssetExportLine()))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> eltaxAssetExportLineMapper.deleteById(1L))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> auditExportMapper.updateById(new com.ses.entity.gl.GlAuditExport()))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> auditExportMapper.deleteById(1L))
                .isInstanceOf(UnsupportedOperationException.class);

        assertThatThrownBy(() -> historyMapper.updateById(new GlMasterHistory()))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> historyMapper.deleteById(1L))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> entryMapper.updateById(new GlEntry()))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> entryMapper.deleteById(1L))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> lineMapper.updateById(new GlLine()))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> lineMapper.deleteById(1L))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> eventMapper.updateById(new GlPeriodEvent()))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> eventMapper.deleteById(1L))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> statementMapper.updateById(new GlStatement()))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> statementMapper.deleteById(1L))
                .isInstanceOf(UnsupportedOperationException.class);
        // 段8（#1574切り替え部分）: 切り替え履歴も追記専用
        assertThat(switchEventMapper).isInstanceOf(AppendOnlyMapper.class);
        assertThatThrownBy(() -> switchEventMapper.updateById(new com.ses.entity.gl.GlSwitchEvent()))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> switchEventMapper.deleteById(1L))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
