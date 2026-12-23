package com.ses.service.export;

import com.ses.dto.export.ContractExportDto;
import com.ses.dto.export.MonthlyRevenueDto;
import com.ses.dto.invoice.AgingReportDto;
import com.ses.entity.Engineer;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataFormat;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Excel(.xlsx)帳票出力サービス。
 * SXSSFWorkbook(ストリーミング)を使用し、生成後は必ず dispose() で一時ファイルを解放する。
 */
@Service
public class ExcelExportService {

    /** 見出し・状態表示名を日本語画面と同じ表示名で出す（#1010）。未配線sliceでは既定の日本語表示名。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;

    /** 出力の文言。画面の表示言語に依らず日本語に固定する（#1031）。 */
    private String message(String key, String japaneseDefault, Object... args) {
        return messageSource == null
                ? java.text.MessageFormat.format(japaneseDefault, args)
                : messageSource.getMessage(key, args, japaneseDefault,
                        java.util.Locale.JAPANESE);
    }

    /** 要員一覧ヘッダー（画面の列名と同じキー）。末尾は退社日（#1018）。 */
    private String[] engineerHeaders() {
        return new String[]{
                message("engineer.name", "氏名"), message("engineer.nameKana", "フリガナ"),
                message("engineer.status", "稼働状態"), message("engineer.employmentType", "雇用形態"),
                message("engineer.experience", "経験年数"), message("engineer.expectedPrice", "希望単価"),
                message("engineer.availableDate", "稼働可能日"), "退社日"};
    }

    /** 契約一覧ヘッダー（画面の列名と同じキー）。 */
    private String[] contractHeaders() {
        return new String[]{
                message("contract.contractNo", "契約番号"),
                message("dashboard.list.col.engineer", "要員名"),
                message("project.name", "案件名"), message("invoice.table.customerName", "顧客名"),
                message("contract.contractType", "契約形態"),
                message("contract.startDate", "契約開始日"), message("contract.endDate", "契約終了日"),
                message("dashboard.profit.col.selling_price", "売上単価"),
                message("dashboard.profit.col.cost_price", "原価"),
                message("common.status", "ステータス")};
    }

    private String[] revenueHeaders() {
        return new String[]{
                message("invoice.filter.month", "対象月"),
                message("managementAccounting.revenue", "売上"),
                message("managementAccounting.grossProfit", "粗利"),
                message("export.revenue.category", "区分")};
    }

    private String[] agingHeaders() {
        return new String[]{
                message("invoice.aging.customer", "顧客名"), message("invoice.aging.unsent", "未送付"),
                message("invoice.aging.notDue", "期限内"), message("invoice.aging.d1to30", "1-30日"),
                message("invoice.aging.d31to60", "31-60日"), message("invoice.aging.d61to90", "61-90日"),
                message("invoice.aging.d91plus", "91日以上"), message("invoice.aging.noDueDate", "期限未設定"),
                message("invoice.aging.balance", "残高計")};
    }

    /** 要員一覧画面（SES.i18n.e engineerStatus）と同じ表示名。未知はそのまま。 */
    private String engineerStatusLabel(String status) {
        if (status == null || status.isBlank()) return "";
        return switch (status) {
            case "稼動中" -> message("enum.engineerStatus.active", "稼働中");
            case "Bench" -> message("enum.engineerStatus.bench", "待機");
            case "提案中" -> message("enum.engineerStatus.proposing", "提案中");
            case "退場予定" -> message("enum.engineerStatus.retiring", "離任予定");
            case "営業中" -> message("enum.engineerStatus.sales", "営業中");
            case "退職" -> message("enum.engineerStatus.resigned", "退職");
            default -> status;
        };
    }

    private String employmentTypeLabel(String type) {
        if (type == null || type.isBlank()) return "";
        return switch (type) {
            case "正社員" -> message("enum.employmentType.regular", "正社員");
            case "契約社員" -> message("enum.employmentType.contract", "契約社員");
            case "BP" -> message("enum.employmentType.bp", "BP");
            default -> type;
        };
    }

