package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Asset;
import com.ses.mapper.AssetAssignmentMapper;
import com.ses.mapper.AssetMapper;
import com.ses.service.AssetEventService;
import com.ses.service.AssetLostIncidentService;
import com.ses.service.AssetScopeService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** #1162: 二度押し・同時登録で一意制約に当たっても500にせず重複エラーにする。 */
@ExtendWith(MockitoExtension.class)
class AssetServiceImplDuplicateTest {

    @Mock
    private AssetMapper assetMapper;
    @Mock
    private AssetAssignmentMapper assetAssignmentMapper;
    @Mock
    private AssetEventService assetEventService;
    @Mock
    private AssetLostIncidentService assetLostIncidentService;
    @Mock
    private AssetAssigneeNameResolver assigneeNameResolver;
    @Mock
    private AssetScopeService assetScopeService;

    @InjectMocks
    private AssetServiceImpl assetService;

    @Test
    void 新規登録の同時実行でタグ重複になっても400の重複エラーになる() {
        Asset asset = new Asset();
        asset.setAssetTag("AST-DUP-1");
        asset.setAssetName("ThinkPad");
        asset.setCategory("PC");
        // 事前確認では未登録（もう一方の登録がまだ見えない）、INSERTで一意制約に当たる
        when(assetMapper.selectOne(any())).thenReturn(null);
        when(assetMapper.insert(any(Asset.class)))
                .thenThrow(new DuplicateKeyException("Duplicate entry 'AST-DUP-1'"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> assetService.createAsset(asset, 1L));
        assertEquals(400, ex.getCode());
        assertEquals("error.asset.assetTagDuplicate", ex.getMessageKey());
    }
}
