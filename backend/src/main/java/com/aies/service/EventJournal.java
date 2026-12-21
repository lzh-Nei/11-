package com.aies.service;

import com.aies.config.FileStoreProperties;
import com.aies.model.SubmissionEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;

/** 两台应用共享的事件发送记录和消费凭据，仅记录业务 ID，不写作业正文。 */
@Component
@Slf4j
public class EventJournal {
    private final Path root;
    private final ObjectMapper mapper;

    public EventJournal(FileStoreProperties config, ObjectMapper mapper) {
        root = Path.of(config.getBaseDir(), "mq-events");
        this.mapper = mapper;
    }

    private Path path(String id, String suffix) {
        if (!id.matches("[a-zA-Z0-9_-]{1,128}")) {
            throw new IllegalArgumentException("事件编号格式错误");
        }
        return root.resolve(id + suffix);
    }

    public void stage(SubmissionEvent event) {
        stage(event.eventId(), ".pending", event);
    }

    public void stage(String id, String suffix, Object message) {
        try {
            Files.createDirectories(root);
            Path file = path(id, suffix);
            Path tmp = Files.createTempFile(root, "event-", ".tmp");
            try {
                Files.write(tmp, mapper.writeValueAsBytes(message), StandardOpenOption.WRITE, StandardOpenOption.SYNC);
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void confirmed(String id) {
        confirmed(id, ".pending");
    }

    public void confirmed(String id, String suffix) {
        try {
            Files.deleteIfExists(path(id, suffix));
        } catch (IOException e) {
            log.warn("确认记录清理失败，按相同事件号重试", e);
        }
    }

    public boolean consumed(String id) {
        return Files.isRegularFile(path(id, ".done"));
    }

    public void finish(String id) {
        try {
            Files.createDirectories(root);
            Files.write(path(id, ".done"), new byte[]{1}, StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, StandardOpenOption.SYNC);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public List<Path> due(Instant before) throws IOException {
        return due(before, ".pending");
    }

    public List<Path> due(Instant before, String suffix) throws IOException {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (var files = Files.list(root)) {
            return files.filter(p -> p.getFileName().toString().endsWith(suffix))
                    .filter(p -> p.toFile().lastModified() < before.toEpochMilli()).limit(50).toList();
        }
    }

    public SubmissionEvent read(Path file) throws IOException {
        return read(file, SubmissionEvent.class);
    }

    public <T> T read(Path file, Class<T> type) throws IOException {
        Files.setLastModifiedTime(file, FileTime.from(Instant.now()));
        return mapper.readValue(file.toFile(), type);
    }
}
