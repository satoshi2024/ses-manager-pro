package com.ses.service.compliance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.test.SharedMySqlTestContainer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * #1019: compliance-gate.js が送るのと同じ内容で、登録から「有効」までを実MySQLのトリガーの下で通す。
 * H2には trg_g2_* が無いため、確認種別ごとの紐付けの誤りはここでしか検出できない。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("mysql")
@WithMockUser(username = "1", roles = "管理者")
class ComplianceGateScreenFlowMySqlTest {

    private static final String API = "/api/compliance-gate";

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        SharedMySqlTestContainer.registerMigratedDatabase(registry, "compliance_gate_screen_flow");
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final ObjectMapper json = new ObjectMapper();
    private long documentId;
    private long documentVersionId;

    @Test
    void 画面と同じ要求で登録から有効化し有効化後に増えた就業場所も承認できる() throws Exception {
        insertEvidence();
        List<Long> workplaces = insertWorkplaces();

        long typeId = ok(post(API + "/reviewer-types"), body("typeCode", "LABOR", "displayName", "社会保険労務士",
                "description", null, "credentialLabel", "登録番号", "credentialRequired", true)).get("id").asLong();

        String from = LocalDate.now().minusDays(1).toString();
        List<Map<String, Object>> sources = new ArrayList<>();
        for (String code : List.of("SRC-INDEX", "SRC-C", "SRC-E", "SRC-N", "SRC-L")) {
            sources.add(body("sourceCode", code, "sourceUrl", "https://example.test/" + code, "sourceVersion", "令和8年7月版",
                    "confirmedOn", LocalDate.now().toString(), "effectiveFrom", from, "effectiveTo", null));
        }
        long mappingId = ok(post(API + "/mappings"), body("mappingCode", "G2-MAPPING", "mappingVersion", "MAPPING-2026-10",
                "effectiveFrom", from, "effectiveTo", null, "sources", sources)).get("id").asLong();

        long groupId = ok(post(API + "/mappings/" + mappingId + "/requirement-groups"),
                body("groupCode", "GRP-1", "displayName", "専門家", "minimumDistinctReviewers", 1)).get("id").asLong();
        ok(post(API + "/requirement-groups/" + groupId + "/requirement-types"), body("reviewerTypeId", typeId));
        ok(put(API + "/mappings/" + mappingId + "/transition?toStatus=PROVISIONAL_REVIEWED"), null);

        assign(workplaces.get(0));
        assign(workplaces.get(1));

        ok(post(API + "/external-reviews"), body("mappingId", mappingId, "requirementGroupId", groupId,
                "reviewerTypeId", typeId, "reviewerName", "確認 花子", "organization", "確認事務所", "credentialRaw", "REG-123456"));
        JsonNode review = ok(get(API + "/mappings/" + mappingId + "/external-reviews"), null).get(0);
        long subjectId = ok(post(API + "/subjects"), body("subjectCode", "SUB-1", "displayName", "確認 花子",
                "organizationName", "確認事務所")).get("id").asLong();
        JsonNode mapping = ok(get(API + "/mappings"), null).get(0);

        // 作成者確認以外に紐付けを入れると、実MySQLのトリガーが拒否する
        Map<String, Object> wrong = verification("IDENTITY", review, subjectId, typeId, mapping);
        wrong.put("mappingId", mappingId);
        assertThat(call(post(API + "/verifications"), wrong).getResponse().getStatus()).isNotEqualTo(200);

        Map<String, Long> verified = new LinkedHashMap<>();
        for (String kind : List.of("IDENTITY", "QUALIFICATION", "ACTIVE_STATUS", "REVIEW_AUTHORSHIP")) {
            verified.put(kind, ok(post(API + "/verifications"),
                    verification(kind, review, subjectId, typeId, mapping)).get("id").asLong());
        }

        String adoptUrl = API + "/submitted-reviews/" + review.get("id").asLong() + "/adoptions";
        Map<String, Object> adoption = body("evidenceDocumentId", documentId, "evidenceDocumentVersionId", documentVersionId,
                "idempotencyKey", "UI-ADOPT-1",
                "identityVerificationEventId", verified.get("IDENTITY"),
                "authorshipVerificationEventId", verified.get("REVIEW_AUTHORSHIP"),
                "qualificationVerificationEventId", verified.get("QUALIFICATION"),
                "activeStatusVerificationEventId", verified.get("ACTIVE_STATUS"));
        ok(post(adoptUrl + "/approve"), adoption);
        assertThat(ok(get(adoptUrl), null).get(0).get("action").asText()).isEqualTo("APPROVED");

        long approvalId = ok(post(API + "/approvals"), approval(mappingId, workplaces.get(0))).get("id").asLong();
        ok(post(API + "/approvals"), approval(mappingId, workplaces.get(1)));
        MvcResult duplicate = call(post(API + "/approvals"), approval(mappingId, workplaces.get(0)));
        assertThat(duplicate.getResponse().getStatus()).isEqualTo(409);
        assertThat(duplicate.getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("既に記録しています");

        JsonNode active = ok(put(API + "/mappings/" + mappingId + "/transition?toStatus=ACTIVE&approvalEventId=" + approvalId), null);
        assertThat(active.get("status").asText()).isEqualTo("ACTIVE");

        assign(workplaces.get(2));
        ok(post(API + "/approvals"), approval(mappingId, workplaces.get(2)));
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM m_compliance_mapping_version WHERE id=?",
                String.class, mappingId)).isEqualTo("ACTIVE");

