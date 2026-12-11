package com.aies.util;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MD5 工具测试：字符串摘要与流摘要保持一致，覆盖跨缓冲区的大分片场景。
 */
class Md5UtilTest {

    /** 标准向量：md5("abc") 固定为 900150983cd24fb0d6963f7d28e17f72 */
    @Test
    void digestStringReturnsStandardHex() {
        assertThat(Md5Util.digest("abc")).isEqualTo("900150983cd24fb0d6963f7d28e17f72");
    }

    @Test
    void digestStringIsLowerCaseHexOf32Chars() {
        assertThat(Md5Util.digest("")).hasSize(32).matches("[0-9a-f]{32}");
    }

    @Test
    void digestStreamEqualsStringDigest() throws Exception {
        String content = "分片校验-内容-2026";
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        assertThat(Md5Util.digest(new ByteArrayInputStream(bytes))).isEqualTo(Md5Util.digest(content));
    }

    /** 超过 8192 缓冲区的数据需分多次读取，结果仍应与字符串摘要一致 */
    @Test
    void digestStreamHandlesMultipleBuffers() throws Exception {
        byte[] big = new byte[20000];
        Arrays.fill(big, (byte) 7);
        String viaStream = Md5Util.digest(new ByteArrayInputStream(big));
        String viaString = Md5Util.digest(new String(big, StandardCharsets.ISO_8859_1));
        assertThat(viaStream).hasSize(32);
        // ISO_8859_1 逐字节还原，摘要应与按字节流计算结果一致
        assertThat(viaString).isEqualTo(viaStream);
    }
}
