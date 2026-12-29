package com.ses.service.gl.impl;

import com.ses.mapper.gl.GlEntryAttachmentMapper;
import com.ses.service.FileReferenceProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.Set;

/**
 * 会計仕訳の証憑添付ファイルと銀行明細CSVの元fileを孤児清掃バッチから保護するプロバイダー。
 */
@Service
@RequiredArgsConstructor
public class GlEvidenceFileReferenceProvider implements FileReferenceProvider {

    private final GlEntryAttachmentMapper attachmentMapper;

    /** 銀行明細CSVの元file（#1573）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.gl.BankStatementImportMapper bankStatementImportMapper;

    @Override
    public Set<String> referencedFileNames() {
        Set<String> refs = new HashSet<>();
        for (String name : attachmentMapper.selectAllStoredNames()) {
            if (name != null && !name.isBlank()) {
                refs.add(name);
            }
        }
        if (bankStatementImportMapper != null) {
            for (String name : bankStatementImportMapper.selectAllStoredNames()) {
                if (name != null && !name.isBlank()) {
                    refs.add(name);
                }
            }
        }
        return refs;
    }
}