        replaceWithNextVersion(mappingId, workplaces.get(0), typeId, subjectId, sources);
    }

    /** 版の入れ替え: 登録し直し → 審査 → 予約 → 昇格。future_slotとstatusのトリガー・CHECKを実MySQLで通す。 */
    private void replaceWithNextVersion(long oldId, long workplaceId, long typeId, long subjectId,
                                        List<Map<String, Object>> sources) throws Exception {
        // 開始日が未来の版を間違えても、別の版で登録し直せる
        for (String version : List.of("NEXT-WRONG", "NEXT-FIXED")) {
            JsonNode draft = ok(post(API + "/mappings"), body("mappingCode", "G2-MAPPING", "mappingVersion", version,
                    "effectiveFrom", LocalDate.now().plusMonths(1).toString(), "effectiveTo", null, "sources", sources));
            assertThat(call(put(API + "/mappings/" + draft.get("id").asLong() + "/promote"), null)
                    .getResponse().getStatus()).as("下書きは昇格できない").isEqualTo(400);
        }
        long nextId = ok(post(API + "/mappings"), body("mappingCode", "G2-MAPPING", "mappingVersion", "NEXT",
                "effectiveFrom", LocalDate.now().toString(), "effectiveTo", null, "sources", sources)).get("id").asLong();
        long groupId = ok(post(API + "/mappings/" + nextId + "/requirement-groups"),
                body("groupCode", "GRP-1", "displayName", "専門家", "minimumDistinctReviewers", 1)).get("id").asLong();
        ok(post(API + "/requirement-groups/" + groupId + "/requirement-types"), body("reviewerTypeId", typeId));
        JsonNode mapping = ok(put(API + "/mappings/" + nextId + "/transition?toStatus=PROVISIONAL_REVIEWED"), null);
        ok(post(API + "/external-reviews"), body("mappingId", nextId, "requirementGroupId", groupId,
                "reviewerTypeId", typeId, "reviewerName", "確認 花子", "organization", "確認事務所", "credentialRaw", "REG-123456"));
        JsonNode review = ok(get(API + "/mappings/" + nextId + "/external-reviews"), null).get(0);
        Map<String, Object> adoption = body("evidenceDocumentId", documentId, "evidenceDocumentVersionId", documentVersionId,
                "idempotencyKey", "UI-ADOPT-NEXT");
        Map<String, String> fields = Map.of("IDENTITY", "identityVerificationEventId",
                "REVIEW_AUTHORSHIP", "authorshipVerificationEventId", "QUALIFICATION", "qualificationVerificationEventId",
                "ACTIVE_STATUS", "activeStatusVerificationEventId");
        for (Map.Entry<String, String> field : fields.entrySet()) {
            adoption.put(field.getValue(), ok(post(API + "/verifications"),
                    verification(field.getKey(), review, subjectId, typeId, mapping)).get("id").asLong());
        }
        ok(post(API + "/submitted-reviews/" + review.get("id").asLong() + "/adoptions/approve"), adoption);

        ok(post(API + "/approvals"), approval(nextId, workplaceId));
        assign(workplaceId); // 同じ人の指名し直し。前の承認は使えないが、承認し直せる
        long approvalId = ok(post(API + "/approvals"), approval(nextId, workplaceId)).get("id").asLong();

        JsonNode reserved = ok(put(API + "/mappings/" + nextId + "/transition?toStatus=ACTIVE&approvalEventId=" + approvalId), null);
        assertThat(reserved.get("status").asText()).isEqualTo("PROVISIONAL_REVIEWED");
        assertThat(reserved.get("futureSlot").asInt()).isEqualTo(1);
        // 予約を取り消して、もう一度予約する
        assertThat(ok(put(API + "/mappings/" + nextId + "/cancel-reservation"), null).get("futureSlot").isNull()).isTrue();
        ok(put(API + "/mappings/" + nextId + "/transition?toStatus=ACTIVE&approvalEventId=" + approvalId), null);
        assertThat(ok(put(API + "/mappings/" + nextId + "/promote"), null).get("status").asText()).isEqualTo("ACTIVE");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM m_compliance_mapping_version WHERE id=?",
                String.class, oldId)).isEqualTo("SUPERSEDED");
    }

    private void assign(long workplaceId) throws Exception {
        ok(post(API + "/assignments"), body("workplaceId", workplaceId, "userId", 1,
                "effectiveFrom", LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString()));
    }

    private Map<String, Object> approval(long mappingId, long workplaceId) {
        return body("mappingId", mappingId, "workplaceId", workplaceId, "reason", "内容を確認した",
                "evidenceDocumentId", documentId, "evidenceDocumentVersionId", documentVersionId);
    }

    /** compliance-gate.js の submitVerification と同じ内容。 */
    private Map<String, Object> verification(String kind, JsonNode review, long subjectId, long typeId, JsonNode mapping) {
        boolean authorship = "REVIEW_AUTHORSHIP".equals(kind);
        String now = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString();
        return body("submittedReviewEventId", review.get("id").asLong(), "reviewerSubjectId", subjectId,
                "reviewerTypeId", typeId, "verificationKind", kind, "result", "VERIFIED",
                "methodCode", "PUBLIC_REGISTRY", "authoritySourceCode", "REGISTRY", "authoritySourceName", "公的名簿",
                "officialUrlReference", "", "registrationIdentifier", "REG-123456", "checkedAt", now, "sourceDataAsOf", now,
                "maxAgeDays", 365, "validUntil", null,
                "evidenceDocumentId", documentId, "evidenceDocumentVersionId", documentVersionId,
                "reviewPolicyVersion", authorship ? mapping.get("mappingVersion").asText() : null,
                "reviewPolicyHash", authorship ? mapping.get("reviewPolicyHash").asText() : null,
                "mappingId", authorship ? mapping.get("id").asLong() : null,
                "mappingVersion", authorship ? mapping.get("mappingVersion").asText() : null,
                "mappingHash", authorship ? mapping.get("mappingHash").asText() : null,
                "externalReviewEventId", authorship ? review.get("id").asLong() : null,
                "externalReviewChainId", authorship ? review.get("reviewChainId").asText() : null,
                "idempotencyKey", "UI-VERIFY-" + review.get("id").asLong() + "-" + kind);
    }

    private static Map<String, Object> body(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return map;
    }

    private MvcResult call(MockHttpServletRequestBuilder request, Object body) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mockMvc.perform(request.with(csrf())).andReturn();
    }

    private JsonNode ok(MockHttpServletRequestBuilder request, Object body) throws Exception {
        MvcResult result = call(request, body);
        String text = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(result.getResponse().getStatus()).as(result.getRequest().getRequestURI() + " " + text).isEqualTo(200);
        return json.readTree(text).get("data");
    }

    private void insertEvidence() {
        jdbcTemplate.update("INSERT INTO t_document (tenant_id, legal_entity_id, title, document_type, direction, status, created_by) "
                + "VALUES ('default', 1, 'gate-flow-evidence', 'OTHER', 'INTERNAL', 'DRAFT', 1)");
        documentId = jdbcTemplate.queryForObject("SELECT id FROM t_document WHERE title='gate-flow-evidence'", Long.class);
        jdbcTemplate.update("INSERT INTO t_document_version (tenant_id, document_id, version_no, storage_key, original_name, "
                + "content_type, size_bytes, sha256, source_type, business_key, version_discriminator, scan_status, created_by) "
                + "VALUES ('default', ?, 1, 'ev/gate-flow', 'gate-flow.pdf', 'application/pdf', 10, ?, 'UPLOAD', "
                + "'gate-flow', '1', 'CLEAN', 1)", documentId, "0123456789abcdef".repeat(4));
        documentVersionId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_document_version WHERE document_id=?", Long.class, documentId);
    }

    private List<Long> insertWorkplaces() {
        jdbcTemplate.update("INSERT INTO m_customer (tenant_id, legal_entity_id, company_name) "
                + "VALUES ('default', 1, 'gate flow customer')");
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name='gate flow customer'", Long.class);
        for (int i = 1; i <= 3; i++) {
            jdbcTemplate.update("INSERT INTO m_workplace (tenant_id, customer_id, name, organization_unit) "
                    + "VALUES ('default', ?, ?, '開発部')", customerId, "gate flow workplace " + i);
        }
        return jdbcTemplate.queryForList("SELECT id FROM m_workplace WHERE customer_id=? ORDER BY id", Long.class, customerId);
    }
}
