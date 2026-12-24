package com.ses.service.storage;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.FileSystemException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #1247: 保存先の容量不足を判別し、画面・ログで DB 失敗と区別できること。 */
class DocumentStorageExceptionTest {

    @Test
    void 容量不足のIOExceptionはNO_SPACEに分類される() {
        var e = new DocumentStorageException("書き込み", "key1",
                new IOException("/uploads/documents/quarantine/key1: No space left on device"));
        assertEquals(DocumentStorageException.Kind.NO_SPACE, e.getKind());
        assertTrue(e.isNoSpace());
        assertEquals("NO_SPACE", DocumentStorageException.failureKindName(e));
    }

    @Test
    void FileSystemExceptionのreasonでも容量不足を判別する() {
        var cause = new FileSystemException("/uploads/x", null, "Disk quota exceeded");
        assertTrue(DocumentStorageException.isNoSpace(new RuntimeException("wrap", cause)));
    }

    @Test
    void 容量不足以外の書込み失敗はWRITE_FAILED() {
        var e = new DocumentStorageException("昇格", "key2", new IOException("Permission denied"));
        assertEquals(DocumentStorageException.Kind.WRITE_FAILED, e.getKind());
        assertTrue(DocumentStorageException.isStorageWriteFailure(e));
        assertEquals("WRITE_FAILED", DocumentStorageException.failureKindName(e));
    }

    @Test
    void DB失敗のような無関係な例外は保存失敗にしない() {
        var e = new RuntimeException("duplicate key", new IOException("connection reset"));
        assertFalse(DocumentStorageException.isStorageWriteFailure(e));
        assertNull(DocumentStorageException.failureKindName(e));
        assertNull(DocumentStorageException.findInChain(e));
    }

    @Test
    void cause連鎖から元の例外と文言を取り出せる() {
        var io = new IOException("No space left on device");
        var storage = new DocumentStorageException("書き込み", "key3", io);
        var wrapped = new RuntimeException("文書登録に失敗しました", storage);
        assertSame(storage, DocumentStorageException.findInChain(wrapped));
        assertEquals("No space left on device", DocumentStorageException.rootCauseMessage(wrapped));
        assertTrue(DocumentStorageException.isStorageWriteFailure(wrapped));
    }
}
