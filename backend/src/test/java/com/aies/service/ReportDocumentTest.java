package com.aies.service;

import com.aies.model.ReportOverviewDTO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** 重新读取导出文件，检查数值、中文、分页和空值。 */
class ReportDocumentTest {

    private ReportOverviewDTO sample() {
        var tasks = IntStream.rangeClosed(1, 60).mapToObj(i -> new ReportOverviewDTO.TaskStat(
                (long) i, "=任务" + i + " 实训成果".repeat(6), i, 1, i == 1 ? null : BigDecimal.TEN,
                new BigDecimal("55.5"))).toList();
        return new ReportOverviewDTO(tasks, ReportOverviewDTO.empty().scoreDist(),
                List.of(new ReportOverviewDTO.RadarPoint("代码质量", BigDecimal.ONE)),
                ReportOverviewDTO.empty().scoreGapDist());
    }

    @Test
    void csvRetainsColumnNamesRowsAndEscapes() {
        var dto = new ReportOverviewDTO(
                List.of(new ReportOverviewDTO.TaskStat(1L, "任务,\"甲\"", 1, 0, null,
                        new BigDecimal("1E+2"))),
                List.of(new ReportOverviewDTO.RangeCount("0-59", 1)),
                List.of(new ReportOverviewDTO.RadarPoint("代码质量", new BigDecimal("20.50"))),
                List.of(new ReportOverviewDTO.RangeCount("无复核", 1)));
        assertThat(new ReportCsvFormatter().toCsv(dto)).isEqualTo(
                "任务统计\n任务,提交数,已出分,平均分,提交率\n\"任务,\"\"甲\"\"\""
                        + ",1,0,,100\n\n成绩分布\n区间,数量\n0-59,1\n\n"
                        + "指标雷达\n指标,平均分\n代码质量,20.50\n\n分差分布\n区间,数量\n无复核,1\n");
    }

    @Test
    void workbookKeepsTextNumericTypesAndMissingScores() throws Exception {
        byte[] bytes = ReportDocument.xlsx(sample());
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            assertThat(book.getNumberOfSheets()).isEqualTo(4);
            var styles = book.getStylesSource().getCTStylesheet();
            assertThat(styles.xmlText()).contains("name=\"Normal\"");
            var first = book.getSheet("任务统计").getRow(1);
            assertThat(first.getCell(0).getCellType()).isEqualTo(CellType.STRING);
            assertThat(first.getCell(3).getCellType()).isEqualTo(CellType.BLANK);
            assertThat(first.getCell(4).getNumericCellValue()).isEqualTo(55.5);
            assertThat(book.getSheet("指标均分").getRow(1).getCell(0).getStringCellValue()).isEqualTo("代码质量");
        }
    }

    @Test
    void multiPageChinesePdfHasAllSectionsAndLastTask() throws Exception {
        assumeTrue(System.getenv("AIES_REPORT_FONT") != null
                || Files.isRegularFile(Path.of("/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc"))
                || Files.isRegularFile(Path.of(System.getenv("WINDIR") + "/Fonts/simsun.ttc")));
        byte[] bytes = ReportDocument.pdf(sample());
        try (var pdf = Loader.loadPDF(bytes)) {
            assertThat(pdf.getNumberOfPages()).isGreaterThan(1);
            assertThat(new PDFTextStripper().getText(pdf)).contains("任务统计", "任务60", "成绩分布", "代码质量", "分差分布");
        }
    }
}
