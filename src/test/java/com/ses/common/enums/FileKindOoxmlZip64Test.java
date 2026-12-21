package com.ses.common.enums;

import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #862: POI の SXSSFWorkbook / XWPFDocument が出す data descriptor（ZIP64）付き
 * OOXML を {@link FileKind#isMagicBytesAllowed} が拒否しないこと。あわせて、検証を
 * 中央ディレクトリ方式へ変えても偽装・改変・zip bomb・危険エントリを拒否し続けること。
 */
class FileKindOoxmlZip64Test {

    private static final String XLSX_CONTENT_TYPES = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
            <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
            </Types>""";

    /** スキルシートExcel出力と同じ SXSSFWorkbook 生成物（提案出力・再取込の両経路が通る形）。 */
    @Test
    void SXSSFWorkbook生成xlsxを受理する() throws IOException {
        byte[] xlsx;
        try (SXSSFWorkbook workbook = new SXSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            workbook.createSheet("スキルシート").createRow(0).createCell(0).setCellValue("山田 太郎");
            workbook.write(out);
            workbook.dispose();
            xlsx = out.toByteArray();
        }
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", xlsx)).isTrue();
        // 拡張子偽装は従来どおり拒否する
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("docx", xlsx)).isFalse();
    }

    /** 通常の XSSFWorkbook 生成物も引き続き受理する。 */
    @Test
    void XSSFWorkbook生成xlsxを受理する() throws IOException {
        byte[] xlsx;
        try (XSSFWorkbook workbook = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            workbook.createSheet("スキルシート").createRow(0).createCell(0).setCellValue("山田 太郎");
            workbook.write(out);
            xlsx = out.toByteArray();
        }
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", xlsx)).isTrue();
    }

    /** 同型の docx（POI XWPFDocument 生成物）も受理し、xlsx 偽装は拒否する。 */
    @Test
    void XWPFDocument生成docxを受理する() throws IOException {
        byte[] docx;
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.createParagraph().createRun().setText("職務経歴書");
            document.write(out);
            docx = out.toByteArray();
        }
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("docx", docx)).isTrue();
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", docx)).isFalse();
    }

    @Test
    void 必須エントリや種別が合わないzipは拒否する() {
        // workbook が無い
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", storedZip(List.of(
                entry("[Content_Types].xml", XLSX_CONTENT_TYPES),
                entry("_rels/.rels", "<Relationships/>"))))).isFalse();
        // Content_Types が docx 種別なのに xlsx として出す
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", storedZip(List.of(
                entry("[Content_Types].xml",
                        "<Types><Override ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>"),
                entry("_rels/.rels", "<Relationships/>"),
                entry("xl/workbook.xml", "<workbook/>"))))).isFalse();
        // word と xl の両方を持つ
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", storedZip(List.of(
                entry("[Content_Types].xml", XLSX_CONTENT_TYPES),
                entry("_rels/.rels", "<Relationships/>"),
                entry("xl/workbook.xml", "<workbook/>"),
                entry("word/document.xml", "<document/>"))))).isFalse();
    }

    @Test
    void 危険エントリと重複と末尾付加は拒否する() {
        List<String[]> base = List.of(
                entry("[Content_Types].xml", XLSX_CONTENT_TYPES),
                entry("_rels/.rels", "<Relationships/>"),
                entry("xl/workbook.xml", "<workbook/>"));
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", storedZip(base))).isTrue();

        List<String[]> externalLink = new ArrayList<>(base);
        externalLink.add(entry("xl/externalLinks/externalLink1.xml", "<externalLink/>"));
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", storedZip(externalLink))).isFalse();

        List<String[]> macro = new ArrayList<>(base);
        macro.add(entry("xl/vbaProject.bin", "macro"));
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", storedZip(macro))).isFalse();

        List<String[]> traversal = new ArrayList<>(base);
        traversal.add(entry("../evil.xml", "evil"));
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", storedZip(traversal))).isFalse();

        List<String[]> duplicate = new ArrayList<>(base);
        duplicate.add(entry("xl/workbook.xml", "<workbook/>"));
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", storedZip(duplicate))).isFalse();

        byte[] valid = storedZip(base);
        byte[] appended = java.util.Arrays.copyOf(valid, valid.length + 4);
        System.arraycopy("junk".getBytes(StandardCharsets.UTF_8), 0, appended, valid.length, 4);
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", appended)).isFalse();

        byte[] truncated = java.util.Arrays.copyOf(valid, valid.length - 10);
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", truncated)).isFalse();
    }

    @Test
    void 中央ディレクトリの宣言と実体が違うものは拒否する() {
        byte[] valid = storedZip(List.of(
                entry("[Content_Types].xml", XLSX_CONTENT_TYPES),
                entry("_rels/.rels", "<Relationships/>"),
                entry("xl/workbook.xml", "<workbook/>")));

        // CRC を改変（実体と宣言の不一致）
        byte[] crcTampered = valid.clone();
        int central = indexOfCentral(crcTampered, "xl/workbook.xml");
        crcTampered[central + 16] ^= 0xFF;
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", crcTampered)).isFalse();

        // 展開後サイズ宣言を上限超えに改変（zip bomb の宣言時点で拒否）
        byte[] sizeTampered = valid.clone();
        int central2 = indexOfCentral(sizeTampered, "xl/workbook.xml");
        long huge = 41L * 1024 * 1024;
        for (int i = 0; i < 4; i++) {
            sizeTampered[central2 + 24 + i] = (byte) (huge >>> (8 * i));
        }
        assertThat(FileKind.SKILL_SHEET.isMagicBytesAllowed("xlsx", sizeTampered)).isFalse();
    }

    private static String[] entry(String name, String body) {
        return new String[]{name, body};
    }

    /** 中央ディレクトリ内で指定エントリのヘッダ位置を探す。 */
    private static int indexOfCentral(byte[] zip, String name) {
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i + 46 + nameBytes.length <= zip.length; i++) {
            if (zip[i] == 0x50 && zip[i + 1] == 0x4B && zip[i + 2] == 0x01 && zip[i + 3] == 0x02
                    && java.util.Arrays.equals(zip, i + 46, i + 46 + nameBytes.length,
                            nameBytes, 0, nameBytes.length)) {
                return i;
            }
        }
        throw new IllegalStateException("central header not found: " + name);
    }

    /** STORED 方式の最小ZIPを組み立てる（重複名など ZipOutputStream が作れない形も作れる）。 */
    private static byte[] storedZip(List<String[]> entries) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<byte[]> centrals = new ArrayList<>();
        for (String[] e : entries) {
            byte[] name = e[0].getBytes(StandardCharsets.UTF_8);
            byte[] body = e[1].getBytes(StandardCharsets.UTF_8);
            CRC32 crc = new CRC32();
            crc.update(body);
            int localOffset = out.size();
            writeInt(out, 0x04034B50);
            writeShort(out, 20);
            writeShort(out, 0x0800); // UTF-8
            writeShort(out, 0); // STORED
            writeShort(out, 0);
            writeShort(out, 0);
            writeInt(out, (int) crc.getValue());
            writeInt(out, body.length);
            writeInt(out, body.length);
            writeShort(out, name.length);
            writeShort(out, 0);
            out.writeBytes(name);
            out.writeBytes(body);

            ByteArrayOutputStream central = new ByteArrayOutputStream();
            writeInt(central, 0x02014B50);
            writeShort(central, 20);
            writeShort(central, 20);
            writeShort(central, 0x0800);
            writeShort(central, 0);
            writeShort(central, 0);
            writeShort(central, 0);
            writeInt(central, (int) crc.getValue());
            writeInt(central, body.length);
            writeInt(central, body.length);
            writeShort(central, name.length);
            writeShort(central, 0);
            writeShort(central, 0);
            writeShort(central, 0);
            writeShort(central, 0);
            writeInt(central, 0);
            writeInt(central, localOffset);
            central.writeBytes(name);
            centrals.add(central.toByteArray());
        }
        int centralOffset = out.size();
        for (byte[] central : centrals) {
            out.writeBytes(central);
        }
        int centralSize = out.size() - centralOffset;
        writeInt(out, 0x06054B50);
        writeShort(out, 0);
        writeShort(out, 0);
        writeShort(out, entries.size());
        writeShort(out, entries.size());
        writeInt(out, centralSize);
        writeInt(out, centralOffset);
        writeShort(out, 0);
        return out.toByteArray();
    }

    private static void writeShort(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        writeShort(out, value & 0xFFFF);
        writeShort(out, (value >>> 16) & 0xFFFF);
    }
}
