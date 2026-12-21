package com.aies.service;

import com.aies.model.ReportOverviewDTO;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

/** 四项聚合共享列定义，保留数值类型和缺失成绩，确保 Excel 与 PDF 口径一致。 */
public final class ReportDocument {

    private ReportDocument() {
    }

    /**
     * 业务数据表：三种报表共享每行数据，CSV 保留已有的标题与列名称。
     *
     * @param name Excel 和 PDF 标题
     * @param headers Excel 和 PDF 列名
     * @param csvName CSV 标题
     * @param csvHeaders CSV 列名
     * @param rows 数据行
     */
    record Table(String name, String[] headers, String csvName, String[] csvHeaders, List<Object[]> rows) {
    }

    static List<Table> tables(ReportOverviewDTO dto) {
        var tasks = new Table("任务统计", new String[]{"任务", "提交数", "已出分", "平均分", "提交率 (%)"},
                "任务统计", new String[]{"任务", "提交数", "已出分", "平均分", "提交率"},
                dto.tasks().stream().map(t -> new Object[]{
                        t.title(), t.submitted(), t.scored(), t.avgScore(), t.rate()}).toList());
        var scores = new Table("成绩分布", new String[]{"分数区间", "数量"},
                "成绩分布", new String[]{"区间", "数量"},
                dto.scoreDist().stream().map(r -> new Object[]{r.range(), r.count()}).toList());
        var metrics = new Table("指标均分", new String[]{"指标", "平均分"},
                "指标雷达", new String[]{"指标", "平均分"},
                dto.metricRadar().stream().map(r -> new Object[]{r.metricName(), r.avgScore()}).toList());
        var gaps = new Table("分差分布", new String[]{"分差区间", "数量"},
                "分差分布", new String[]{"区间", "数量"},
                dto.scoreGapDist().stream().map(r -> new Object[]{r.range(), r.count()}).toList());
        return List.of(tasks, scores, metrics, gaps);
    }

    public static byte[] xlsx(ReportOverviewDTO dto) throws IOException {
        try (var book = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            // POI 精简版没有命名样式的类型。按 OOXML 顺序在 cellXfs 后声明默认样式。
            var styles = book.getStylesSource().getCTStylesheet();
            if (!styles.isSetCellStyles()) {
                var formats = (styles.isSetCellXfs() ? styles.getCellXfs() : styles.addNewCellXfs()).getDomNode();
                var document = formats.getOwnerDocument();
                var named = document.createElementNS(formats.getNamespaceURI(), "cellStyles");
                named.setAttribute("count", "1");
                var normal = document.createElementNS(formats.getNamespaceURI(), "cellStyle");
                normal.setAttribute("name", "Normal");
                normal.setAttribute("builtinId", "0");
                normal.setAttribute("xfId", "0");
                named.appendChild(normal);
                formats.getParentNode().insertBefore(named, formats.getNextSibling());
            }
            var header = book.createCellStyle();
            header.setFillForegroundColor(IndexedColors.DARK_TEAL.getIndex());
            header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            var font = book.createFont();
            font.setBold(true);
            font.setColor(IndexedColors.WHITE.getIndex());
            header.setFont(font);
            var label = book.createCellStyle();
            label.setWrapText(true);
            for (Table table : tables(dto)) {
                var sheet = book.createSheet(table.name());
                sheet.createFreezePane(0, 1);
                var title = sheet.createRow(0);
                title.setHeightInPoints(24);
                for (int i = 0; i < table.headers().length; i++) {
                    sheet.setColumnWidth(i, (i == 0 ? 48 : 18) * 256);
                    var cell = title.createCell(i);
                    cell.setCellValue(table.headers()[i]);
                    cell.setCellStyle(header);
                }
                for (Object[] values : table.rows()) {
                    var row = sheet.createRow(sheet.getLastRowNum() + 1);
                    for (int i = 0; i < values.length; i++) {
                        var cell = row.createCell(i);
                        if (values[i] instanceof Number n) {
                            cell.setCellValue(n.doubleValue());
                        } else if (values[i] != null) {
                            cell.setCellStyle(label);
                            cell.setCellValue(values[i].toString());
                        }
                    }
                }
            }
            book.write(output);
            return output.toByteArray();
        }
    }

    public static byte[] pdf(ReportOverviewDTO dto) throws IOException {
        try (var report = new ReportPdf()) {
            for (Table table : tables(dto)) {
                report.section(table.name(), table.headers(), table.rows());
            }
            return report.finish();
        }
    }
}
