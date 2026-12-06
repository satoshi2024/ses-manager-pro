package com.ses.migrator;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 参照の表を、試験の application（{@code application-test.yml}）と同じ schema（migration の SQL と H2 の変種）から作った、この試験だけの DB。
 * 自分で表を作ると、migration で列や表が無くなっても試験が気付かない（t_feature_sign_off を無くす変更で実際に起きかけた）。行の親（FK）は要らないので、
 * 参照の整合性の検査だけを切る（型・NOT NULL・CHECK は効いたまま）。
 */
final class UploadsTestDatabase implements AutoCloseable {

    private static final String HASH = "a".repeat(64);

    private final Connection connection;

    private UploadsTestDatabase(Connection connection) {
        this.connection = connection;
    }

    @SuppressWarnings("unchecked")
    static UploadsTestDatabase create() throws SQLException, IOException {
        Connection connection = DriverManager.getConnection("jdbc:h2:mem:uploads-" + UUID.randomUUID() + ";MODE=MySQL", "sa", "");
        Map<String, Object> yaml;
        try (InputStream in = Files.newInputStream(Path.of("src/test/resources/application-test.yml"))) {
            yaml = new Yaml().load(in);
        }
        Map<String, Object> init = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) yaml.get("spring")).get("sql")).get("init");
        for (Object location : (List<Object>) init.get("schema-locations")) {
            String name = location.toString().replaceFirst("^classpath:", "");
            Path file = Path.of("src/main/resources", name);
            ScriptUtils.executeSqlScript(connection, new EncodedResource(new FileSystemResource(Files.exists(file) ? file
                    : Path.of("src/test/resources", name)), "UTF-8"), false, false, "--", ";", "/*", "*/");
        }
        UploadsTestDatabase database = new UploadsTestDatabase(connection);
        database.sql("SET REFERENTIAL_INTEGRITY FALSE");
        // V2 の sample の行を除き、以後は試験ごとに rollback する
        for (UploadReferences.Kind kind : UploadReferences.Kind.values()) {
            database.sql("DELETE FROM " + kind.table());
        }
        connection.setAutoCommit(false);
        return database;
    }

    Connection connection() {
        return connection;
    }

    void rollback() throws SQLException {
        connection.rollback();
    }

    void sql(String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    void stored(long id, String name, String state, int deleted) throws SQLException {
        update("INSERT INTO t_file_security_metadata (id, stored_name, file_kind, storage_state, deleted_flag) VALUES (?, ?, 'SKILL_SHEET', ?, ?)",
                id, name, state, deleted);
    }

    void document(long id, String key, Long size, String sha256, String originalName, int deleted) throws SQLException {
        update("INSERT INTO t_document_version (id, document_id, version_no, storage_key, original_name, size_bytes, sha256, source_type, business_key, "
                + "version_discriminator, deleted_flag) VALUES (?, ?, 1, ?, ?, ?, ?, 'P34_TEST', ?, 'v', ?)", id, id, key, originalName, size, sha256,
                "p34:" + id, deleted);
    }

    void contract(long id, String pdf, String sha256, String signed, String certificate) throws SQLException {
        update("INSERT INTO t_contract_document (id, contract_id, template_id, template_version, rendered_html, pdf_path, pdf_sha256, signed_pdf_path, "
                + "certificate_path, recipient_name, recipient_email) VALUES (?, 1, 1, 1, 'html', ?, ?, ?, ?, 'x', 'x@example.invalid')", id, pdf, sha256,
                signed, certificate);
    }

    void engineer(long id, String photo) throws SQLException {
        update("INSERT INTO t_engineer (id, full_name, employment_type, photo_url) VALUES (?, 'x', '正社員', ?)", id, photo);
    }

    void proposal(long id, String skillSheet) throws SQLException {
        update("INSERT INTO t_proposal (id, engineer_id, project_id, status, skill_sheet_path) VALUES (?, 1, 1, '書類選考中', ?)", id, skillSheet);
    }

    void project(long id, String name) throws SQLException {
        update("INSERT INTO t_project_ingestion (id, tenant_id, source_type, stored_file_name, status) VALUES (?, 'default', 'EML', ?, '要確認')", id, name);
    }

    void resume(long id, String name, String status) throws SQLException {
        update("INSERT INTO t_resume_ingestion (id, tenant_id, original_file_name, stored_file_name, file_ext, status) VALUES (?, 'default', 'x.pdf', ?, 'pdf', ?)",
                id, name, status);
    }

    void availability(long id, String name) throws SQLException {
        update("INSERT INTO t_bp_availability_ingestion (id, original_file_name, stored_file_name, file_ext, status) VALUES (?, 'x.eml', ?, 'eml', '確定済')",
                id, name);
    }

    void signOff(long id, String name, long size, String sha256) throws SQLException {
        update("INSERT INTO t_feature_sign_off (id, tenant_id, kind_code, reference, signer_role, signer_name, signed_on, expires_on, kind_class, stored_name, "
                + "original_name, content_sha256, size_bytes, status, registered_by, registered_at) VALUES (?, 'default', 'P34_KIND', ?, 'SRE', 'signer', "
                + "DATE '2026-11-01', DATE '2027-11-01', 'EVIDENCE', ?, 'x.pdf', ?, ?, 'REGISTERED', 1, TIMESTAMP '2026-11-01 00:00:00')", id, "P34-" + id,
                name, sha256, size);
    }

    void privacyPackage(long id, String name, long size, String sha256) throws SQLException {
        update("INSERT INTO t_privacy_export_package (id, tenant_id, request_id, stored_name, content_sha256, size_bytes, status, purge_after, created_by, "
                + "created_at) VALUES (?, 'default', ?, ?, ?, ?, 'DRAFT', TIMESTAMP '2026-12-01 00:00:00', 1, TIMESTAMP '2026-11-01 00:00:00')", id, id, name,
                sha256 == null ? HASH : sha256, size);
    }

    private void update(String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) {
                statement.setObject(index + 1, values[index]);
            }
            statement.executeUpdate();
        }
    }

    @Override
    public void close() throws SQLException {
        connection.close();
    }
}
