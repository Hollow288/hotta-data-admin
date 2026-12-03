package com.hollow.build.imagehost;

import org.springframework.http.MediaType;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

enum ImageHostFormat {
    JPEG("jpg", MediaType.IMAGE_JPEG),
    PNG("png", MediaType.IMAGE_PNG),
    GIF("gif", MediaType.IMAGE_GIF),
    WEBP("webp", MediaType.valueOf("image/webp"));

    final String extension;
    final MediaType contentType;

    ImageHostFormat(String extension, MediaType contentType) {
        this.extension = extension;
        this.contentType = contentType;
    }

    static ImageHostFormat detect(byte[] bytes) {
        if (matches(bytes, 0, new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff})) {
            return hasImageDimensions(bytes) ? JPEG : null;
        }
        if (matches(bytes, 0, new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10})) {
            return hasImageDimensions(bytes) ? PNG : null;
        }
        if (matches(bytes, 0, "GIF87a") || matches(bytes, 0, "GIF89a")) {
            return hasImageDimensions(bytes) ? GIF : null;
        }
        if (matches(bytes, 0, "RIFF") && matches(bytes, 8, "WEBP")
                && (matches(bytes, 12, "VP8 ") || matches(bytes, 12, "VP8L") || matches(bytes, 12, "VP8X"))) {
            return hasWebpContainer(bytes) ? WEBP : null;
        }
        return null;
    }

    private static boolean hasImageDimensions(byte[] bytes) {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return false;
            }
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                return reader.getWidth(0) > 0 && reader.getHeight(0) > 0;
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException ex) {
            return false;
        }
    }

    private static boolean hasWebpContainer(byte[] bytes) {
        if (bytes.length < 20) {
            return false;
        }
        var buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        long containerBytes = Integer.toUnsignedLong(buffer.getInt(4));
        long firstChunkBytes = Integer.toUnsignedLong(buffer.getInt(16));
        return containerBytes + 8 == bytes.length && firstChunkBytes > 0 && firstChunkBytes + 20 <= bytes.length;
    }

    static ImageHostFormat forExtension(String extension) {
        return Arrays.stream(values())
                .filter(format -> format.extension.equals(extension))
                .findFirst().orElseThrow();
    }

    private static boolean matches(byte[] bytes, int start, String signature) {
        return matches(bytes, start, signature.getBytes(StandardCharsets.US_ASCII));
    }

    private static boolean matches(byte[] bytes, int start, byte[] signature) {
        int end = start + signature.length;
        return bytes.length >= end && Arrays.equals(bytes, start, end, signature, 0, signature.length);
    }
}
