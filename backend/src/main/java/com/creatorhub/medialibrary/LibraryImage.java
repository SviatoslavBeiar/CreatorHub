package com.creatorhub.medialibrary;

import static com.creatorhub.medialibrary.LibraryFileTypes.little32;
import static com.creatorhub.medialibrary.LibraryFileTypes.readAscii;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.imageio.ImageIO;
import javax.imageio.stream.FileImageInputStream;

final class LibraryImage {
    private static final int MAX_DIMENSION = 7000;
    private static final long MAX_PIXELS = 24_000_000;

    private LibraryImage() {}

    static Result render(Path sourceFile, LibraryFileTypes format, Path imageFile, Path thumbnail) throws IOException {
        int orientation = orientation(sourceFile, format);
        try (var source = new FileImageInputStream(sourceFile.toFile())) {
            var readers = ImageIO.getImageReaders(source);
            if (!readers.hasNext()) {
                throw LibraryProblems.unsupported();
            }
            var reader = readers.next();
            var warnings = new AtomicBoolean();
            reader.addIIOReadWarningListener((owner, warning) -> warnings.set(true));
            try {
                reader.setInput(source, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width < 1 || height < 1 || width > MAX_DIMENSION || height > MAX_DIMENSION
                        || (long) width * height > MAX_PIXELS) {
                    throw LibraryProblems.invalid("The image exceeds the allowed dimensions or pixel count.");
                }
                var options = reader.getDefaultReadParam();
                int stride = Math.max(1, Math.max(width, height) / 2560);
                options.setSourceSubsampling(stride, stride, 0, 0);
                var decoded = reader.read(0, options);
                try {
                    if (warnings.get()) {
                        throw LibraryProblems.invalid("Choose a valid image without truncated data.");
                    }
                    boolean jpeg = format == LibraryFileTypes.JPEG;
                    var normalized = transform(decoded, orientation, 2560, !jpeg && decoded.getColorModel().hasAlpha());
                    try {
                        write(normalized, jpeg ? "jpeg" : "png", imageFile);
                        var preview = transform(normalized, 1, 480, false);
                        try {
                            write(preview, "jpeg", thumbnail);
                        } finally {
                            preview.flush();
                        }
                        return new Result(jpeg ? "image/jpeg" : "image/png", normalized.getWidth(), normalized.getHeight());
                    } finally {
                        normalized.flush();
                    }
                } finally {
                    decoded.flush();
                }
            } finally {
                reader.dispose();
            }
        } catch (IllegalArgumentException | javax.imageio.IIOException exception) {
            throw LibraryProblems.invalid("Choose a valid, supported image.");
        }
    }

    private static BufferedImage transform(BufferedImage source, int orientation, int max, boolean alpha) {
        int width = source.getWidth();
        int height = source.getHeight();
        boolean transpose = orientation >= 5;
        int orientedWidth = transpose ? height : width;
        int orientedHeight = transpose ? width : height;
        double scale = Math.min(1, (double) max / Math.max(width, height));
        int targetWidth = Math.max(1, (int) Math.round(orientedWidth * scale));
        int targetHeight = Math.max(1, (int) Math.round(orientedHeight * scale));
        var image = new BufferedImage(targetWidth, targetHeight, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            if (!alpha) {
                graphics.setColor(Color.WHITE);
                graphics.fillRect(0, 0, targetWidth, targetHeight);
            }
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.scale((double) targetWidth / orientedWidth, (double) targetHeight / orientedHeight);
            AffineTransform rotation = switch (orientation) {
                case 2 -> new AffineTransform(-1, 0, 0, 1, width, 0);
                case 3 -> new AffineTransform(-1, 0, 0, -1, width, height);
                case 4 -> new AffineTransform(1, 0, 0, -1, 0, height);
                case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
                case 6 -> new AffineTransform(0, 1, -1, 0, height, 0);
                case 7 -> new AffineTransform(0, -1, -1, 0, height, width);
                case 8 -> new AffineTransform(0, -1, 1, 0, 0, width);
                default -> new AffineTransform();
            };
            graphics.drawImage(source, rotation, null);
            return image;
        } finally {
            graphics.dispose();
        }
    }

