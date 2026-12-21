package com.aies.service;

import com.aies.config.FileStoreProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UploadLengthTest {
    @Test
    void verifiesLengthsIncludingFinalChunk(@TempDir Path dir) throws Exception {
        var props = new FileStoreProperties();
        props.setBaseDir(dir.toString());
        var store = new FileStoreService(props);
        assertThrows(IllegalArgumentException.class, () -> store.initUpload("sample.txt", 5, 1, 3, 1, 1L));
        String id = store.initUpload("sample.txt", 5, 1, 3, 2, 1L).uploadId();
        store.requireOwner(id, 1L);
        assertThrows(com.aies.common.BusinessException.class, () -> store.requireOwner(id, 2L));
        var other = store.initUpload("sample.txt", 5, 1, 3, 2, 2L);
        org.junit.jupiter.api.Assertions.assertNotEquals(id, other.uploadId());
        var part = new MockMultipartFile("file", new byte[3]);
        store.saveChunk(id, 0, part);
        assertThrows(IllegalArgumentException.class, () -> store.saveChunk(id, 1, part));
        store.saveChunk(id, 1, new MockMultipartFile("file", new byte[2]));
        assertTrue(store.complete(id).success());
    }
}
