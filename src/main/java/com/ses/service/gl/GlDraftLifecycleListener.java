package com.ses.service.gl;

import com.ses.entity.gl.GlEntry;

/**
 * 仕訳下書きの確定・削除・確定仕訳取消を連携テーブル（固定資産償却・除売却・前払費用振替等）へ通知するリスナー。
 *
 * <p>同一トランザクション内で呼ばれる。</p>
 */
public interface GlDraftLifecycleListener {

    default void beforeDraftUpdated(String tenantId, Long draftId) {
    }

    default void onDraftPosted(String tenantId, Long draftId, GlEntry entry) {
    }

    default void onDraftDeleted(String tenantId, Long draftId) {
    }

    default void onEntryReversed(String tenantId, GlEntry original, GlEntry reversal) {
    }
}
