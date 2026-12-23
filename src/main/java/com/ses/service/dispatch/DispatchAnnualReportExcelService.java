package com.ses.service.dispatch;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.dispatch.DispatchAnnualReportDtos;
import com.ses.entity.DispatchAnnualReportSnapshot;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.List;

/**
 * 事業報告書の書き写し用Excel（#1028）。
 *
 * <p>様式のPDFへ直接書き込むことはしない。面と欄の番号が付いた表を出し、
 * 画面とExcelの両方に「書き写し用です。提出する様式は労働局の最新のものを
 * 使ってください」と出す。文字列は文字列セルとして書き、数式として
 * 動かないようにする（=・+・-・@で始まる文字列には前に「'」を付ける）。</p>
 */
@Service
public class DispatchAnnualReportExcelService {

    public static final String TRANSCRIPTION_NOTE =
            "書き写し用です。提出する様式は労働局の最新のものを使ってください";

    private final ObjectMapper objectMapper = new ObjectMapper()
            .findAndRegisterModules();

    /** 確定snapshotから書き写し用Excelを作る。 */
    public byte[] export(DispatchAnnualReportSnapshot snapshot) {
        List<DispatchAnnualReportDtos.FaceTable> faces = readFaces(snapshot.getCellsJson());
        try (XSSFWorkbook workbook = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("書き写し用");
            int rowIndex = 0;
            rowIndex = writeRow(sheet, rowIndex,
                    List.of(TRANSCRIPTION_NOTE));
            rowIndex = writeRow(sheet, rowIndex, List.of(
                    "労働者派遣事業報告書（様式第11号）書き写し用",
                    snapshot.getOfficeName(),
                    "事業年度 " + snapshot.getFiscalYear(),
                    "様式の版 " + snapshot.getFormYear() + "年",
                    "版 " + snapshot.getVersionNo()));
            rowIndex = writeRow(sheet, rowIndex, List.of(
                    "報告対象期間", snapshot.getPeriodStartDate() + " ～ " + snapshot.getPeriodEndDate(),
                    "6月1日現在の状況の日", String.valueOf(snapshot.getJune1AsOfDate()),
                    "提出期限", String.valueOf(snapshot.getDeadlineDate())));
            if (Integer.valueOf(1).equals(snapshot.getNoResultFlag())) {
                rowIndex = writeRow(sheet, rowIndex, List.of("労働者派遣事業の実績無"));
            }
            rowIndex++;
            rowIndex = writeRow(sheet, rowIndex, List.of(
                    "面", "欄の番号", "項目", "値", "単位", "計算した値", "手修正の理由", "元の一覧の件数"));
            for (DispatchAnnualReportDtos.FaceTable face : faces) {
                for (DispatchAnnualReportDtos.Cell cell : face.getCells()) {
                    Row row = sheet.createRow(rowIndex++);
                    setString(row.createCell(0), "第" + cell.getFace() + "面");
                    setString(row.createCell(1), cell.getFieldKey());
                    setString(row.createCell(2), cell.getLabel());
                    setValue(row.createCell(3), cell.getValue());
                    setString(row.createCell(4), cell.getUnit());
                    setValue(row.createCell(5), cell.getComputedValue());
                    setString(row.createCell(6), cell.getAdjustmentReason());
                    Cell count = row.createCell(7);
                    count.setCellValue(cell.getSourceCount());
                }
            }
            sheet.setColumnWidth(2, 60 * 256);
            sheet.setColumnWidth(3, 24 * 256);
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("Excelの作成に失敗しました", e);
        }
    }

    /** 確定snapshotの面ごとの表を読む。 */
    public List<DispatchAnnualReportDtos.FaceTable> readFaces(String cellsJson) {
        if (cellsJson == null || cellsJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(cellsJson,
                    new TypeReference<List<DispatchAnnualReportDtos.FaceTable>>() {
                    });
        } catch (IOException e) {
            throw new IllegalStateException("確定snapshotの数字を読めませんでした", e);
        }
    }

    private int writeRow(Sheet sheet, int rowIndex, List<String> values) {
        Row row = sheet.createRow(rowIndex);
        for (int i = 0; i < values.size(); i++) {
            setString(row.createCell(i), values.get(i));
        }
        return rowIndex + 1;
    }

    /** 数として読める値は数セル、それ以外は文字列セルで書く。 */
    private void setValue(Cell cell, String value) {
        if (value == null || value.isBlank()) {
            setString(cell, value);
            return;
        }
        try {
            BigDecimal number = new BigDecimal(value.replace(",", ""));
            cell.setCellValue(number.doubleValue());
        } catch (NumberFormatException e) {
            setString(cell, value);
        }
    }

    /** 文字列セルとして書き、数式として動かないようにする。 */
    static void setString(Cell cell, String value) {
        String text = value == null ? "" : value;
        if (!text.isEmpty() && "=+-@\t\r".indexOf(text.charAt(0)) >= 0) {
            text = "'" + text;
        }
        cell.setCellType(CellType.STRING);
        cell.setCellValue(text);
    }
}
