package com.aies.service;

import com.aies.common.BusinessException;
import com.aies.common.ErrorCode;
import com.aies.config.FileStoreProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/** 作业上传暂存区。磁盘为准，Redis 缓存进度并协调双实例合并。 */
@Slf4j
@Service
public class SubmissionParts {
    private static final int BLOCK = 512 * 1024;
    private static final int LIMIT = 20 * 1024 * 1024;
    private static final Duration TTL = Duration.ofDays(2);
    private static final String HASH = "[a-f0-9]{64}";
    private static final DefaultRedisScript<Long> UNLOCK = new DefaultRedisScript<>(
            "if redis.call('get',KEYS[1])==ARGV[1] then return redis.call('del',KEYS[1]) else return 0 end",
            Long.class);
    private final Path root;
    private final StringRedisTemplate redis;

    public SubmissionParts(FileStoreProperties config, StringRedisTemplate redis) {
        this.root = Path.of(config.getBaseDir()).resolve("submission-parts");
        this.redis = redis;
    }

    /**
     * @param hash 整件 SHA-256
     * @param size 总字节数
     * @param hashes 从零开始的有序分片摘要
     */
    public record Manifest(String hash, int size, List<String> hashes) {
    }

    /**
     * @param ready 已校验完整文件
     * @param missing 待补传的分片
     */
    public record Progress(boolean ready, List<Integer> missing) {
    }

    private static void require(boolean test) {
        if (!test) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "文件大小、分片或摘要不一致，请重新选择文件");
        }
    }

    private Path directory(long user, String hash, int size) {
        require(size > 0 && size <= LIMIT && hash != null && hash.matches(HASH));
        return root.resolve(user + "-" + hash + "-" + size);
    }

    private static String key(Path dir) {
        return "aies:parts:" + dir.getFileName();
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean matches(byte[] bytes, String hash) {
        return HexFormat.of().formatHex(digest().digest(bytes)).equals(hash);
    }

    private static boolean healthy(Path path, int size, String hash) throws IOException {
        if (!Files.isRegularFile(path) || Files.size(path) != size) {
            return false;
        }
        MessageDigest md = digest();
        try (InputStream in = Files.newInputStream(path)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(md.digest()).equals(hash);
    }

    private static int length(int size, int index) {
        require(index >= 0 && index <= (size - 1) / BLOCK);
        return Math.min(BLOCK, size - index * BLOCK);
    }

    private static void publish(Path temp, Path target) throws IOException {
        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    public void put(long user, String hash, int size, int index, String partHash, MultipartFile part)
            throws IOException {
        Path dir = directory(user, hash, size);
        require(part.getSize() == length(size, index) && partHash.matches(HASH));
        byte[] bytes = part.getBytes();
        require(bytes.length == part.getSize() && matches(bytes, partHash));
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, "part", ".tmp");
        try {
            Files.write(tmp, bytes);
            publish(tmp, dir.resolve(String.valueOf(index)));
            redis.opsForHash().put(key(dir), String.valueOf(index), partHash);
            redis.expire(key(dir), TTL);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    public Progress inspect(long user, Manifest m, boolean merge) throws IOException {
        Path dir = directory(user, m.hash(), m.size());
        require(m.hashes() != null && m.hashes().size() == (m.size() - 1) / BLOCK + 1
                && m.hashes().stream().allMatch(h -> h != null && h.matches(HASH)));
        Files.createDirectories(dir);
        Files.setLastModifiedTime(dir, FileTime.fromMillis(System.currentTimeMillis()));
        String token = lock(dir);
        if (token == null) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "文件正在合并，请稍后重试");
        }
        try {
            Path ready = dir.resolve("ready");
            if (!healthy(ready, m.size(), m.hash())) {
                List<Integer> missing = new ArrayList<>();
                for (int i = 0; i < m.hashes().size(); i++) {
                    if (!healthy(dir.resolve(String.valueOf(i)), length(m.size(), i), m.hashes().get(i))) {
                        missing.add(i);
                    }
                }
                if (!merge || !missing.isEmpty()) {
                    redis.opsForHash().put(key(dir), "missingAtLastCheck", missing.toString());
                    redis.expire(key(dir), TTL);
                    return new Progress(false, missing);
                }
                assemble(dir, m, ready);
            }
            redis.opsForHash().put(key(dir), "missingAtLastCheck", "[]");
            redis.opsForHash().put(key(dir), "ready", m.hash());
            redis.expire(key(dir), TTL);
            for (int i = 0; i < m.hashes().size(); i++) {
                Files.deleteIfExists(dir.resolve(String.valueOf(i)));
            }
            return new Progress(true, List.of());
        } finally {
            unlock(dir, token);
        }
    }

    private void assemble(Path dir, Manifest m, Path ready) throws IOException {
        Path tmp = Files.createTempFile(dir, "merge", ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(tmp)) {
                for (int i = 0; i < m.hashes().size(); i++) {
                    Files.copy(dir.resolve(String.valueOf(i)), out);
                }
            }
            require(healthy(tmp, m.size(), m.hash()));
            publish(tmp, ready);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private String lock(Path dir) {
        String token = UUID.randomUUID().toString();
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key(dir) + ":lock", token,
                Duration.ofMinutes(2))) ? token : null;
    }

    private void unlock(Path dir, String token) {
        redis.execute(UNLOCK, List.of(key(dir) + ":lock"), token);
    }

    public MultipartFile materialize(long user, String hash, int size, String name, String mime) throws IOException {
        Path ready = directory(user, hash, size).resolve("ready");
        require(Files.isRegularFile(ready) && Files.size(ready) == size);
        byte[] data = Files.readAllBytes(ready);
        require(data.length == size && matches(data, hash));
        return new MultipartFile() {
            @Override
            public String getName() {
                return "file";
            }

            @Override
            public String getOriginalFilename() {
                return name;
            }

            @Override
            public String getContentType() {
                return mime;
            }

            @Override
            public boolean isEmpty() {
                return data.length == 0;
            }

            @Override
            public long getSize() {
                return data.length;
            }

            @Override
            public byte[] getBytes() {
                return data.clone();
            }

            @Override
            public InputStream getInputStream() {
                return new ByteArrayInputStream(data);
            }

            @Override
            public void transferTo(File dest) throws IOException {
                Files.write(dest.toPath(), data);
            }

        };
    }

    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT10M")
    public void cleanup() throws IOException {
        if (!Files.isDirectory(root)) {
            return;
        }
        long cutoff = System.currentTimeMillis() - TTL.toMillis();
        try (var dirs = Files.list(root)) {
            for (Path dir : dirs.filter(d -> d.getFileName().toString().matches("[0-9]+-" + HASH + "-[0-9]+"))
                    .toList()) {
                if (!Files.isDirectory(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                        || Files.getLastModifiedTime(dir).toMillis() >= cutoff) {
                    continue;
                }
                String token = lock(dir);
                if (token != null) {
                    try {
                        expire(dir, cutoff);
                    } catch (IOException ex) {
                        log.warn("暂存清理将在下一周期重试", ex);
                    } finally {
                        unlock(dir, token);
                    }
                }
            }
        }
    }

    private void expire(Path dir, long cutoff) throws IOException {
        if (Files.getLastModifiedTime(dir).toMillis() < cutoff) {
            try (var files = Files.list(dir)) {
                for (Path file : files.toList()) {
                    Files.deleteIfExists(file);
                }
            }
            Files.deleteIfExists(dir);
            redis.delete(key(dir));
        }
    }
}
