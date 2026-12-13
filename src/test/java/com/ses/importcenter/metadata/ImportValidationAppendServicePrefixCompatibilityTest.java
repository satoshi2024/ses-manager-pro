package com.ses.importcenter.metadata;

import com.ses.importcenter.foundation.ImportFinding;
import com.ses.importcenter.metadata.ImportValidationAppendService.RowMetadata;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ImportValidationAppendService#matchesPrefixRow} がデプロイ前に書き込まれた旧形式 v1 prefix 行を
 * 互換比較しつつ、code 差分や改ざんを拒否することを検証する。
 */
class ImportValidationAppendServicePrefixCompatibilityTest {

    private static byte[] encodeV1Findings(String... codes) throws Exception {
        TreeSet<String> sorted = new TreeSet<>(List.of(codes));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        byte[] domain = "SES-IMPORT-FINDING-CODES-V1".getBytes(StandardCharsets.US_ASCII);
        out.writeInt(domain.length);
        out.write(domain);
        out.writeInt(1);
        out.writeInt(sorted.size());
        for (String code : sorted) {
            byte[] codeBytes = code.getBytes(StandardCharsets.US_ASCII);
            out.writeInt(codeBytes.length);
            out.write(codeBytes);
        }
        out.flush();
        return bytes.toByteArray();
    }

    private static RowMetadata row(long rowNumber, byte[] findingBytes, boolean tamperCommit) throws Exception {
        byte[] sourceSha = MessageDigest.getInstance("SHA-256").digest("src".getBytes(StandardCharsets.UTF_8));
        byte[] fingerprint = MessageDigest.getInstance("SHA-256").digest("fp".getBytes(StandardCharsets.UTF_8));
        byte[] commit = ImportValidationAppendService.rowCommit(
                rowNumber, sourceSha, fingerprint, "REJECTED", findingBytes);
        if (tamperCommit) {
            commit[0] ^= 0x01;
        }
        return new RowMetadata(rowNumber, sourceSha, fingerprint, "REJECTED", findingBytes, commit);
    }

    @Test
    void matchesV1PrefixRowWhenCodesAndCommitMatch() throws Exception {
        byte[] v1Findings = encodeV1Findings("REFERENCE_LOOKUP_UNKNOWN", "AMOUNT_INVALID_OR_FRACTIONAL_YEN");
        byte[] v2Findings = ImportValidationAppendService.encodeFindings(List.of(
                new ImportFinding(1, "customerExternalKey", "REFERENCE_LOOKUP_UNKNOWN", "", null),
                new ImportFinding(1, "unitPriceMax", "AMOUNT_INVALID_OR_FRACTIONAL_YEN", "", null)
        ));

        RowMetadata expectedV1 = row(1L, v1Findings, false);
        RowMetadata actualV2 = row(1L, v2Findings, false);

        assertTrue(ImportValidationAppendService.matchesPrefixRow(actualV2, expectedV1));
    }

    @Test
    void rejectsV1PrefixRowWhenFindingCodesDiffer() throws Exception {
        byte[] v1Findings = encodeV1Findings("REFERENCE_LOOKUP_UNKNOWN");
        byte[] v2Findings = ImportValidationAppendService.encodeFindings(List.of(
                new ImportFinding(1, "customerExternalKey", "REFERENCE_LOOKUP_UNKNOWN", "", null),
                new ImportFinding(1, "unitPriceMax", "AMOUNT_INVALID_OR_FRACTIONAL_YEN", "", null)
        ));

        RowMetadata expectedV1 = row(1L, v1Findings, false);
        RowMetadata actualV2 = row(1L, v2Findings, false);

        assertFalse(ImportValidationAppendService.matchesPrefixRow(actualV2, expectedV1));
    }

    @Test
    void rejectsV1PrefixRowWhenRowCommitIsTampered() throws Exception {
        byte[] v1Findings = encodeV1Findings("REFERENCE_LOOKUP_UNKNOWN");
        byte[] v2Findings = ImportValidationAppendService.encodeFindings(List.of(
                new ImportFinding(1, "customerExternalKey", "REFERENCE_LOOKUP_UNKNOWN", "", null)
        ));

        RowMetadata expectedTampered = row(1L, v1Findings, true);
        RowMetadata actualV2 = row(1L, v2Findings, false);

        assertFalse(ImportValidationAppendService.matchesPrefixRow(actualV2, expectedTampered));
    }
}
