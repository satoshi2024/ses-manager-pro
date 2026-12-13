package com.ses.importcenter.foundation;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackInputStream;
import java.io.PushbackReader;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** BOM/Shift_JISを明示選択して読み取る、上限付きstream CSV parser。 */
public final class SesCsvParser {
    private final ImportLimits limits;

    public SesCsvParser() { this(ImportLimits.DEFAULT); }
    public SesCsvParser(ImportLimits limits) { this.limits = limits; }

    public ParseSummary parse(InputStream source, String fileName, ImportEntity entity,
                              ImportEncoding encoding, Consumer<SourceRow> rowConsumer) throws IOException {
        return parseInternal(source, fileName, entity, encoding, null, rowConsumer);
    }

    /** 明示mappingだけを適用する。既存F2 parse入口のschema header規則は変更しない。 */
    public ParseSummary parseMapped(InputStream source, String fileName, ImportEntity entity,
                                    ImportEncoding encoding, Map<String, String> sourceToCanonical,
                                    Consumer<SourceRow> rowConsumer) throws IOException {
        if (sourceToCanonical == null || sourceToCanonical.isEmpty()) {
            throw new IllegalArgumentException("明示header mappingが必要です");
        }
        return parseInternal(source, fileName, entity, encoding, Map.copyOf(sourceToCanonical), rowConsumer);
    }

    /**
     * 見出し行だけを読む（#389。検証の前にCSVの列と対応表が合うか確かめ、合わない対応表を
     * ジョブへ束縛して二度と検証できなくなることを防ぐ）。本文の行は読まない。
     */
    public List<String> readHeader(InputStream source, String fileName, ImportEncoding encoding) throws IOException {
        if (source == null || fileName == null || encoding == null) {
            throw new IllegalArgumentException("入力source、file名、encodingが必要です");
        }
        String lowerName = fileName.toLowerCase(java.util.Locale.ROOT);
        if (!lowerName.endsWith(".csv")) throw new CsvFormatException("CSV以外の拡張子は受け付けません");
        BoundedInputStream bounded = new BoundedInputStream(source, limits.maxSourceBytes());
        PushbackInputStream bytes = new PushbackInputStream(bounded, 4);
        byte[] prefix = bytes.readNBytes(4);
        if (prefix.length >= 2 && prefix[0] == 'P' && prefix[1] == 'K') {
            throw new CsvFormatException("ZIP/XLSX形式の入力は受け付けません");
        }
        boolean bom = prefix.length >= 3 && (prefix[0] & 0xff) == 0xef
                && (prefix[1] & 0xff) == 0xbb && (prefix[2] & 0xff) == 0xbf;
        if (bom && encoding != ImportEncoding.UTF8) {
            throw new CsvFormatException("UTF-8 BOMと選択encodingが一致しません");
        }
        int offset = bom ? 3 : 0;
        if (prefix.length > offset) bytes.unread(prefix, offset, prefix.length - offset);
        var decoder = encoding.charset().newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        try (Reader raw = new InputStreamReader(bytes, decoder); PushbackReader reader = new PushbackReader(raw, 1)) {
            List<String> header = new RecordReader(reader, limits.maxFieldChars(), limits.maxColumns()).next();
            if (header == null) throw new CsvFormatException("headerがありません");
            return List.copyOf(header);
        } catch (java.nio.charset.CharacterCodingException exception) {
            throw new CsvFormatException("選択encodingで復号できません", exception);
        }
    }

