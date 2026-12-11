package com.ses.common.enums;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/** スキルシートの旧形式 Excel（xls）の受け付け。マクロ・埋め込み・暗号化のあるものと、Excel でない OLE2 文書は拒否する。 */
class FileKindLegacyExcelTest {

    @Test
    void スキルシートはxlsを受け付ける() throws IOException {
        byte[] xls = workbook();

        assertThat(FileKind.SKILL_SHEET.isExtensionAllowed("xls")).isTrue();
        assertThat(FileKind.SKILL_SHEET.isContentTypeAllowed("xls", "application/vnd.ms-excel")).isTrue();
        assertThat(FileKind.SKILL_SHEET.isContentTypeAllowed("xls", "application/octet-stream")).isFalse();
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xls", xls)).isTrue();
        assertThat(FileKind.PHOTO.isExtensionAllowed("xls")).isFalse();
    }

    @Test
    void マクロのあるxlsとExcelでないOLE2文書を拒否する() throws IOException {
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xls", withExtraEntry("_VBA_PROJECT_CUR"))).isFalse();
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xls", withExtraEntry("ObjectPool"))).isFalse();
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xls", oleWithout())).isFalse();
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xls", "not excel".getBytes())).isFalse();
        // xlsx の実体に xls の拡張子を付けたものも拒否する
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xls", new byte[]{0x50, 0x4B, 0x03, 0x04})).isFalse();
    }

    private static byte[] workbook() throws IOException {
        try (HSSFWorkbook wb = new HSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.createSheet("スキルシート").createRow(0).createCell(0).setCellValue("氏名");
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] withExtraEntry(String name) throws IOException {
        try (POIFSFileSystem fs = new POIFSFileSystem(new ByteArrayInputStream(workbook()));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            fs.getRoot().createDirectory(name);
            fs.writeFilesystem(out);
            return out.toByteArray();
        }
    }

    private static byte[] oleWithout() throws IOException {
        try (POIFSFileSystem fs = new POIFSFileSystem(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            fs.createDocument(new ByteArrayInputStream(new byte[16]), "WordDocument");
            fs.writeFilesystem(out);
            return out.toByteArray();
        }
    }
}