    /** 契約一覧画面（contract.js statusLabel）と同じ表示名。 */
    private String contractStatusLabel(String status) {
        if (status == null || status.isBlank()) return "";
        return switch (status) {
            case "準備中" -> message("contract.status.preparing", "準備中");
            case "稼動中" -> message("contract.status.active", "稼働中");
            case "終了" -> message("contract.status.ended", "終了");
            case "解約" -> message("contract.status.cancelled", "解約");
            default -> status;
        };
    }

    private String contractTypeLabel(String type) {
        if (type == null || type.isBlank()) return "";
        return switch (type) {
            case "準委任" -> message("contract.contractType.quasiMandate", "準委任");
            case "請負" -> message("contract.contractType.contract", "請負");
            case "派遣" -> message("contract.contractType.dispatch", "派遣");
            default -> type;
        };
    }

    /**
     * 要員一覧をExcel化する。
     */
    public byte[] exportEngineers(List<Engineer> rows) {
        try (SXSSFWorkbook workbook = new SXSSFWorkbook()) {
            Sheet sheet = workbook.createSheet(message("engineer.list", "要員一覧"));
            CellStyle dateStyle = createDateStyle(workbook);
            CellStyle numberStyle = createNumberStyle(workbook);

            createHeaderRow(workbook, sheet, engineerHeaders());
            sheet.setColumnWidth(0, 20 * 256);
            sheet.setColumnWidth(1, 20 * 256);
            sheet.setColumnWidth(2, 14 * 256);
            sheet.setColumnWidth(3, 14 * 256);
            sheet.setColumnWidth(4, 12 * 256);
            sheet.setColumnWidth(5, 14 * 256);
            sheet.setColumnWidth(6, 16 * 256);
            sheet.setColumnWidth(7, 16 * 256);

            int rowIndex = 1;
            for (Engineer e : rows) {
                Row row = sheet.createRow(rowIndex++);
                row.createCell(0).setCellValue(sanitize(e.getFullName()));
                row.createCell(1).setCellValue(sanitize(e.getFullNameKana()));
                row.createCell(2).setCellValue(sanitize(engineerStatusLabel(e.getStatus())));
                row.createCell(3).setCellValue(sanitize(employmentTypeLabel(e.getEmploymentType())));

                Cell expCell = row.createCell(4);
                if (e.getExperienceYears() != null) {
                    expCell.setCellValue(e.getExperienceYears());
                }

                Cell priceCell = row.createCell(5);
                setBigDecimalCell(priceCell, e.getExpectedUnitPrice(), numberStyle);

                Cell dateCell = row.createCell(6);
                setDateCell(dateCell, e.getAvailableDate(), dateStyle);
                setDateCell(row.createCell(7), e.getResignedAt(), dateStyle);
            }

            return writeToBytes(workbook);
        } catch (IOException ex) {
            throw new UncheckedIOException("要員一覧Excel生成に失敗しました", ex);
        }
    }

    /** 要員一覧を指定された出力先へ直接書き込む（大量出力用）。 */
    public void streamEngineers(List<Engineer> rows, OutputStream output) {
        streamEngineers(List.of(rows), output);
    }

    /** 要員一覧を複数バッチから1つのExcelへ直接書き込む。 */
    public void streamEngineers(Iterable<List<Engineer>> batches, OutputStream output) {
        SXSSFWorkbook workbook = new SXSSFWorkbook();
        try {
            Sheet sheet = createEngineerSheet(workbook);
            CellStyle dateStyle = createDateStyle(workbook);
            CellStyle numberStyle = createNumberStyle(workbook);
            int[] rowIndex = {1};
            for (List<Engineer> rows : batches) {
                writeEngineerRows(sheet, rows, dateStyle, numberStyle, rowIndex);
            }
            workbook.write(output);
            output.flush();
        } catch (IOException ex) {
            throw new UncheckedIOException("要員一覧Excel生成に失敗しました", ex);
        } finally {
            workbook.dispose();
            try {
                workbook.close();
            } catch (IOException ex) {
                // dispose() を優先し、close時の後続例外は既に発生した出力エラーを隠さない。
            }
        }
    }

