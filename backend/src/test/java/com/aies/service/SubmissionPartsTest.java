package com.aies.service;

import com.aies.common.BusinessException;
import com.aies.config.FileStoreProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SubmissionPartsTest {
    private String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    @Test
    void anotherInstanceOwnsMergeLock(@TempDir Path root) throws Exception {
        var config = new FileStoreProperties();
        config.setBaseDir(root.toString());
        var redis = mock(StringRedisTemplate.class, RETURNS_DEEP_STUBS);
        when(redis.opsForValue().setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);
        var service = new SubmissionParts(config, redis);
        String hash = hash(new byte[1]);
        var manifest = new SubmissionParts.Manifest(hash, 1, List.of(hash));
        assertThrows(BusinessException.class, () -> service.inspect(1, manifest, true));
    }

    @Test
    void wrongFullDigestDoesNotPublish(@TempDir Path root) throws Exception {
        var config = new FileStoreProperties();
        config.setBaseDir(root.toString());
        var redis = mock(StringRedisTemplate.class, RETURNS_DEEP_STUBS);
        when(redis.opsForValue().setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        var service = new SubmissionParts(config, redis);
        String hash = hash(new byte[]{1});
        String other = hash(new byte[]{2});
        var manifest = new SubmissionParts.Manifest(hash, 1, List.of(other));
        service.put(1, hash, 1, 0, other, new MockMultipartFile("file", new byte[]{2}));
        assertThrows(BusinessException.class, () -> service.inspect(1, manifest, true));
        assertThrows(BusinessException.class, () -> service.materialize(1, hash, 1, "a.pdf", "application/pdf"));
    }

    @Test
    void orderResumeRepairReuseIsolationAndExpiry(@TempDir Path root) throws Exception {
        var config = new FileStoreProperties();
        config.setBaseDir(root.toString());
        var redis = mock(StringRedisTemplate.class, RETURNS_DEEP_STUBS);
        when(redis.opsForValue().setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        var first = new SubmissionParts(config, redis);
        var second = new SubmissionParts(config, redis);
        byte[] data = new byte[524291];
        data[524290] = 42;
        var head = new MockMultipartFile("file", Arrays.copyOf(data, 524288));
        var tail = new MockMultipartFile("file", Arrays.copyOfRange(data, 524288, data.length));
        String hash = hash(data);
        String a = hash(head.getBytes());
        String b = hash(tail.getBytes());
        int n = data.length;
        var m = new SubmissionParts.Manifest(hash, n, List.of(a, b));
        assertThrows(BusinessException.class, () -> first.put(1, hash, n, 1, a, tail));
        first.put(1, hash, n, 1, b, tail);
        assertEquals(List.of(0), second.inspect(1, m, false).missing());
        second.put(1, hash, n, 0, a, head);
        Path dir = root.resolve("submission-parts/1-" + hash + "-" + n);
        Files.write(dir.resolve("1"), new byte[3]);
        assertEquals(List.of(1), first.inspect(1, m, true).missing());
        second.put(1, hash, n, 1, b, tail);
        assertTrue(first.inspect(1, m, true).ready());
        assertTrue(second.inspect(1, m, false).ready());
        assertArrayEquals(data, second.materialize(1, hash, n, "a.pdf", "application/pdf").getBytes());
        assertFalse(Files.exists(dir.resolve("0")));
        assertEquals(List.of(0, 1), second.inspect(2, m, false).missing());
        assertThrows(BusinessException.class, () -> first.materialize(2, hash, n, "a.pdf", "application/pdf"));
        Files.setLastModifiedTime(dir, FileTime.fromMillis(1));
        first.cleanup();
        assertFalse(Files.exists(dir));
        assertTrue(Files.exists(root.resolve("submission-parts/2-" + hash + "-" + n)));
    }
}
