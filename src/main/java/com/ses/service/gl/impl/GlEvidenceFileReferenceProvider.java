package com.ses.service.gl.impl;

import com.ses.mapper.gl.GlEntryAttachmentMapper;
import com.ses.service.FileReferenceProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.Set;

/**
 * 会計仕訳の証憑添付ファイルを孤児清掃バッチから保護するプロバイダー。
 */
@Service
@RequiredArgsConstructor
public class GlEvidenceFileReferenceProvider implements FileReferenceProvider {

    private final GlEntryAttachmentMapper attachmentMapper;

    @Override
    public Set<String> referencedFileNames() {
        Set<String> refs = new HashSet<>();
        for (String name : attachmentMapper.selectAllStoredNames()) {
            if (name != null && !name.isBlank()) {
                refs.add(name);
            }
        }
        return refs;
    }
}
