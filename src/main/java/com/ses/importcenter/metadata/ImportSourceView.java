package com.ses.importcenter.metadata;

/**
 * 取込元の一覧・登録応答。tenantの識別子・鍵版・作成者は含めない。
 * {@code approvedForImport} は設定「取り込みを許す元のシステム」にこの取込元が入っているか（#382。
 * 画面で許可されていない取込元を選べないようにするための表示用で、認可の根拠にはしない。
 * 名単そのものは返さない）。
 */
public record ImportSourceView(long id, String sourceCode, String displayName, String status, long version,
                               boolean approvedForImport) {

    public ImportSourceView(long id, String sourceCode, String displayName, String status, long version) {
        this(id, sourceCode, displayName, status, version, false);
    }
}