    /**
     * 契約一覧をExcel化する。
     */
    public byte[] exportContracts(List<ContractExportDto> rows) {
        try (SXSSFWorkbook workbook = new SXSSFWorkbook()) {
            Sheet sheet = workbook.createSheet(message("contract.list", "契約一覧"));
            CellStyle dateStyle = createDateStyle(workbook);
            CellStyle numberStyle = createNumberStyle(workbook);

            createHeaderRow(workbook, sheet, contractHeaders());
            sheet.setColumnWidth(0, 16 * 256);
            sheet.setColumnWidth(1, 16 * 256);
            sheet.setColumnWidth(2, 24 * 256);
            sheet.setColumnWidth(3, 20 * 256);
            sheet.setColumnWidth(4, 12 * 256);
            sheet.setColumnWidth(5, 14 * 256);
            sheet.setColumnWidth(6, 14 * 256);
            sheet.setColumnWidth(7, 14 * 256);
            sheet.setColumnWidth(8, 14 * 256);
            sheet.setColumnWidth(9, 12 * 256);

            int rowIndex = 1;
            for (ContractExportDto dto : rows) {
                Row row = sheet.createRow(rowIndex++);
                row.createCell(0).setCellValue(sanitize(dto.getContractNo()));
                row.createCell(1).setCellValue(sanitize(dto.getEngineerName()));
                row.createCell(2).setCellValue(sanitize(dto.getProjectName()));
                row.createCell(3).setCellValue(sanitize(dto.getCustomerName()));
                row.createCell(4).setCellValue(sanitize(contractTypeLabel(dto.getContractType())));

                setDateCell(row.createCell(5), dto.getStartDate(), dateStyle);
                setDateCell(row.createCell(6), dto.getEndDate(), dateStyle);
                setBigDecimalCell(row.createCell(7), dto.getSellingPrice(), numberStyle);
                setBigDecimalCell(row.createCell(8), dto.getCostPrice(), numberStyle);

                row.createCell(9).setCellValue(sanitize(contractStatusLabel(dto.getStatus())));
            }

            return writeToBytes(workbook);
        } catch (IOException ex) {
            throw new UncheckedIOException("契約一覧Excel生成に失敗しました", ex);
        }
    }

    /** 契約一覧を指定された出力先へ直接書き込む（大量出力用）。 */
    public void streamContracts(List<ContractExportDto> rows, OutputStream output) {
        streamContracts(List.of(rows), output);
    }

    /** 契約一覧を複数バッチから1つのExcelへ直接書き込む。 */
    public void streamContracts(Iterable<List<ContractExportDto>> batches, OutputStream output) {
        SXSSFWorkbook workbook = new SXSSFWorkbook();
        try {
            Sheet sheet = createContractSheet(workbook);
            CellStyle dateStyle = createDateStyle(workbook);
            CellStyle numberStyle = createNumberStyle(workbook);
            int[] rowIndex = {1};
            for (List<ContractExportDto> rows : batches) {
                writeContractRows(sheet, rows, dateStyle, numberStyle, rowIndex);
            }
            workbook.write(output);
            output.flush();
        } catch (IOException ex) {
            throw new UncheckedIOException("契約一覧Excel生成に失敗しました", ex);
        } finally {
            workbook.dispose();
            try {
                workbook.close();
            } catch (IOException ex) {
                // dispose() を優先し、close時の後続例外は既に発生した出力エラーを隠さない。
            }
        }
    }

