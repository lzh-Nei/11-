package com.aies.service;

import com.aies.common.BusinessException;
import com.aies.common.ErrorCode;
import com.aies.common.RoleCodes;
import com.aies.log.LogSanitizer;
import com.aies.security.LoginPrincipal;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 仅扫描共享卷的固定日志目录，每次查询限定日期、读取量和返回条数。
 * @author Codex
 */
@Service
public class LogArchiveService {
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final int MAX_ROWS = 200;
    private static final int MAX_DETAIL = 4000;
    private static final Pattern HEADER = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(\\w+)\\s+\\[.*?] \\[([^]]*)] (.*)$");
    private final Path primary;
    private final Path secondary;

    public LogArchiveService(@Value("${LOG_DIR:logs}") String directory) {
        Path here = Path.of(directory).toAbsolutePath().normalize();
        boolean second = "logs-app2".equals(here.getFileName().toString());
        primary = second ? here.resolveSibling("logs") : here;
        secondary = second ? here : here.resolveSibling("logs-app2");
    }

    public record Row(String instance, String time, String level, String traceId, String message) {
    }

    public record Page(List<Row> rows, int errors, int slow, List<String> notices) {
    }

    public Page search(LoginPrincipal actor, LocalDate date, String traceId, String level, String keyword) {
        if (actor == null || !RoleCodes.ADMIN.equals(actor.role())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        List<Row> rows = new ArrayList<>();
        List<String> notices = new ArrayList<>();
        var filter = new Filter(date.toString(), traceId.trim(), level.trim(), keyword.trim().toLowerCase(Locale.ROOT));
        read(primary, "app", filter, rows, notices);
        read(secondary, "app2", filter, rows, notices);
        var result = rows.stream().sorted(Comparator.comparing(Row::time).reversed()).limit(MAX_ROWS).toList();
        if (rows.size() > MAX_ROWS) {
            notices.add("仅返回最近 200 条匹配日志");
        }
        int errors = (int) result.stream().filter(r -> "ERROR".equals(r.level())).count();
        int slow = (int) result.stream().filter(r -> r.message().contains("慢请求:")).count();
        return new Page(result, errors, slow, notices);
    }

    private record Filter(String date, String trace, String level, String keyword) {
    }

    private void read(Path dir, String instance, Filter filter, List<Row> rows, List<String> notices) {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            notices.add(instance + " 日志目录不可用");
            return;
        }
        String prefix = "aies." + filter.date() + ".";
        try (var paths = Files.list(dir)) {
            List<Path> files = paths.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .filter(p -> p.getFileName().toString().matches("aies\\.log|"
                            + Pattern.quote(prefix) + "[0-9]+\\.log"))
                    .sorted(Comparator.comparingLong((Path p) -> p.toFile().lastModified()).reversed()).toList();
            var matches = new ArrayList<Row>();
            int remaining = MAX_BYTES;
            for (Path file : files) {
                if (remaining <= 0) {
                    notices.add(instance + " 已达到 4 MiB 检索上限");
                    break;
                }
                if (file.getFileName().toString().equals("aies.log")
                        && !filter.date().equals(LocalDate.now().toString())
                        && files.size() > 1) {
                    continue;
                }
                long size = Files.size(file);
                long offset = Math.max(0, size - remaining);
                if (offset > 0) {
                    notices.add(instance + " 文件较大，仅检索末尾片段");
                }
                var part = new LinkedList<Row>();
                scan(file, instance, filter, part, offset);
                matches.addAll(part);
                remaining -= (int) (size - offset);
                if (matches.size() > MAX_ROWS) {
                    break;
                }
            }
            rows.addAll(matches);
        } catch (IOException ex) {
            notices.add(instance + " 读取失败，请核对挂载与权限");
        }
    }

    private void scan(Path file, String instance, Filter filter, LinkedList<Row> part, long offset)
            throws IOException {
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
             var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            in.skipNBytes(offset);
            Row current = null;
            StringBuilder text = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                var m = HEADER.matcher(line);
                if (m.matches()) {
                    collect(part, filter, current, text);
                    current = null;
                    text.setLength(0);
                    boolean traceMatches = filter.trace().isEmpty() || filter.trace().equals(m.group(3));
                    boolean levelMatches = filter.level().isEmpty() || filter.level().equals(m.group(2));
                    if (m.group(1).startsWith(filter.date()) && traceMatches && levelMatches) {
                        current = new Row(instance, m.group(1), m.group(2), m.group(3), "");
                        text.append(m.group(4), 0, Math.min(MAX_DETAIL, m.group(4).length()));
                    }
                } else if (current != null && text.length() < MAX_DETAIL) {
                    text.append('\n').append(line, 0, Math.min(line.length(), MAX_DETAIL - text.length()));
                }
            }
            collect(part, filter, current, text);
        }
    }

    private void collect(LinkedList<Row> part, Filter filter, Row row, StringBuilder text) {
        if (row == null) {
            return;
        }
        String safe = LogSanitizer.sanitize(text.toString());
        if (safe.toLowerCase(Locale.ROOT).contains(filter.keyword())) {
            part.add(new Row(row.instance(), row.time(), row.level(), row.traceId(), safe));
            if (part.size() > MAX_ROWS + 1) {
                part.removeFirst();
            }
        }
    }
}
