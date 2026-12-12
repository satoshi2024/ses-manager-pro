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

    @Test
    void Workbookストリーム内の暗号化とマクロシートとAutoOpenを拒否する() throws IOException {
        // FILEPASS（RC4 暗号化）
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xls",
                oleWithWorkbook(bof(), record(0x002F, new byte[6])))).isFalse();
        // Excel 4.0 マクロシート（BOUNDSHEET の種別 1）
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xls",
                oleWithWorkbook(bof(), boundSheet(0x01)))).isFalse();
        // Auto_Open の定義名
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xls",
                oleWithWorkbook(bof(), boundSheet(0x00), nameRecord("Auto_Open")))).isFalse();
        // 通常のワークシートだけなら通る
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xls",
                oleWithWorkbook(bof(), boundSheet(0x00), nameRecord("Print_Titles")))).isTrue();
        // 組み込み名コードの Auto_Open（BIFF8 の標準の入り方）も拒否する
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xls",
                oleWithWorkbook(bof(), boundSheet(0x00), builtinNameRecord(0x01)))).isFalse();
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xls",
                oleWithWorkbook(bof(), boundSheet(0x00), builtinNameRecord(0x0A)))).isFalse();
        // 組み込み名でも Print_Area（0x06）は通る
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xls",
                oleWithWorkbook(bof(), boundSheet(0x00), builtinNameRecord(0x06)))).isTrue();
    }

    @Test
    void 外部リンクやDDEのあるxlsとxlsxを拒否する() throws IOException {
        // SUPBOOK の外部参照（virtPath に DDE の参照先）と EXTERNNAME の DDE 項目
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xls",
                oleWithWorkbook(bof(), boundSheet(0x00), supBookExternal("cmd|'/c calc'!A0")))).isFalse();
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xls",
                oleWithWorkbook(bof(), boundSheet(0x00), record(0x0023, new byte[]{0x02, 0, 0, 0})))).isFalse();
        // 自ブック参照の SUPBOOK（cch=0x0401）は通常の xls にも入るため通る
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xls",
                oleWithWorkbook(bof(), boundSheet(0x00), record(0x01AE, new byte[]{1, 0, 0x01, 0x04})))).isTrue();
        // xlsx の xl/externalLinks（DDE リンクもここに入る）
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", xlsx(false))).isTrue();
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", xlsx(true))).isFalse();
    }


    /** 外部参照の SUPBOOK（ctab=0、cch=virtPath の文字数、8bit 文字列）。 */
    private static byte[] supBookExternal(String virtPath) {
        byte[] path = virtPath.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] data = new byte[5 + path.length];
        data[2] = (byte) path.length;
        System.arraycopy(path, 0, data, 5, path.length);
        return record(0x01AE, data);
    }

    private static byte[] xlsx(boolean externalLink) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook()) {
            wb.createSheet("スキルシート").createRow(0).createCell(0).setCellValue("氏名");
            wb.write(out);
        }
        if (!externalLink) {
            return out.toByteArray();
        }
        ByteArrayOutputStream rewritten = new ByteArrayOutputStream();
        try (java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(
                new ByteArrayInputStream(out.toByteArray()));
             java.util.zip.ZipOutputStream zout = new java.util.zip.ZipOutputStream(rewritten)) {
            java.util.zip.ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                zout.putNextEntry(new java.util.zip.ZipEntry(entry.getName()));
                zip.transferTo(zout);
                zout.closeEntry();
            }
            zout.putNextEntry(new java.util.zip.ZipEntry("xl/externalLinks/externalLink1.xml"));
            zout.write("<externalLink/>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zout.closeEntry();
        }
        return rewritten.toByteArray();
    }

    private static byte[] record(int sid, byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(sid & 0xFF);
        out.write((sid >> 8) & 0xFF);
        out.write(data.length & 0xFF);
        out.write((data.length >> 8) & 0xFF);
        out.write(data, 0, data.length);
        return out.toByteArray();
    }

    private static byte[] bof() {
        byte[] data = new byte[16];
        data[0] = 0x00;
        data[1] = 0x06;
        data[2] = 0x05;
        return record(0x0809, data);
    }

    private static byte[] boundSheet(int type) {
        byte[] name = "Sheet1".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] data = new byte[8 + name.length];
        data[5] = (byte) type;
        data[6] = (byte) name.length;
        System.arraycopy(name, 0, data, 8, name.length);
        return record(0x0085, data);
    }

    private static byte[] nameRecord(String name) {
        byte[] chars = name.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] data = new byte[15 + chars.length];
        data[3] = (byte) chars.length;
        System.arraycopy(chars, 0, data, 15, chars.length);
        return record(0x0018, data);
    }

    /** 組み込み名の NAME レコード（grbit の fBuiltin ビット＋1 バイトの名前コード）。 */
    private static byte[] builtinNameRecord(int code) {
        byte[] data = new byte[16];
        data[0] = 0x20; // grbit: fBuiltin
        data[3] = 1;    // 名前の長さ
        data[15] = (byte) code;
        return record(0x0018, data);
    }

    private static byte[] oleWithWorkbook(byte[]... records) throws IOException {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        for (byte[] r : records) {
            stream.write(r);
        }
        try (POIFSFileSystem fs = new POIFSFileSystem(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            fs.createDocument(new ByteArrayInputStream(stream.toByteArray()), "Workbook");
            fs.writeFilesystem(out);
            return out.toByteArray();
        }
    }
}