    private ParseSummary parseInternal(InputStream source, String fileName, ImportEntity entity,
                                       ImportEncoding encoding, Map<String, String> sourceToCanonical,
                                       Consumer<SourceRow> rowConsumer) throws IOException {
        if (source == null || fileName == null || entity == null || encoding == null || rowConsumer == null) {
            throw new IllegalArgumentException("入力source、file名、entity、encoding、row consumerが必要です");
        }
        String lowerName = fileName.toLowerCase(java.util.Locale.ROOT);
        if (!lowerName.endsWith(".csv")) throw new CsvFormatException(CsvFormatException.Reason.EXTENSION, "CSV以外の拡張子は受け付けません");
        if (lowerName.endsWith(".xlsx") || lowerName.endsWith(".xls")) {
            throw new CsvFormatException(CsvFormatException.Reason.EXTENSION, "XLSX/XLSは受け付けません");
        }
        MessageDigest digest = sha256();
        DigestInputStream digestStream = new DigestInputStream(new BoundedInputStream(source, limits.maxSourceBytes()), digest);
        PushbackInputStream bytes = new PushbackInputStream(digestStream, 4);
        byte[] prefix = bytes.readNBytes(4);
        if (prefix.length >= 2 && prefix[0] == 'P' && prefix[1] == 'K') {
            throw new CsvFormatException(CsvFormatException.Reason.ZIP_FORMAT, "ZIP/XLSX形式の入力は受け付けません");
        }
        boolean bom = prefix.length >= 3 && (prefix[0] & 0xff) == 0xef
                && (prefix[1] & 0xff) == 0xbb && (prefix[2] & 0xff) == 0xbf;
        if (bom && encoding != ImportEncoding.UTF8) {
            throw new CsvFormatException(CsvFormatException.Reason.BOM_ENCODING_MISMATCH, "UTF-8 BOMと選択encodingが一致しません");
        }
        int offset = bom ? 3 : 0;
        if (prefix.length > offset) bytes.unread(prefix, offset, prefix.length - offset);
        var decoder = encoding.charset().newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        try (Reader raw = new InputStreamReader(bytes, decoder); PushbackReader reader = new PushbackReader(raw, 1)) {
            RecordReader records = new RecordReader(reader, limits.maxFieldChars(), limits.maxColumns());
            List<String> header = records.next();
            if (header == null) throw new CsvFormatException(CsvFormatException.Reason.NO_HEADER, "headerがありません");
            SesImportV1Schema.Definition definition = SesImportV1Schema.definition(entity);
            if (sourceToCanonical == null) validateHeader(header, definition);
            else validateMappedHeader(header, definition, sourceToCanonical);
            long physicalRows = 0;
            long emptySkipped = 0;
            long accepted = 0;
            for (List<String> values; (values = records.next()) != null;) {
                physicalRows++;
                if (physicalRows > limits.maxRows()) throw new CsvFormatException(CsvFormatException.Reason.ROW_LIMIT, "最大source row数を超過しました");
                if (values.stream().allMatch(String::isEmpty)) { emptySkipped++; continue; }
                if (values.size() != header.size()) throw new CsvFormatException(CsvFormatException.Reason.COLUMN_COUNT_MISMATCH,
                        "headerとdata rowの列数が一致しません: row=" + physicalRows, Long.toString(physicalRows + 1));
                Map<String, String> mapped = new LinkedHashMap<>();
                for (int i = 0; i < header.size(); i++) {
                    String outputHeader = sourceToCanonical == null ? header.get(i) : sourceToCanonical.get(header.get(i));
                    mapped.put(outputHeader, values.get(i));
                }
                String rowHash = hashRow(values);
                rowConsumer.accept(new SourceRow(physicalRows, rowHash, mapped));
                accepted++;
            }
            String sourceHash = HexFormat.of().formatHex(digest.digest());
            return new ParseSummary(sourceHash, physicalRows, accepted, emptySkipped,
                    records.logicalRecords(), bom, encoding);
        } catch (java.nio.charset.CharacterCodingException exception) {
            throw new CsvFormatException(CsvFormatException.Reason.ENCODING, "選択encodingで復号できません", exception);
        }
    }

