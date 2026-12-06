package com.ses.service.impl;

import com.ses.common.enums.FileKind;
import com.ses.common.exception.BusinessException;
import com.ses.config.UploadProperties;
import com.ses.dto.file.StoredFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.mock.web.MockMultipartFile;
import com.ses.service.accounting.AccountingTenantContextHolder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ファイル保存サービスの単体テスト（P8 Task3）。
 * 正常保存・サイズ超過・拡張子違反・パストラバーサル拒否を検証する。
 */
class FileStorageServiceImplTest {

    private FileStorageServiceImpl service;
    private Path tempDir;

    @BeforeEach
    void setUp(@TempDir Path tempDir) {
        this.tempDir = tempDir;
        UploadProperties props = new UploadProperties();
        props.setBasePath(tempDir.toString());
        service = new FileStorageServiceImpl(props);
    }

    @Test
    void store_正常な写真は保存されload可能になる() {
        byte[] png = image("png");
        MockMultipartFile file = new MockMultipartFile(
                "file", "avatar.png", "image/png", png);

        StoredFile stored = service.store(file, FileKind.PHOTO);

        assertNotNull(stored.getStoredName());
        assertTrue(stored.getStoredName().endsWith(".png"), "拡張子が維持されること");
        assertEquals("avatar.png", stored.getOriginalName());
        assertEquals(png.length, stored.getSize());

        Resource resource = service.load(stored.getStoredName());
        assertTrue(resource.exists(), "保存直後にloadで取得できること");
    }

    @Test
    void store_サイズ超過はBusinessException() {
        byte[] tooBig = new byte[(int) (2L * 1024 * 1024 + 1)]; // 2MB+1
        MockMultipartFile file = new MockMultipartFile(
                "file", "big.png", "image/png", tooBig);

        assertThrows(BusinessException.class, () -> service.store(file, FileKind.PHOTO));
    }