    /**
     * 月次売上レポートをExcel化する。
     */
    public byte[] exportMonthlyRevenue(int fiscalYear, List<MonthlyRevenueDto> rows) {
        try (SXSSFWorkbook workbook = new SXSSFWorkbook()) {
            Sheet sheet = workbook.createSheet(message("export.revenue.sheet", "{0}年度 月次売上レポート",
                    String.valueOf(fiscalYear)));
            CellStyle numberStyle = createNumberStyle(workbook);

            createHeaderRow(workbook, sheet, revenueHeaders());
            sheet.setColumnWidth(0, 16 * 256);
            sheet.setColumnWidth(1, 16 * 256);
            sheet.setColumnWidth(2, 16 * 256);
            sheet.setColumnWidth(3, 12 * 256);

            int rowIndex = 1;
            long totalSales = 0;
            long totalProfit = 0;
            boolean profitComplete = true;
            for (MonthlyRevenueDto dto : rows) {
                Row row = sheet.createRow(rowIndex++);
                row.createCell(0).setCellValue(sanitize(dto.getLabel()));

                Cell salesCell = row.createCell(1);
                salesCell.setCellValue(dto.getSales());
                salesCell.setCellStyle(numberStyle);
                totalSales += dto.getSales();

                // 原価を見られない利用者の出力では粗利は空欄（0円と読ませない。#626）
                if (dto.getProfit() != null) {
                    Cell profitCell = row.createCell(2);
                    profitCell.setCellValue(dto.getProfit());
                    profitCell.setCellStyle(numberStyle);
                    totalProfit += dto.getProfit();
                } else {
                    profitComplete = false;
                }

                row.createCell(3).setCellValue(dto.isActual() ? message("dashboard.chart.actual", "実績") : message("dashboard.chart.estimate", "見込み"));
            }

            // #1013: エイジングと同様に末尾へ合計行を出す。区分は実績/見込みが混在しうるため空欄。
            // 粗利は1行でも空欄（原価非表示）なら部分合計を全体の合計と読ませないよう空欄にする。
            Font boldFont = workbook.createFont();
            boldFont.setBold(true);
            CellStyle boldStyle = workbook.createCellStyle();
            boldStyle.setFont(boldFont);
            CellStyle boldNumberStyle = createNumberStyle(workbook);
            boldNumberStyle.setFont(boldFont);

            Row totalRow = sheet.createRow(rowIndex);
            Cell totalLabel = totalRow.createCell(0);
            totalLabel.setCellValue(message("invoice.table.total", "合計"));
            totalLabel.setCellStyle(boldStyle);

            Cell totalSalesCell = totalRow.createCell(1);
            totalSalesCell.setCellValue(totalSales);
            totalSalesCell.setCellStyle(boldNumberStyle);

            if (profitComplete) {
                Cell totalProfitCell = totalRow.createCell(2);
                totalProfitCell.setCellValue(totalProfit);
                totalProfitCell.setCellStyle(boldNumberStyle);
            }

            return writeToBytes(workbook);
        } catch (IOException ex) {
            throw new UncheckedIOException("月次売上レポートExcel生成に失敗しました", ex);
        }
    }

    /**
     * エイジング(債権年齢)レポートをExcel化する。
     * 顧客ごとの未回収残高を経過区分別に並べ、末尾に合計行を出す。
     */
    public byte[] exportAging(AgingReportDto report) {
        try (SXSSFWorkbook workbook = new SXSSFWorkbook()) {
            Sheet sheet = workbook.createSheet(message("export.aging.sheet", "エイジングレポート"));
            CellStyle numberStyle = createNumberStyle(workbook);

            createHeaderRow(workbook, sheet, agingHeaders());
            sheet.setColumnWidth(0, 24 * 256);
            for (int i = 1; i < agingHeaders().length; i++) {
                sheet.setColumnWidth(i, 14 * 256);
            }

            int rowIndex = 1;
            if (report != null && report.getRows() != null) {
                for (AgingReportDto.Row r : report.getRows()) {
                    Row row = sheet.createRow(rowIndex++);
                    row.createCell(0).setCellValue(sanitize(r.getCustomerName()));
                    setBigDecimalCell(row.createCell(1), r.getUnsent(), numberStyle);
                    setBigDecimalCell(row.createCell(2), r.getNotDue(), numberStyle);
                    setBigDecimalCell(row.createCell(3), r.getD1to30(), numberStyle);
                    setBigDecimalCell(row.createCell(4), r.getD31to60(), numberStyle);
                    setBigDecimalCell(row.createCell(5), r.getD61to90(), numberStyle);
                    setBigDecimalCell(row.createCell(6), r.getD91plus(), numberStyle);
                    setBigDecimalCell(row.createCell(7), r.getNoDueDate(), numberStyle);
                    setBigDecimalCell(row.createCell(8), r.getBalance(), numberStyle);
                }
            }

            if (report != null && report.getTotal() != null) {
                AgingReportDto.Row t = report.getTotal();
                Row row = sheet.createRow(rowIndex);
                row.createCell(0).setCellValue(message("invoice.table.total", "合計"));
                setBigDecimalCell(row.createCell(1), t.getUnsent(), numberStyle);
                setBigDecimalCell(row.createCell(2), t.getNotDue(), numberStyle);
                setBigDecimalCell(row.createCell(3), t.getD1to30(), numberStyle);
                setBigDecimalCell(row.createCell(4), t.getD31to60(), numberStyle);
                setBigDecimalCell(row.createCell(5), t.getD61to90(), numberStyle);
                setBigDecimalCell(row.createCell(6), t.getD91plus(), numberStyle);
                setBigDecimalCell(row.createCell(7), t.getNoDueDate(), numberStyle);
                setBigDecimalCell(row.createCell(8), t.getBalance(), numberStyle);
            }

            return writeToBytes(workbook);
        } catch (IOException ex) {
            throw new UncheckedIOException("エイジングレポートExcel生成に失敗しました", ex);
        }
    }

