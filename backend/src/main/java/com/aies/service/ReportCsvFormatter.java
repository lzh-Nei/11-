package com.aies.service;

import com.aies.model.ReportOverviewDTO;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

/**
 * 报表四图 CSV 格式化（同步下载与异步导出共用，UTF-8 BOM 由调用方决定）。
 */
@Service
public class ReportCsvFormatter {
    private static final java.util.regex.Pattern NEEDS_QUOTES = java.util.regex.Pattern.compile("[,\"\n\r]");

    /** 四图数据摊平成多段 CSV（段间空行分隔，首行带列名） */
    public String toCsv(ReportOverviewDTO dto) {
        StringBuilder sb = new StringBuilder();
        for (ReportDocument.Table table : ReportDocument.tables(dto)) {
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append(table.csvName()).append('\n');
            sb.append(String.join(",", table.csvHeaders())).append('\n');
            for (Object[] row : table.rows()) {
                for (int i = 0; i < row.length; i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(cell(text(row[i])));
                }
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    private static String text(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal.toPlainString();
        }
        return value == null ? "" : value.toString();
    }

    /** CSV 单元格转义：含逗号/引号/换行时加引号并把内部引号翻倍 */
    private static String cell(String value) {
        if (value == null) {
            return "";
        }
        if (NEEDS_QUOTES.matcher(value).find()) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }
}
