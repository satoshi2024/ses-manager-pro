package com.ses.service.lifecycle;

import com.ses.common.exception.BusinessException;
import com.ses.dto.lifecycle.LifecycleEvidenceDocumentDto;
import com.ses.entity.Document;
import com.ses.entity.DocumentVersion;
import com.ses.entity.Engineer;
import com.ses.entity.LifecycleCase;
import com.ses.entity.LifecycleTask;
import com.ses.entity.SysUser;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.LifecycleCaseMapper;
import com.ses.mapper.LifecycleTaskMapper;
import com.ses.service.DocumentService;
import com.ses.service.lifecycle.impl.LifecycleTaskServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

/**
 * #502: 証跡書類の候補は本人の登録済み書類だけに絞り、CLEAN版が無い書類と
 * 文書ACLを通らない書類を出さないこと、他要員の候補は404になることの回帰テスト。
 */
@ExtendWith(MockitoExtension.class)
class MyLifecycleEvidenceDocumentsIssue502Test {

    @Mock private LifecycleTaskMapper taskMapper;
    @Mock private LifecycleCaseMapper caseMapper;
    @Mock private EngineerMapper engineerMapper;
    @Mock private LifecycleScopeService scopeService;
    @Mock private DocumentMapper documentMapper;
    @Mock private DocumentLinkMapper documentLinkMapper;
    @Mock private DocumentVersionMapper documentVersionMapper;
    @Mock private ObjectProvider<DocumentService> documentServiceProvider;
    @Mock private DocumentService documentService;

    @InjectMocks
    private LifecycleTaskServiceImpl service;

    private final SysUser user = new SysUser();

    private Document document(long id, String title) {
        Document document = new Document();
        document.setId(id);
        document.setTenantId("default");
        document.setTitle(title);
        document.setDocumentNo("DOC-" + id);
        return document;
    }

    @BeforeEach
    void setUp() {
        LifecycleTask task = new LifecycleTask();
        task.setId(5L);
        task.setCaseId(9L);
        LifecycleCase lcCase = new LifecycleCase();
        lcCase.setId(9L);
        lcCase.setEngineerId(7L);
        Engineer engineer = new Engineer();
        engineer.setId(7L);
        when(scopeService.requireTenant(user)).thenReturn("default");
        when(taskMapper.selectByIdAndTenant(5L, "default")).thenReturn(task);
        when(caseMapper.selectByIdAndTenant(9L, "default")).thenReturn(lcCase);
        when(engineerMapper.selectOne(any())).thenReturn(engineer);
    }

    @Test
    void 本人のCLEAN版あり書類だけを候補にする() {
        Document clean = document(1L, "住民票");
        Document noClean = document(2L, "検査待ち書類");
        Document aclDenied = document(3L, "閲覧不可書類");
        when(documentLinkMapper.findDocumentIdsByTargetForTenant("default", "ENGINEER", 7L))
                .thenReturn(List.of(1L, 2L, 3L));
        when(documentMapper.selectList(any())).thenReturn(List.of(clean, noClean, aclDenied));
        DocumentVersion v1 = new DocumentVersion();
        v1.setDocumentId(1L);
        DocumentVersion v3 = new DocumentVersion();
        v3.setDocumentId(3L);
        when(documentVersionMapper.selectList(any())).thenReturn(List.of(v1, v3));
        when(documentServiceProvider.getIfAvailable()).thenReturn(documentService);
        doAnswer(invocation -> {
            if (invocation.getArgument(0) == aclDenied) {
                throw BusinessException.of(403, "error.forbidden");
            }
            return null;
        }).when(documentService).assertDocumentAccessAllowed(any(Document.class));

        List<LifecycleEvidenceDocumentDto> result = service.listEvidenceDocuments(5L, 7L, user);

        assertEquals(1, result.size());
        assertEquals("住民票", result.get(0).getTitle());
        assertEquals("DOC-1", result.get(0).getDocumentNo());
    }

    @Test
    void 他要員の書類候補は404になる() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.listEvidenceDocuments(5L, 99L, user));
        assertEquals(404, e.getCode());
    }
}