    /**
     * ヘッダー行(row 0)を作成し、太字フォントを適用する。
     */
    private void createHeaderRow(SXSSFWorkbook workbook, Sheet sheet, String... headers) {
        Font headerFont = workbook.createFont();
        headerFont.setBold(true);

        CellStyle headerStyle = workbook.createCellStyle();
        headerStyle.setFont(headerFont);

        Row headerRow = sheet.createRow(0);
        for (int i = 0; i < headers.length; i++) {
            Cell cell = headerRow.createCell(i);
            cell.setCellValue(headers[i]);
            cell.setCellStyle(headerStyle);
        }
    }

    private Sheet createEngineerSheet(SXSSFWorkbook workbook) {
        Sheet sheet = workbook.createSheet(message("engineer.list", "要員一覧"));
        createHeaderRow(workbook, sheet, engineerHeaders());
        setEngineerColumnWidths(sheet);
        return sheet;
    }

    private void writeEngineerRows(Sheet sheet, List<Engineer> rows, CellStyle dateStyle,
                                   CellStyle numberStyle, int[] rowIndex) {
        for (Engineer e : rows) {
            Row row = sheet.createRow(rowIndex[0]++);
            row.createCell(0).setCellValue(sanitize(e.getFullName()));
            row.createCell(1).setCellValue(sanitize(e.getFullNameKana()));
            row.createCell(2).setCellValue(sanitize(engineerStatusLabel(e.getStatus())));
            row.createCell(3).setCellValue(sanitize(employmentTypeLabel(e.getEmploymentType())));
            Cell expCell = row.createCell(4);
            if (e.getExperienceYears() != null) {
                expCell.setCellValue(e.getExperienceYears());
            }
            setBigDecimalCell(row.createCell(5), e.getExpectedUnitPrice(), numberStyle);
            setDateCell(row.createCell(6), e.getAvailableDate(), dateStyle);
            setDateCell(row.createCell(7), e.getResignedAt(), dateStyle);
        }
    }

    private Sheet createContractSheet(SXSSFWorkbook workbook) {
        Sheet sheet = workbook.createSheet(message("contract.list", "契約一覧"));
        createHeaderRow(workbook, sheet, contractHeaders());
        setContractColumnWidths(sheet);
        return sheet;
    }