    private static void write(BufferedImage image, String format, Path path) throws IOException {
        if (!ImageIO.write(image, format, path.toFile())) {
            throw new IllegalStateException("The selected Java image encoder is unavailable.");
        }
    }

    private static int orientation(Path path, LibraryFileTypes format) throws IOException {
        try (var input = new RandomAccessFile(path.toFile(), "r")) {
            return switch (format) {
                case JPEG -> jpegOrientation(input);
                case PNG -> chunkOrientation(input, false);
                case WEBP -> chunkOrientation(input, true);
                default -> 1;
            };
        }
    }

    private static int jpegOrientation(RandomAccessFile input) throws IOException {
        input.seek(2);
        for (int index = 0; index < 2048 && input.getFilePointer() + 4 <= input.length(); index++) {
            if (input.readUnsignedByte() != 255) {
                return 1;
            }
            int marker = input.readUnsignedByte();
            if (marker == 0xda || marker == 0xd9) {
                return 1;
            }
            if (marker == 255) {
                input.seek(input.getFilePointer() - 1);
                continue;
            }
            long length = input.readUnsignedShort() - 2L;
            long start = input.getFilePointer();
            if (length < 0 || length > input.length() - start) {
                break;
            }
            if (marker == 0xe1 && length >= 6 && "Exif\u0000\u0000".equals(readAscii(input, 6))) {
                return tiffOrientation(input, (int) length - 6);
            }
            input.seek(start + length);
        }
        return 1;
    }

    private static int chunkOrientation(RandomAccessFile input, boolean webp) throws IOException {
        input.seek(webp ? 12 : 8);
        int orientation = 1;
        for (int index = 0; index < 4096 && input.getFilePointer() + 8 <= input.length(); index++) {
            String name;
            long size;
            if (webp) {
                name = readAscii(input, 4);
                size = little32(input);
            } else {
                size = Integer.toUnsignedLong(input.readInt());
                name = readAscii(input, 4);
            }
            long start = input.getFilePointer();
            long end = start + size + (webp ? size % 2 : 4);
            if (end > input.length()) {
                throw LibraryProblems.invalid("The image is truncated.");
            }
            if ("acTL".equals(name) || "ANIM".equals(name)) {
                throw LibraryProblems.unsupported();
            }
            if ((webp ? "EXIF" : "eXIf").equals(name) && size > 7 && size <= 65_536) {
                int prefix = "Exif\u0000\u0000".equals(readAscii(input, 6)) ? 6 : 0;
                input.seek(start + prefix);
                orientation = tiffOrientation(input, (int) size - prefix);
            }
            input.seek(end);
        }
        return orientation;
    }

    private static int tiffOrientation(RandomAccessFile input, int length) throws IOException {
        if (length < 8) {
            return 1;
        }
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        ByteBuffer data = ByteBuffer.wrap(bytes);
        if (data.getShort(0) == 0x4949) {
            data.order(ByteOrder.LITTLE_ENDIAN);
        } else if (data.getShort(0) != 0x4d4d) {
            return 1;
        }
        int offset = data.getInt(4);
        if (data.getShort(2) != 42 || offset < 8 || offset > length - 2) {
            return 1;
        }
        int entries = Math.min(Short.toUnsignedInt(data.getShort(offset)), (length - offset - 2) / 12);
        for (int entry = 0; entry < entries; entry++) {
            int position = offset + 2 + entry * 12;
            if (data.getShort(position) == 0x0112 && data.getShort(position + 2) == 3 && data.getInt(position + 4) == 1) {
                short value = data.getShort(position + 8);
                return value >= 1 && value <= 8 ? value : 1;
            }
        }
        return 1;
    }

    record Result(String contentType, int width, int height) {}
}
