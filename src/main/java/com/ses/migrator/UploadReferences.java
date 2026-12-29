package com.ses.migrator;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * DB が参照する file。app の孤児の清掃が守る集合（{@code FileReferenceProvider}）と同じ意味の SQL を、Spring を起こさずに実行する。両者の一致は
 * {@code UploadReferencesTest} が固定する（provider か SQL の片方だけを変えると落ちる）。
 *
 * <p>app の清掃は tenant ごとに集めて合わせる。ここは全ての tenant をまとめて読む（1つの企業の DB では同じ集合になる）。保全（hold）の provider は
 * 別の DB（保全の記録）を要るため含めない。保全が守るのは、行が論理削除された file なので、{@link #known} で「行はある」に分類する。</p>
 *
 * <p>id の順に {@value #PAGE} 行ずつ読む（大きな表を memory に載せない。長い transaction を作らない）。</p>
 */
final class UploadReferences {

    static final int PAGE = 1_000;

    /** 参照の種類。 */
    enum Kind {

        /** 保存した file の隔離・公開の記録（{@code storage_state} が置き場所を決める）。 */
        STORED("t_file_security_metadata", "stored_name", "storage_state, NULL, NULL", "deleted_flag = 0"),
        /** 文書の版（大きさと SHA-256 がある）。 */
        DOCUMENT("t_document_version", "storage_key", "scan_status, size_bytes, sha256", "deleted_flag = 0"),
        /** 契約書の PDF（SHA-256 がある）。 */
        CONTRACT("t_contract_document", "pdf_path", "NULL, NULL, pdf_sha256", "deleted_flag = 0"),
        CONTRACT_SIGNED("t_contract_document", "signed_pdf_path", "NULL, NULL, signed_pdf_sha256", "deleted_flag = 0"),
        CONTRACT_CERTIFICATE("t_contract_document", "certificate_path", "NULL, NULL, certificate_sha256", "deleted_flag = 0"),
        PHOTO("t_engineer", "photo_url", "NULL, NULL, NULL", "deleted_flag = 0"),
        SKILL_SHEET("t_proposal", "skill_sheet_path", "NULL, NULL, NULL", "deleted_flag = 0"),
        PROJECT_MAIL("t_project_ingestion", "stored_file_name", "NULL, NULL, NULL", "source_type = 'EML' AND deleted_flag = 0"),
        RESUME("t_resume_ingestion", "stored_file_name", "NULL, NULL, NULL", "deleted_flag = 0 AND status <> '却下'"),
        AVAILABILITY("t_bp_availability_ingestion", "stored_file_name", "NULL, NULL, NULL", "file_ext <> 'PASTE' AND deleted_flag = 0"),
        PRIVACY_PACKAGE("t_privacy_export_package", "stored_name", "NULL, size_bytes, content_sha256", "status <> 'PURGED'"),
        /** 待遇の台帳の file（労使協定書・一般賃金の確認書・派遣先待遇情報・待遇説明資料）。保存名は文書の版の key で、実体は文書の置き場所にある。 */
        LABOR_AGREEMENT("m_labor_agreement", "agreement_file_name", "NULL, NULL, NULL", "deleted_flag = 0"),
        LABOR_AGREEMENT_WAGE_CHECK("t_labor_agreement_wage_check", "file_name", "NULL, NULL, NULL", "deleted_flag = 0"),
        CLIENT_TREATMENT("t_client_treatment_info", "file_name", "NULL, NULL, NULL", "deleted_flag = 0"),
        TREATMENT_MATERIAL("t_treatment_explanation_history", "material_file_name", "NULL, NULL, NULL", "deleted_flag = 0"),
        /** 会計仕訳の証憑添付ファイル（#1567）。 */
        GL_EVIDENCE("t_gl_entry_attachment", "stored_name", "NULL, file_size, NULL", "1 = 1"),
        /** 銀行明細CSVの元ファイル（#1573。電子取引の記録保存）。 */
        BANK_STATEMENT_IMPORT("t_bank_statement_import", "stored_name", "NULL, file_size, file_sha256", "1 = 1");

        private final String table;
        private final String column;
        private final String details;
        private final String live;

        Kind(String table, String column, String details, String live) {
            this.table = table;
            this.column = column;
            this.details = details;
            this.live = live;
        }

        /** 孤児の清掃（{@code FileReferenceProvider}）が守る参照か。契約書の PDF は清掃の範囲の外に置かれる。 */
        boolean protectedByCleanup() {
            return !table.equals("t_contract_document");
        }

        /** 契約書の PDF（path で書かれている）か。 */
        boolean contract() {
            return table.equals("t_contract_document");
        }

        /** 保存名が文書の key か（{@code documents/} の下に置かれる）。 */
        boolean documentKey() {
            return this == DOCUMENT || this == LABOR_AGREEMENT || this == LABOR_AGREEMENT_WAGE_CHECK
                    || this == CLIENT_TREATMENT || this == TREATMENT_MATERIAL;
        }

        String table() {
            return table;
        }

        private String select(String condition) {
            return "SELECT id, " + column + ", " + details + " FROM " + table + " WHERE " + column + " IS NOT NULL AND " + condition;
        }
    }

    /**
     * 1つの参照。
     *
     * @param name   保存名・key・path
     * @param state  置き場所の記録（{@link Kind#STORED} だけ）
     * @param size   大きさ（無ければ {@code null}）
     * @param sha256 内容の SHA-256（無ければ {@code null}）
     */
    record Reference(Kind kind, long id, String name, String state, Long size, String sha256) {
    }

    interface Visitor {
        void visit(Reference reference) throws MigratorException;
    }

    private final Connection connection;

    UploadReferences(Connection connection) {
        this.connection = connection;
    }

    /** 生きている参照を id の順に読む。 */
    void live(Kind kind, Visitor visitor) throws SQLException, MigratorException {
        pages(kind, kind.live, visitor);
    }

    /** 論理削除された行を含む、全ての行の名前を読む。 */
    void known(Kind kind, Visitor visitor) throws SQLException, MigratorException {
        pages(kind, "1 = 1", visitor);
    }

    /** まだ生きている参照なら読み直す（その間に消されていれば {@code null}）。 */
    Reference again(Reference reference) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(reference.kind().select(reference.kind().live + " AND id = ?"))) {
            statement.setLong(1, reference.id());
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? row(reference.kind(), result) : null;
            }
        }
    }

    private void pages(Kind kind, String condition, Visitor visitor) throws SQLException, MigratorException {
        long last = Long.MIN_VALUE;
        while (true) {
            List<Reference> page = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(kind.select("(" + condition + ") AND id > ? ORDER BY id LIMIT " + PAGE))) {
                statement.setLong(1, last);
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        page.add(row(kind, result));
                    }
                }
            }
            for (Reference reference : page) {
                visitor.visit(reference);
            }
            if (page.size() < PAGE) {
                return;
            }
            last = page.get(page.size() - 1).id();
        }
    }

    private static Reference row(Kind kind, ResultSet result) throws SQLException {
        long size = result.getLong(4);
        boolean noSize = result.wasNull();
        return new Reference(kind, result.getLong(1), result.getString(2), result.getString(3), noSize ? null : size, result.getString(5));
    }
}
