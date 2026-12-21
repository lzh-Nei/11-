package com.aies.service;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** 在本机识别截图。限制图像尺寸、并行度和子进程运行时间，避免挤占评分资源。 */
final class ScreenshotOcr {
    private static final int MAX_SIDE_PIXELS = 10000;
    private static final int OCR_TIMEOUT_SECONDS = 40;
    private static final int MAX_TEXT_BYTES = 1_000_000;

    static final int MAX_BYTES = 20 * 1024 * 1024;

    private ScreenshotOcr() {
    }

    static boolean supports(String ext) {
        return "png".equals(ext) || "jpg".equals(ext) || "jpeg".equals(ext);
    }

    static void validate(InputStream input, String ext) throws IOException {
        try (var image = new MemoryCacheImageInputStream(input)) {
            var readers = ImageIO.getImageReaders(image);
            if (!supports(ext) || !readers.hasNext()) {
                throw new IOException("无法读取截图");
            }
            ImageReader reader = readers.next();
            try {
                String format = "png".equals(ext) ? "png" : "jpeg";
                if (!format.equalsIgnoreCase(reader.getFormatName())) {
                    throw new IOException("图片内容与扩展名不符");
                }
                reader.setInput(image, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || width > MAX_SIDE_PIXELS || height > MAX_SIDE_PIXELS
                        || (long) width * height > 12_000_000L) {
                    throw new IOException("截图尺寸超限");
                }
            } finally {
                reader.dispose();
            }
        }
    }

    static synchronized String read(InputStream source, String ext) throws IOException {
        Path folder = Files.createTempDirectory("aies-ocr-");
        Path input = folder.resolve("screenshot");
        Path output = folder.resolve("result.txt");
        try {
            try (var out = Files.newOutputStream(input)) {
                byte[] block = new byte[8192];
                int total = 0;
                for (int n; (n = source.read(block)) != -1; ) {
                    total += n;
                    if (total > MAX_BYTES) {
                        throw new IOException("截图超过 20 MB");
                    }
                    out.write(block, 0, n);
                }
            }
            try (InputStream in = Files.newInputStream(input)) {
                validate(in, ext);
            }
            recognize(input, output);
            return Files.readString(output).strip();
        } finally {
            Files.deleteIfExists(output);
            Files.deleteIfExists(input);
            Files.deleteIfExists(folder);
        }
    }

    private static void recognize(Path input, Path output) throws IOException {
        Process worker = new ProcessBuilder("tesseract", input.toString(), "stdout", "-l", "chi_sim+eng")
                .redirectOutput(output.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            if (!worker.waitFor(OCR_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                worker.destroyForcibly().waitFor();
                throw new IOException("截图识别超时");
            }
            if (worker.exitValue() != 0 || Files.size(output) > MAX_TEXT_BYTES) {
                throw new IOException("截图文字识别失败");
            }
        } catch (InterruptedException e) {
            worker.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("截图识别已中断", e);
        }
    }
}