    @Test
    void store_許可されない拡張子はBusinessException() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "evil.exe", "application/octet-stream", new byte[]{1});

        assertThrows(BusinessException.class, () -> service.store(file, FileKind.SKILL_SHEET));
    }

    @Test
    void store_スキルシートのpdfは保存できる() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "skill.pdf", "application/pdf",
                "%PDF-1.7\n1 0 obj<<>>endobj\n%%EOF\n".getBytes(StandardCharsets.US_ASCII));

        StoredFile stored = service.store(file, FileKind.SKILL_SHEET);
        assertTrue(stored.getStoredName().endsWith(".pdf"));
    }

    @Test
    void load_パストラバーサルは拒否される() {
        assertThrows(BusinessException.class, () -> service.load("../secret.txt"));
        assertThrows(BusinessException.class, () -> service.load("sub/dir.png"));
        assertThrows(BusinessException.class, () -> service.load("..\\win.txt"));
    }

    @Test
    void load_存在しないファイルはBusinessException() {
        assertThrows(BusinessException.class, () -> service.load("notexist.png"));
    }

    @Test
    void store_拡張子だけ一致する偽装ファイルは拒否される() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "fake.png", "image/png", new byte[]{1, 2, 3, 4});

        assertThrows(BusinessException.class, () -> service.store(file, FileKind.PHOTO));
    }

    @Test
    void store_EICAR相当fixtureは感染扱いで拒否される() {
        byte[] eicar = "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*"
                .getBytes(java.nio.charset.StandardCharsets.US_ASCII);

        assertThrows(BusinessException.class,
                () -> service.store(eicar, "malware.txt", FileKind.PROJECT_EMAIL));
        assertEquals(1, regularFileCount(tempDir.resolve("quarantine")));
    }

    @Test
    void store_scannerUnavailableはfailClosedする() throws java.io.IOException {
        UploadProperties props = new UploadProperties();
        Path unavailableDir = java.nio.file.Files.createTempDirectory("file-scan-unavailable");
        props.setBasePath(unavailableDir.toString());
        FileStorageServiceImpl unavailable = new FileStorageServiceImpl(
                props, new com.ses.service.security.impl.UnavailableFileScanner(), null);

        assertThrows(BusinessException.class,
                () -> unavailable.store("safe text".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        "safe.txt", FileKind.PROJECT_EMAIL));
        assertEquals(1, regularFileCount(unavailableDir.resolve("quarantine")));
    }

    @Test
    void store_拡張子とMIMEが不一致なら拒否される() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "fake.docx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                ooxml("docx"));

        assertThrows(BusinessException.class, () -> service.store(file, FileKind.SKILL_SHEET));
    }

    @Test
    void store_汎用zipをdocxとして偽装した場合は拒否される() {
        byte[] genericZip = zip(Map.of("note.txt", "hello"));
        MockMultipartFile file = new MockMultipartFile("file", "fake.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", genericZip);

        assertThrows(BusinessException.class, () -> service.store(file, FileKind.SKILL_SHEET));
    }

    @Test
    void store_xlsx内部構造をdocxとして偽装した場合は拒否される() {
        MockMultipartFile file = new MockMultipartFile("file", "fake.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", ooxml("xlsx"));

        assertThrows(BusinessException.class, () -> service.store(file, FileKind.SKILL_SHEET));
    }

    @Test
    void store_正しいdocx内部構造は保存できる() {
        MockMultipartFile file = new MockMultipartFile("file", "skill.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", ooxml("docx"));

        assertTrue(service.store(file, FileKind.SKILL_SHEET).getStoredName().endsWith(".docx"));
    }

    @Test
    void store_末尾に別形式を連結したOOXMLは拒否される() {
        byte[] original = ooxml("xlsx");
        byte[] polyglot = java.util.Arrays.copyOf(original, original.length + 8);
        System.arraycopy("MZPAYLOAD".getBytes(StandardCharsets.US_ASCII), 0, polyglot, original.length, 8);
        MockMultipartFile file = new MockMultipartFile("file", "skill.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", polyglot);

        assertThrows(BusinessException.class, () -> service.store(file, FileKind.SKILL_SHEET));
    }

    @Test
    void store_壊れた画像とEOFのないPDFは拒否される() {
        MockMultipartFile image = new MockMultipartFile("file", "broken.png", "image/png",
                new byte[]{(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a});
        MockMultipartFile pdf = new MockMultipartFile("file", "broken.pdf", "application/pdf",
                "%PDF-1.7\ntruncated".getBytes(StandardCharsets.US_ASCII));

        assertThrows(BusinessException.class, () -> service.store(image, FileKind.PHOTO));
        assertThrows(BusinessException.class, () -> service.store(pdf, FileKind.SKILL_SHEET));
    }

    @Test
    void rescan_cleanになったquarantineファイルを公開する() throws java.io.IOException {
        String storedName = "quarantined.txt";
        java.nio.file.Files.createDirectories(tempDir.resolve("quarantine"));
        java.nio.file.Files.writeString(tempDir.resolve("quarantine").resolve(storedName), "safe text");
        com.ses.entity.FileSecurityMetadata metadata = new com.ses.entity.FileSecurityMetadata();
        metadata.setId(10L);
        metadata.setTenantId("default");
        metadata.setStoredName(storedName);
        metadata.setFileKind(FileKind.PROJECT_EMAIL.name());
        metadata.setStorageState("QUARANTINED");
        com.ses.mapper.FileSecurityMetadataMapper mapper = org.mockito.Mockito.mock(
                com.ses.mapper.FileSecurityMetadataMapper.class);
        org.mockito.Mockito.when(mapper.selectByStoredName("default", storedName)).thenReturn(metadata);
        org.mockito.Mockito.when(mapper.publishAfterRescan(org.mockito.ArgumentMatchers.eq(10L),
                org.mockito.ArgumentMatchers.eq(false), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("test-scanner"))).thenReturn(1);
        com.ses.service.security.FileScanner scanner = (path, kind) ->
                com.ses.service.security.FileScanResult.clean("test-scanner");
        UploadProperties props = new UploadProperties();
        props.setBasePath(tempDir.toString());
        FileStorageServiceImpl rescannable = new FileStorageServiceImpl(props, scanner, mapper);

        assertTrue(AccountingTenantContextHolder.runWithTenant("default",
                () -> rescannable.rescan(storedName)));
        assertTrue(java.nio.file.Files.exists(tempDir.resolve("published").resolve(storedName)));
        assertFalse(java.nio.file.Files.exists(tempDir.resolve("quarantine").resolve(storedName)));
    }

    /**
     * ENT-UI-A 4: 検査できなかった再検査の結果は、まだ公開されていない行にだけ書く（ウイルスの判定は別。ENT-UI-B P2-6）。同時の別の再検査が先に公開していれば（0件）409 に
     * し、公開済みの行を隔離へ戻さない（戻すと、実体は published にあるのに誰も読めなくなる）。
     */
    @Test
    void rescan_検査できない結果は公開済みの行を隔離へ戻さない() throws java.io.IOException {
        String storedName = "racing.txt";
        java.nio.file.Files.createDirectories(tempDir.resolve("quarantine"));
        java.nio.file.Files.writeString(tempDir.resolve("quarantine").resolve(storedName), "safe text");
        com.ses.entity.FileSecurityMetadata metadata = new com.ses.entity.FileSecurityMetadata();
        metadata.setId(11L);
        metadata.setTenantId("default");
        metadata.setStoredName(storedName);
        metadata.setFileKind(FileKind.PROJECT_EMAIL.name());
        metadata.setStorageState("QUARANTINED");
        com.ses.mapper.FileSecurityMetadataMapper mapper = org.mockito.Mockito.mock(
                com.ses.mapper.FileSecurityMetadataMapper.class);
        org.mockito.Mockito.when(mapper.selectByStoredName("default", storedName)).thenReturn(metadata);
        UploadProperties props = new UploadProperties();
        props.setBasePath(tempDir.toString());
        FileStorageServiceImpl storage = new FileStorageServiceImpl(props,
                (path, kind) -> com.ses.service.security.FileScanResult.unavailable("engine down"), mapper);

        org.mockito.Mockito.when(mapper.updateRescanRejected(org.mockito.ArgumentMatchers.eq(11L),
                org.mockito.ArgumentMatchers.eq("UNAVAILABLE"), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("engine down"))).thenReturn(0, 1);
        BusinessException conflict = assertThrows(BusinessException.class,
                () -> AccountingTenantContextHolder.runWithTenant("default", () -> storage.rescan(storedName)));
        assertEquals(409, conflict.getCode());
        assertEquals("error.file.rescanConflict", conflict.getMessageKey());
        assertFalse(AccountingTenantContextHolder.runWithTenant("default", () -> storage.rescan(storedName)));
        assertTrue(java.nio.file.Files.exists(tempDir.resolve("quarantine").resolve(storedName)));
        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.never()).updateScanResult(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    /** NF07-A2b review P2-1 (a): server 生成の種別は scan できなければ quarantine に残さず、拒否を書いた metadata を論理削除する。 */
    @Test
    void store_server生成の種別はscanできなければ実体を残さずmetadataを論理削除する() throws java.io.IOException {
        com.ses.mapper.FileSecurityMetadataMapper mapper = org.mockito.Mockito.mock(
                com.ses.mapper.FileSecurityMetadataMapper.class);
        org.mockito.Mockito.doAnswer(invocation -> {
            ((com.ses.entity.FileSecurityMetadata) invocation.getArgument(0)).setId(20L);
            return 1;
        }).when(mapper).insert(org.mockito.ArgumentMatchers.any(com.ses.entity.FileSecurityMetadata.class));
        org.mockito.Mockito.when(mapper.updateScanResult(org.mockito.ArgumentMatchers.eq(20L),
                org.mockito.ArgumentMatchers.eq("QUARANTINED"), org.mockito.ArgumentMatchers.eq("UNAVAILABLE"),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenReturn(1);
        UploadProperties props = new UploadProperties();
        props.setBasePath(tempDir.toString());
        FileStorageServiceImpl unavailable = new FileStorageServiceImpl(
                props, new com.ses.service.security.impl.UnavailableFileScanner(), mapper);

        assertThrows(BusinessException.class, () -> AccountingTenantContextHolder.runWithTenant("default",
                () -> unavailable.store("{\"format\":\"x\"}".getBytes(StandardCharsets.UTF_8), "p.json",
                        FileKind.PRIVACY_EXPORT)));

        assertEquals(0, regularFileCount(tempDir.resolve("quarantine")), "server 生成の実体は quarantine に残さない");
        assertEquals(0, regularFileCount(tempDir.resolve("published")));
        org.mockito.Mockito.verify(mapper).updateScanResult(org.mockito.ArgumentMatchers.eq(20L),
                org.mockito.ArgumentMatchers.eq("QUARANTINED"), org.mockito.ArgumentMatchers.eq("UNAVAILABLE"),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verify(mapper).markDeletedForTenant(20L, "default");
    }

    /**
     * ENT-FE-C4: 汎用の取得・再scan が拒む種別は、server 生成の種別（{@code isServerGeneratedOnly}）と同じ（全ての種別で確かめる。撤去した
     * 判定 {@code isDedicatedPathOnly} と、残した判定が等価であること）。専用の経路 loadServerGenerated は、server 生成で種別が一致する時だけ。
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(FileKind.class)
    void 汎用の取得と再scanが拒む種別はserver生成の種別と同じ(FileKind kind) throws java.io.IOException {
        String storedName = "kind" + String.format("%02d", kind.ordinal()) + "00000000000000000000000000.pdf";
        com.ses.entity.FileSecurityMetadata metadata = stored(kind.name(), storedName, "PUBLISHED");
        com.ses.mapper.FileSecurityMetadataMapper mapper = mapperOf(metadata);
        FileStorageServiceImpl storage = storage(mapper);

        if (kind.isServerGeneratedOnly()) {
            assertForbidden(() -> storage.load(storedName));
            assertNotNull(inTenant(() -> storage.loadServerGenerated(storedName, kind)));
        } else {
            assertNotNull(inTenant(() -> storage.load(storedName)));
            assertForbidden(() -> storage.loadServerGenerated(storedName, kind));
        }

        metadata.setStorageState("QUARANTINED");
        if (kind.isServerGeneratedOnly()) {
            assertForbidden(() -> storage.rescan(storedName));
            assertTrue(java.nio.file.Files.exists(tempDir.resolve("quarantine").resolve(storedName)));
        } else {
            // 実体の形（拡張子・magic byte）が種別に合わなければ公開しないが、種別では拒まない（公開の移動先を空けて確かめる）
            java.nio.file.Files.delete(tempDir.resolve("published").resolve(storedName));
            inTenant(() -> storage.rescan(storedName));
        }
    }

    /** ENT-FE-C4: 保存に失敗した実体を残さず metadata を論理削除する種別は、server 生成の種別と同じ（全ての種別で確かめる）。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(FileKind.class)
    void 保存に失敗した実体を残さない種別はserver生成の種別と同じ(FileKind kind) throws Exception {
        com.ses.mapper.FileSecurityMetadataMapper mapper = org.mockito.Mockito.mock(
                com.ses.mapper.FileSecurityMetadataMapper.class);
        org.mockito.Mockito.doAnswer(invocation -> {
            ((com.ses.entity.FileSecurityMetadata) invocation.getArgument(0)).setId(41L);
            return 1;
        }).when(mapper).insert(org.mockito.ArgumentMatchers.any(com.ses.entity.FileSecurityMetadata.class));
        org.mockito.Mockito.when(mapper.updateScanResult(org.mockito.ArgumentMatchers.eq(41L),
                org.mockito.ArgumentMatchers.eq("QUARANTINED"), org.mockito.ArgumentMatchers.eq("UNAVAILABLE"),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenReturn(1);
        UploadProperties props = new UploadProperties();
        props.setBasePath(tempDir.toString());
        FileStorageServiceImpl unavailable = new FileStorageServiceImpl(
                props, new com.ses.service.security.impl.UnavailableFileScanner(), mapper);

        byte[] sample = sampleOf(kind);
        BusinessException rejected = assertThrows(BusinessException.class, () -> inTenant(() -> unavailable.store(
                sample, "sample." + extensionOf(kind), kind)));

        assertEquals("error.file.scanRejected", rejected.getMessageKey(), "scan まで進む実体で確かめる");
        assertEquals(kind.isServerGeneratedOnly() ? 0 : 1, regularFileCount(tempDir.resolve("quarantine")));
        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.times(kind.isServerGeneratedOnly() ? 1 : 0))
                .markDeletedForTenant(41L, "default");
    }

    /**
     * ENT-FE-C4: 撤去した機能の開放の署名の文書の metadata の行（{@code file_kind='FEATURE_SIGN_OFF'}）が残る DB でも、取得と再scan は拒む
     * （署名の文書を汎用の経路で開かず、知らない種別の例外で止まらない）。server 生成の専用の経路でも開かない。enum に無くても現役の種別
     * （{@code CONTRACT_DOCUMENT}）の取得は止めない。
     */
    @Test
    void 撤去した署名の文書のmetadataの行が残っても取得と再scanは拒み他の種別の取得は止めない() throws java.io.IOException {
        String storedName = "featuresignoff000000000000000001.pdf";
        com.ses.entity.FileSecurityMetadata metadata = stored("FEATURE_SIGN_OFF", storedName, "PUBLISHED");
        FileStorageServiceImpl storage = storage(mapperOf(metadata));

        assertForbidden(() -> storage.load(storedName));
        for (FileKind kind : FileKind.values()) {
            assertForbidden(() -> storage.loadServerGenerated(storedName, kind));
        }
        metadata.setStorageState("QUARANTINED");
        assertForbidden(() -> storage.rescan(storedName));
        assertTrue(java.nio.file.Files.exists(tempDir.resolve("quarantine").resolve(storedName)), "公開しない");

        String contract = "contractdocument0000000000000001.pdf";
        FileStorageServiceImpl contracts = storage(mapperOf(stored("CONTRACT_DOCUMENT", contract, "PUBLISHED")));
        assertNotNull(inTenant(() -> contracts.load(contract)));
    }

    /** ENT-FE-C4: 撤去した種別の古い行の実体は、行の持ち主の経路（保持期限の消去等）から従来どおり消せる（種別を解釈しない）。 */
    @Test
    void 撤去した署名の文書のmetadataの行が残っても実体の削除は例外で止まらない() throws java.io.IOException {
        String storedName = "featuresignoff000000000000000002.pdf";
        com.ses.entity.FileSecurityMetadata metadata = stored("FEATURE_SIGN_OFF", storedName, "PUBLISHED");
        com.ses.mapper.FileSecurityMetadataMapper mapper = mapperOf(metadata);
        org.mockito.Mockito.when(mapper.markDeletedForTenant(metadata.getId(), "default")).thenReturn(1);

        inTenant(() -> {
            storage(mapper).delete(storedName);
            return null;
        });

        assertFalse(java.nio.file.Files.exists(tempDir.resolve("published").resolve(storedName)));
        assertFalse(java.nio.file.Files.exists(tempDir.resolve("quarantine").resolve(storedName)));
    }

    private com.ses.entity.FileSecurityMetadata stored(String fileKind, String storedName, String state)
            throws java.io.IOException {
        writeFile("published", storedName);
        writeFile("quarantine", storedName);
        com.ses.entity.FileSecurityMetadata metadata = new com.ses.entity.FileSecurityMetadata();
        metadata.setId(40L);
        metadata.setTenantId("default");
        metadata.setStoredName(storedName);
        metadata.setFileKind(fileKind);
        metadata.setStorageState(state);
        metadata.setScanStatus("CLEAN");
        return metadata;
    }

    private static com.ses.mapper.FileSecurityMetadataMapper mapperOf(com.ses.entity.FileSecurityMetadata metadata) {
        com.ses.mapper.FileSecurityMetadataMapper mapper = org.mockito.Mockito.mock(
                com.ses.mapper.FileSecurityMetadataMapper.class);
        org.mockito.Mockito.when(mapper.selectByStoredName("default", metadata.getStoredName())).thenReturn(metadata);
        org.mockito.Mockito.when(mapper.updateScanResult(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(1);
        // 再scan の公開と拒否は専用の更新（ENT-UI-A 4。公開済みの行を隔離へ戻さない・同時のウイルスの判定を上書きしない）
        org.mockito.Mockito.when(mapper.publishAfterRescan(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyBoolean(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(1);
        org.mockito.Mockito.when(mapper.updateRescanRejected(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenReturn(1);
        return mapper;
    }

    private static <T> T inTenant(java.util.function.Supplier<T> action) {
        return AccountingTenantContextHolder.runWithTenant("default", action);
    }

    private static void assertForbidden(java.util.function.Supplier<?> action) {
        BusinessException forbidden = assertThrows(BusinessException.class, () -> inTenant(action));
        assertEquals(403, forbidden.getCode());
    }

    private static String extensionOf(FileKind kind) {
        for (String extension : java.util.List.of("pdf", "txt", "csv", "json", "png")) {
            if (kind.isExtensionAllowed(extension)) {
                return extension;
            }
        }
        throw new IllegalStateException(kind.name());
    }

    /** 種別の拡張子と magic byte の検査を通る実体。 */
    private static byte[] sampleOf(FileKind kind) throws java.io.IOException {
        return switch (extensionOf(kind)) {
            case "pdf" -> "%PDF-1.7\n1 0 obj<<>>endobj\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);
            case "json" -> "{\"format\":\"x\"}".getBytes(StandardCharsets.US_ASCII);
            case "csv" -> "a,b\n1,2\n".getBytes(StandardCharsets.US_ASCII);
            case "png" -> {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB),
                        "png", out);
                yield out.toByteArray();
            }
            default -> "text".getBytes(StandardCharsets.US_ASCII);
        };
    }

    /** NF07-A2b review P3-8・P2-1: 汎用の load と rescan は server 生成の種別を開かず、専用の経路は種別の一致を要する。 */
    @Test
    void load_汎用の取得と再scanはserver生成の種別を開かず専用の経路だけが読める() throws java.io.IOException {
        String storedName = "dsarpackage0000000000000000000001.json";
        java.nio.file.Files.createDirectories(tempDir.resolve("published"));
        java.nio.file.Files.writeString(tempDir.resolve("published").resolve(storedName), "{\"format\":\"x\"}");
        com.ses.entity.FileSecurityMetadata metadata = new com.ses.entity.FileSecurityMetadata();
        metadata.setId(30L);
        metadata.setTenantId("default");
        metadata.setStoredName(storedName);
        metadata.setFileKind(FileKind.PRIVACY_EXPORT.name());
        metadata.setStorageState("PUBLISHED");
        metadata.setScanStatus("CLEAN");
        com.ses.mapper.FileSecurityMetadataMapper mapper = org.mockito.Mockito.mock(
                com.ses.mapper.FileSecurityMetadataMapper.class);
        org.mockito.Mockito.when(mapper.selectByStoredName("default", storedName)).thenReturn(metadata);
        UploadProperties props = new UploadProperties();
        props.setBasePath(tempDir.toString());
        FileStorageServiceImpl storage = new FileStorageServiceImpl(props,
                (path, kind) -> com.ses.service.security.FileScanResult.clean("test-scanner"), mapper);

        BusinessException generic = assertThrows(BusinessException.class,
                () -> AccountingTenantContextHolder.runWithTenant("default", () -> storage.load(storedName)));
        assertEquals(403, generic.getCode());
        assertEquals("error.forbidden", generic.getMessageKey());
        assertNotNull(AccountingTenantContextHolder.runWithTenant("default",
                () -> storage.loadServerGenerated(storedName, FileKind.PRIVACY_EXPORT)));
        assertEquals(403, assertThrows(BusinessException.class, () -> AccountingTenantContextHolder.runWithTenant(
                "default", () -> storage.loadServerGenerated(storedName, FileKind.PHOTO))).getCode());

        metadata.setStorageState("QUARANTINED");
        java.nio.file.Files.createDirectories(tempDir.resolve("quarantine"));
        java.nio.file.Files.writeString(tempDir.resolve("quarantine").resolve(storedName), "{\"format\":\"x\"}");
        assertEquals(403, assertThrows(BusinessException.class, () -> AccountingTenantContextHolder.runWithTenant(
                "default", () -> storage.rescan(storedName))).getCode());
        assertTrue(java.nio.file.Files.exists(tempDir.resolve("quarantine").resolve(storedName)),
                "server 生成の file は再scanで公開しない");
    }

    /**
     * HYG-FINAL P3-D: 汎用経路の遮断の照会が PRIVACY_EXPORT の metadata を照会者の tenant だけで数えても、tenant をまたぐ遮断は
     * 弱まらない。他 tenant の metadata だけを持つ保存名は、汎用の load・再scan・専用経路のどれも照会者の tenant の metadata を
     * 要し、無ければ拒否する（他 tenant の行は照会もしない）。
     */
    @Test
    void load_他tenantのmetadataだけを持つ保存名は照会者のtenantでは汎用の取得も再scanも開かない() throws java.io.IOException {
        String storedName = "dsarpackage0000000000000000000002.json";
        java.nio.file.Files.createDirectories(tempDir.resolve("published"));
        java.nio.file.Files.createDirectories(tempDir.resolve("quarantine"));
        java.nio.file.Files.writeString(tempDir.resolve("published").resolve(storedName), "{\"format\":\"x\"}");
        java.nio.file.Files.writeString(tempDir.resolve("quarantine").resolve(storedName), "{\"format\":\"x\"}");
        com.ses.entity.FileSecurityMetadata metadata = new com.ses.entity.FileSecurityMetadata();
        metadata.setId(31L);
        metadata.setTenantId("tenant-b");
        metadata.setStoredName(storedName);
        metadata.setFileKind(FileKind.PRIVACY_EXPORT.name());
        metadata.setStorageState("PUBLISHED");
        metadata.setScanStatus("CLEAN");
        com.ses.mapper.FileSecurityMetadataMapper mapper = org.mockito.Mockito.mock(
                com.ses.mapper.FileSecurityMetadataMapper.class);
        org.mockito.Mockito.when(mapper.selectByStoredName("tenant-b", storedName)).thenReturn(metadata);
        UploadProperties props = new UploadProperties();
        props.setBasePath(tempDir.toString());
        FileStorageServiceImpl storage = new FileStorageServiceImpl(props,
                (path, kind) -> com.ses.service.security.FileScanResult.clean("test-scanner"), mapper);

        BusinessException generic = assertThrows(BusinessException.class,
                () -> AccountingTenantContextHolder.runWithTenant("tenant-a", () -> storage.load(storedName)));
        assertEquals(403, generic.getCode());
        assertEquals("error.file.scanNotReady", generic.getMessageKey());
        assertEquals(403, assertThrows(BusinessException.class, () -> AccountingTenantContextHolder.runWithTenant(
                "tenant-a", () -> storage.loadServerGenerated(storedName, FileKind.PRIVACY_EXPORT))).getCode());
        assertEquals(404, assertThrows(BusinessException.class, () -> AccountingTenantContextHolder.runWithTenant(
                "tenant-a", () -> storage.rescan(storedName))).getCode());
        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.never())
                .selectByStoredName(org.mockito.ArgumentMatchers.eq("tenant-b"), org.mockito.ArgumentMatchers.any());
        assertTrue(java.nio.file.Files.exists(tempDir.resolve("quarantine").resolve(storedName)));
    }

    private long regularFileCount(Path directory) {
        try (java.util.stream.Stream<Path> files = java.nio.file.Files.list(directory)) {
            return files.filter(java.nio.file.Files::isRegularFile).count();
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    private byte[] image(String format) {
        try {
            BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!ImageIO.write(image, format, out)) {
                throw new AssertionError("image writer unavailable");
            }
            return out.toByteArray();
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    private byte[] ooxml(String type) {
        Map<String, String> entries = new LinkedHashMap<>();
        String mainType = "docx".equals(type)
                ? "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"
                : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml";
        entries.put("[Content_Types].xml", "<Types><Override ContentType=\"" + mainType + "\"/></Types>");
        entries.put("_rels/.rels", "<Relationships/>");
        entries.put("docx".equals(type) ? "word/document.xml" : "xl/workbook.xml", "<root/>");
        return zip(entries);
    }

    private byte[] zip(Map<String, String> entries) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(out)) {
                for (Map.Entry<String, String> entry : entries.entrySet()) {
                    zip.putNextEntry(new ZipEntry(entry.getKey()));
                    zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
            }
            return out.toByteArray();
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    // ---------------------------------------------------------------- backup の書込み静止（RB-QUIESCE BWQ-015）

    @Test
    void store_静止中にpermitの無いthreadの保存と削除は拒否しfileを変えずpermitを持つthreadは保存できる() throws Exception {
        com.ses.backup.quiesce.BackupWriteGate gate = com.ses.backup.quiesce.BackupQuiesceTestSupport.openGate(false,
                () -> 0L, java.time.Clock.systemUTC());
        service.setBackupWriteGate(gate);
        MockMultipartFile file = new MockMultipartFile("file", "avatar.png", "image/png", image("png"));
        com.ses.backup.quiesce.BackupWritePermit permit = gate.tryAcquire(
                com.ses.backup.quiesce.BackupWritePermit.Kind.HTTP, "POST /api/files");
        StoredFile stored;
        try {
            com.ses.backup.quiesce.BackupQuiesceTestSupport.close(gate, 1, java.time.Duration.ofMinutes(5));
            stored = service.store(file, FileKind.PHOTO);
        } finally {
            permit.close();
        }
        Path published = tempDir.resolve("published").resolve(stored.getStoredName());
        assertTrue(java.nio.file.Files.exists(published), "閉じる前に permit を取った要求は保存できる");

        assertThrows(com.ses.backup.quiesce.BackupWriteQuiescedException.class,
                () -> service.store(file, FileKind.PHOTO));
        assertThrows(com.ses.backup.quiesce.BackupWriteQuiescedException.class,
                () -> AccountingTenantContextHolder.runWithTenant("default",
                        () -> service.delete(stored.getStoredName())));

        assertTrue(java.nio.file.Files.exists(published), "静止中の削除で消えない");
        try (var files = java.nio.file.Files.list(tempDir.resolve("published"))) {
            assertEquals(1, files.count(), "静止中の保存で増えない");
        }
        try (var files = java.nio.file.Files.list(tempDir.resolve("quarantine"))) {
            assertEquals(0, files.count());
        }
    }

    private FileStorageServiceImpl storage(com.ses.mapper.FileSecurityMetadataMapper mapper) {
        UploadProperties props = new UploadProperties();
        props.setBasePath(tempDir.toString());
        return new FileStorageServiceImpl(props,
                (path, kind) -> com.ses.service.security.FileScanResult.clean("test-scanner"), mapper);
    }

    private Path writeFile(String directory, String storedName) throws java.io.IOException {
        java.nio.file.Files.createDirectories(tempDir.resolve(directory));
        Path path = tempDir.resolve(directory).resolve(storedName);
        java.nio.file.Files.write(path, "%PDF-1.7\n%%EOF\n".getBytes(StandardCharsets.US_ASCII));
        return path;
    }
}
