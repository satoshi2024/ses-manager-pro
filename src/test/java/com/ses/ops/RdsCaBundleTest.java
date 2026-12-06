package com.ses.ops;

import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 同梱した RDS の証明書の束（{@code infra/rds-ca/global-bundle.pem}）。取得した時の byte のままで、中身が RDS の root CA だけであり、
 * image の build・文書が同じ束を指すこと。
 */
class RdsCaBundleTest {

    private static final Logger log = LoggerFactory.getLogger(RdsCaBundleTest.class);
    private static final Path BUNDLE = Path.of("infra", "rds-ca", "global-bundle.pem");
    private static final String SHA256 = "90a6f1a7978a1b1b096dca6c57511ca48d3b8cf052f8e704baf358f34ea2f21b";
    private static final int COUNT = 114;

    @Test
    void 取得した時のbyteのままである() throws Exception {
        byte[] bytes = Files.readAllBytes(BUNDLE);

        assertThat(bytes).hasSize(174_560);
        assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))).isEqualTo(SHA256);
        assertThat(Files.readString(Path.of(".gitattributes"))).as("git が改行を変えない").contains("infra/rds-ca/global-bundle.pem -text\n");
    }

    @Test
    void 全てRDSの自己署名のrootCAで期限が切れていない() throws Exception {
        List<X509Certificate> certificates = certificates();
        Instant now = Instant.now();
        Set<String> subjects = new TreeSet<>();
        List<String> soon = new ArrayList<>();
        for (X509Certificate certificate : certificates) {
            String subject = certificate.getSubjectX500Principal().getName();
            subjects.add(subject);
            assertThat(subject).as("RDS の証明書だけ").contains("CN=Amazon RDS ").contains("O=Amazon Web Services\\, Inc.");
            assertThat(certificate.getIssuerX500Principal()).as(subject).isEqualTo(certificate.getSubjectX500Principal());
            certificate.verify(certificate.getPublicKey());
            assertThat(certificate.getBasicConstraints()).as("CA:TRUE %s", subject).isNotNegative();
            assertThat(certificate.getKeyUsage()[5]).as("証明書に署名できる %s", subject).isTrue();
            assertThat(certificate.getNotAfter().toInstant()).as("期限 %s", subject).isAfter(now);
            assertThat(certificate.getNotBefore().toInstant()).as("有効の始め %s", subject).isBefore(now);
            if (certificate.getNotAfter().toInstant().isBefore(now.plus(365, ChronoUnit.DAYS))) {
                soon.add(subject + "（" + certificate.getNotAfter().toInstant() + "）");
            }
        }
        assertThat(certificates).hasSize(COUNT);
        assertThat(subjects).as("同じ証明書が2度無い").hasSize(COUNT);
        assertThat(subjects.stream().filter(subject -> subject.contains("CN=Amazon RDS ap-northeast-1 Root CA "))
                .map(subject -> subject.replaceAll("(?s).*CN=Amazon RDS ap-northeast-1 Root CA ([A-Z0-9 ]+),.*", "$1")).toList())
                .as("東京 region").containsExactlyInAnyOrder("RSA2048 G1", "RSA4096 G1", "ECC384 G1");
        if (!soon.isEmpty()) {
            // 失敗にはしない（切れる前に、infra/rds-ca/README.md の手順で更新する）
            log.warn("1 年以内に切れる RDS の証明書 {} 枚: {}", soon.size(), String.join("、", soon));
        }
    }

    /** build・検査・文書の値が、同梱した束と同じ（片方だけの更新を止める）。 */
    @Test
    void imageのbuildと文書が同じ束を指す() throws Exception {
        List<String> stage = ContainerWritablePathTest.stage(Files.readString(Path.of("Dockerfile")), "rds-ca");
        assertThat(stage).hasSize(2);
        assertThat(stage.get(1)).contains("echo '" + SHA256 + "  global-bundle.pem' | sha256sum -c -")
                .contains("grep -c trustedCertEntry)\" = " + COUNT + ";").contains("chmod 0444 rds-ca.p12").contains("set -eu;");
        assertThat(Files.readString(Path.of("infra", "rds-ca", "README.md"))).contains(SHA256).contains("174,560 byte")
                .contains("| 枚数 | " + COUNT + "（");
        for (String script : List.of("verify-release-image.sh", "verify-migrator-image.sh")) {
            assertThat(Files.readString(Path.of("scripts", "release", script))).as(script)
                    .contains("'app.jar rds-ca'").contains("'0:0 444'").contains("| grep -c trustedCertEntry)\" '" + COUNT + "'\n");
        }
    }

    private static List<X509Certificate> certificates() throws Exception {
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        Matcher blocks = Pattern.compile("-----BEGIN CERTIFICATE-----\n[A-Za-z0-9+/=\n]+-----END CERTIFICATE-----\n")
                .matcher(Files.readString(BUNDLE, StandardCharsets.US_ASCII));
        List<X509Certificate> certificates = new ArrayList<>();
        int end = 0;
        while (blocks.find()) {
            assertThat(blocks.start()).as("証明書の外に何も無い").isEqualTo(end);
            end = blocks.end();
            certificates.add((X509Certificate) factory.generateCertificate(
                    new ByteArrayInputStream(blocks.group().getBytes(StandardCharsets.US_ASCII))));
        }
        assertThat(end).as("証明書の外に何も無い").isEqualTo((int) Files.size(BUNDLE));
        return certificates;
    }
}