    private void writeContractRows(Sheet sheet, List<ContractExportDto> rows, CellStyle dateStyle,
                                   CellStyle numberStyle, int[] rowIndex) {
        for (ContractExportDto dto : rows) {
            Row row = sheet.createRow(rowIndex[0]++);
            row.createCell(0).setCellValue(sanitize(dto.getContractNo()));
            row.createCell(1).setCellValue(sanitize(dto.getEngineerName()));
            row.createCell(2).setCellValue(sanitize(dto.getProjectName()));
            row.createCell(3).setCellValue(sanitize(dto.getCustomerName()));
            row.createCell(4).setCellValue(sanitize(contractTypeLabel(dto.getContractType())));
            setDateCell(row.createCell(5), dto.getStartDate(), dateStyle);
            setDateCell(row.createCell(6), dto.getEndDate(), dateStyle);
            setBigDecimalCell(row.createCell(7), dto.getSellingPrice(), numberStyle);
            setBigDecimalCell(row.createCell(8), dto.getCostPrice(), numberStyle);
            row.createCell(9).setCellValue(sanitize(contractStatusLabel(dto.getStatus())));
        }
    }

    private void setEngineerColumnWidths(Sheet sheet) {
        sheet.setColumnWidth(0, 20 * 256);
        sheet.setColumnWidth(1, 20 * 256);
        sheet.setColumnWidth(2, 14 * 256);
        sheet.setColumnWidth(3, 14 * 256);
        sheet.setColumnWidth(4, 12 * 256);
        sheet.setColumnWidth(5, 14 * 256);
        sheet.setColumnWidth(6, 16 * 256);
        sheet.setColumnWidth(7, 16 * 256);
    }

    private void setContractColumnWidths(Sheet sheet) {
        sheet.setColumnWidth(0, 16 * 256);
        sheet.setColumnWidth(1, 16 * 256);
        sheet.setColumnWidth(2, 24 * 256);
        sheet.setColumnWidth(3, 20 * 256);
        sheet.setColumnWidth(4, 12 * 256);
        sheet.setColumnWidth(5, 14 * 256);
        sheet.setColumnWidth(6, 14 * 256);
        sheet.setColumnWidth(7, 14 * 256);
        sheet.setColumnWidth(8, 14 * 256);
        sheet.setColumnWidth(9, 12 * 256);
    }

    private CellStyle createDateStyle(SXSSFWorkbook workbook) {
        DataFormat format = workbook.createDataFormat();
        CellStyle style = workbook.createCellStyle();
        style.setDataFormat(format.getFormat("yyyy/mm/dd"));
        return style;
    }

    private CellStyle createNumberStyle(SXSSFWorkbook workbook) {
        DataFormat format = workbook.createDataFormat();
        CellStyle style = workbook.createCellStyle();
        style.setDataFormat(format.getFormat("#,##0"));
        return style;
    }

    private void setDateCell(Cell cell, LocalDate date, CellStyle dateStyle) {
        if (date != null) {
            cell.setCellValue(date);
            cell.setCellStyle(dateStyle);
        }
    }

    private void setBigDecimalCell(Cell cell, BigDecimal value, CellStyle numberStyle) {
        if (value != null) {
            cell.setCellValue(value.doubleValue());
            cell.setCellStyle(numberStyle);
        }
    }

    /**
     * セル値として書き込む文字列をサニタイズする。
     * null は空文字に変換し、さらに Excel/CSV数式インジェクション対策として
     * セル先頭が「=」「+」「-」「@」「タブ」で始まる場合は先頭にシングルクォートを付与し、
     * Excel側で数式として評価されず文字列として表示されるようにする
     * (要員名・案件名・顧客名などユーザー入力に起因する値を含むため必須の対策)。
     */
    private String sanitize(String value) {
        if (value == null) {
            return "";
        }
        // CsvUtils.sanitizeForSpreadsheet と同じく先頭空白を読み飛ばした文字で判定する。
        int start = 0;
        while (start < value.length() && " \t\r\n\u3000".indexOf(value.charAt(start)) >= 0) {
            start++;
        }
        if (start < value.length() && "=+-@".indexOf(value.charAt(start)) >= 0) {
            return "'" + value;
        }
        return value;
    }

    private byte[] writeToBytes(SXSSFWorkbook workbook) throws IOException {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            workbook.write(baos);
            return baos.toByteArray();
        } finally {
            workbook.dispose();
        }
    }
}