    private static void validateHeader(List<String> header, SesImportV1Schema.Definition definition) throws IOException {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String field : header) {
            if (field.isBlank()) throw new CsvFormatException(CsvFormatException.Reason.BLANK_HEADER, "空headerは受け付けません");
            if (!seen.add(field)) throw new CsvFormatException(CsvFormatException.Reason.DUPLICATE_HEADER, "重複headerを拒否しました: " + field, safeDetail(field));
            if (!definition.allowedHeaders().contains(field)) throw new CsvFormatException(CsvFormatException.Reason.UNKNOWN_HEADER, "未知headerを拒否しました: " + field, safeDetail(field));
        }
        for (String required : definition.requiredHeaders()) {
            if (!seen.contains(required)) throw new CsvFormatException(CsvFormatException.Reason.MISSING_REQUIRED_HEADER, "必須headerがありません: " + required, safeDetail(required));
        }
    }

    private static void validateMappedHeader(List<String> header, SesImportV1Schema.Definition definition,
                                             Map<String, String> sourceToCanonical) throws IOException {
        Set<String> seen = new java.util.HashSet<>();
        Set<String> targets = new java.util.HashSet<>();
        for (String sourceHeader : header) {
            if (sourceHeader.isBlank() || !seen.add(sourceHeader)) {
                throw new CsvFormatException(CsvFormatException.Reason.DUPLICATE_HEADER, "空または重複headerを拒否しました", safeDetail(sourceHeader));
            }
            String canonical = sourceToCanonical.get(sourceHeader);
            if (canonical == null || !definition.allowedHeaders().contains(canonical) || !targets.add(canonical)) {
                throw new CsvFormatException(CsvFormatException.Reason.HEADER_MAPPING_MISMATCH, "header mappingが不正です", Integer.toString(header.size()), Integer.toString(sourceToCanonical.size()));
            }
        }
        if (seen.size() != sourceToCanonical.size() || !seen.containsAll(sourceToCanonical.keySet())
                || !targets.containsAll(definition.requiredHeaders())) {
            throw new CsvFormatException(CsvFormatException.Reason.HEADER_MAPPING_MISMATCH, "header mappingがsource schemaと一致しません", Integer.toString(header.size()), Integer.toString(sourceToCanonical.size()));
        }
    }

    static String hashRow(List<String> values) {
        MessageDigest digest = sha256();
        for (String value : values) {
            byte[] bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
            digest.update(bytes);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException exception) { throw new IllegalStateException("SHA-256が利用できません", exception); }
    }

    public record ParseSummary(String sourceSha256, long physicalRows, long sourceRows,
                               long emptySkipped, long logicalRecords, boolean utf8Bom,
                               ImportEncoding encoding) { }

    /** 表示・logへ出してよい列名の写し（制御文字を除き64文字まで。原文の値は含めない。#390）。 */
    static String safeDetail(String value) {
        if (value == null) return "";
        String cleaned = value.replaceAll("[\\p{Cntrl}]", "").strip();
        return cleaned.length() <= 64 ? cleaned : cleaned.substring(0, 64);
    }

    /**
     * CSV形式の誤り。理由（{@link Reason}）と表示してよい詳細（列名・行番号・列数だけ）を持ち、
     * 呼出側が原因別の文言へ写せるようにする（#390。以前は全て同じ汎用文言で、logにも理由が残らなかった）。
     */
    public static final class CsvFormatException extends IOException {
        public enum Reason {
            UNKNOWN_HEADER, MISSING_REQUIRED_HEADER, DUPLICATE_HEADER, BLANK_HEADER, NO_HEADER,
            COLUMN_COUNT_MISMATCH, ROW_LIMIT, BYTE_LIMIT, FIELD_LIMIT, COLUMN_LIMIT,
            ENCODING, BOM_ENCODING_MISMATCH, STRUCTURE, EXTENSION, ZIP_FORMAT,
            HEADER_MAPPING_MISMATCH, OTHER
        }

        private final Reason reason;
        private final String detail;
        private final String detail2;

        public CsvFormatException(String message) { this(Reason.OTHER, message, null, null, null); }
        public CsvFormatException(String message, Throwable cause) { this(Reason.OTHER, message, null, null, cause); }
        public CsvFormatException(Reason reason, String message) { this(reason, message, null, null, null); }
        public CsvFormatException(Reason reason, String message, String detail) {
            this(reason, message, detail, null, null);
        }
        public CsvFormatException(Reason reason, String message, String detail, String detail2) {
            this(reason, message, detail, detail2, null);
        }
        public CsvFormatException(Reason reason, String message, Throwable cause) {
            this(reason, message, null, null, cause);
        }

        private CsvFormatException(Reason reason, String message, String detail, String detail2, Throwable cause) {
            super(message, cause);
            this.reason = reason == null ? Reason.OTHER : reason;
            this.detail = detail;
            this.detail2 = detail2;
        }

        public Reason reason() { return reason; }
        /** 列名・行番号・CSVの列数（表示してよいものだけ）。無ければnull。 */
        public String detail() { return detail; }
        /** 対応表の列数（{@link Reason#HEADER_MAPPING_MISMATCH}の時だけ）。 */
        public String detail2() { return detail2; }
    }

    private static final class BoundedInputStream extends FilterInputStream {
        private final long max;
        private long count;
        private BoundedInputStream(InputStream input, long max) { super(input); this.max = max; }
        @Override public int read() throws IOException {
            int value = super.read();
            if (value >= 0 && ++count > max) throw new CsvFormatException(CsvFormatException.Reason.BYTE_LIMIT, "source byte上限を超過しました");
            return value;
        }
        @Override public int read(byte[] bytes, int off, int len) throws IOException {
            int read = super.read(bytes, off, len);
            if (read > 0 && (count += read) > max) throw new CsvFormatException(CsvFormatException.Reason.BYTE_LIMIT, "source byte上限を超過しました");
            return read;
        }
    }

    private static final class RecordReader {
        private final PushbackReader input;
        private final int maxFieldChars;
        private final int maxColumns;
        private long logicalRecords;
        private RecordReader(PushbackReader input, int maxFieldChars, int maxColumns) {
            this.input = input; this.maxFieldChars = maxFieldChars; this.maxColumns = maxColumns;
        }
        private long logicalRecords() { return logicalRecords; }

        private List<String> next() throws IOException {
            List<String> row = new ArrayList<>();
            StringBuilder field = new StringBuilder();
            State state = State.START;
            boolean sawAnything = false;
            while (true) {
                int read = input.read();
                if (read < 0) {
                    if (state == State.QUOTED) throw malformed("閉じquoteがありません");
                    if (!sawAnything && row.isEmpty() && field.isEmpty()) return null;
                    row.add(field.toString());
                    logicalRecords++;
                    checkColumns(row.size());
                    return row;
                }
                char c = (char) read;
                sawAnything = true;
                if (state == State.QUOTED) {
                    if (c == '"') {
                        int next = input.read();
                        if (next == '"') append(field, '"');
                        else { state = State.AFTER_QUOTE; if (next >= 0) input.unread(next); }
                    } else append(field, c);
                    continue;
                }
                if (state == State.AFTER_QUOTE) {
                    if (c == ',') { finishField(row, field); state = State.START; sawAnything = true; }
                    else if (c == '\r' || c == '\n') { finishField(row, field); consumeLf(c); logicalRecords++; checkColumns(row.size()); return row; }
                    else throw malformed("閉じquote後に不正な文字があります");
                    continue;
                }
                if (state == State.START && c == '"') { state = State.QUOTED; continue; }
                if (c == '"') throw malformed("quoted fieldの途中にquoteがあります");
                if (c == ',') { finishField(row, field); state = State.START; continue; }
                if (c == '\r' || c == '\n') { finishField(row, field); consumeLf(c); logicalRecords++; checkColumns(row.size()); return row; }
                append(field, c);
                state = State.UNQUOTED;
            }
        }

        private void consumeLf(char c) throws IOException {
            if (c == '\r') { int next = input.read(); if (next >= 0 && next != '\n') input.unread(next); }
        }
        private void append(StringBuilder field, char c) throws IOException {
            if (field.length() >= maxFieldChars) throw new CsvFormatException(CsvFormatException.Reason.FIELD_LIMIT, "最大field長を超過しました");
            field.append(c);
        }
        private void finishField(List<String> row, StringBuilder field) throws IOException {
            row.add(field.toString()); field.setLength(0); checkColumns(row.size());
        }
        private void checkColumns(int count) throws IOException {
            if (count > maxColumns) throw new CsvFormatException(CsvFormatException.Reason.COLUMN_LIMIT, "最大column数を超過しました");
        }
        private CsvFormatException malformed(String reason) {
            return new CsvFormatException(CsvFormatException.Reason.STRUCTURE,
                    "CSV構造が不正です（record=" + (logicalRecords + 1) + "): " + reason,
                    Long.toString(logicalRecords + 1));
        }
        private enum State { START, UNQUOTED, QUOTED, AFTER_QUOTE }
    }
}
