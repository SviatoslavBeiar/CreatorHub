package com.creatorhub.medialibrary;

import static com.creatorhub.medialibrary.LibraryAsset.Category.*;

import java.io.EOFException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

import com.creatorhub.medialibrary.LibraryAsset.Category;

enum LibraryFileTypes {
    JPEG(IMAGE, "image/jpeg", "jpg", "jpeg"),
    PNG(IMAGE, "image/png", "png"),
    WEBP(IMAGE, "image/webp", "webp"),
    MP4(VIDEO, "video/mp4", "mp4"),
    WEBM(VIDEO, "video/webm", "webm"),
    MP3(AUDIO, "audio/mpeg", "mp3"),
    WAV(AUDIO, "audio/wav", "wav"),
    OGG(AUDIO, "audio/ogg", "ogg", "oga", "opus"),
    PDF(DOCUMENT, "application/pdf", "pdf"),
    TEXT(DOCUMENT, "text/plain", "txt");

    final Category category;
    final String mime;
    private final Set<String> extensions;

    LibraryFileTypes(Category category, String mime, String... extensions) {
        this.category = category;
        this.mime = mime;
        this.extensions = Set.of(extensions);
    }

    static LibraryFileTypes validate(Path path, Category category, String filename, String suppliedType) throws IOException {
        String extension = filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        for (LibraryFileTypes candidate : values()) {
            if (category == candidate.category && candidate.extensions.contains(extension)
                    && candidate.matchesType(suppliedType)) {
                try {
                    if (candidate.matchesContent(path)) {
                        return candidate;
                    }
                } catch (EOFException exception) {
                    throw LibraryProblems.unsupported();
                }
            }
        }
        throw LibraryProblems.unsupported();
    }

    private boolean matchesType(String supplied) {
        if (supplied == null || supplied.isBlank()) {
            return true;
        }
        String base = supplied.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        return "application/octet-stream".equals(base) || mime.equals(base)
                || switch (this) {
                    case WAV -> Set.of("audio/wave", "audio/x-wav", "audio/vnd.wave").contains(base);
                    case MP3 -> "audio/mp3".equals(base);
                    case OGG -> "application/ogg".equals(base);
                    default -> false;
                };
    }

    private boolean matchesContent(Path path) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
            return switch (this) {
                case JPEG -> file.readUnsignedShort() == 0xffd8 && file.readUnsignedByte() == 0xff;
                case PNG -> file.readLong() == 0x89504E470D0A1A0AL;
                case WEBP -> webp(file);
                case MP4 -> VideoContainers.mp4(file);
                case WEBM -> VideoContainers.webm(file);
                case MP3 -> AudioContainers.mp3(file);
                case WAV -> AudioContainers.wav(file);
                case OGG -> AudioContainers.ogg(file);
                case PDF -> pdf(file);
                case TEXT -> text(path);
            };
        }
    }

    private static boolean webp(RandomAccessFile file) throws IOException {
        if (!"RIFF".equals(readAscii(file, 4)) || little32(file) + 8 != file.length() || !"WEBP".equals(readAscii(file, 4))) {
            return false;
        }
        String first = readAscii(file, 4);
        long length = little32(file);
        return file.getFilePointer() + length <= file.length()
                && ("VP8 ".equals(first) && length >= 10 || "VP8L".equals(first) && length >= 5
                || "VP8X".equals(first) && length == 10 && (file.readUnsignedByte() & 2) == 0);
    }

    private static boolean pdf(RandomAccessFile file) throws IOException {
        if (file.length() < 18 || !readAscii(file, 8).matches("%PDF-(1\\.[0-7]|2\\.0)")) {
            return false;
        }
        if (file.readUnsignedByte() != 10) {
            file.seek(8);
            if (file.readUnsignedByte() != 13) {
                return false;
            }
        }
        int tail = (int) Math.min(file.length(), 4_096);
        file.seek(file.length() - tail);
        return readAscii(file, tail).stripTrailing().endsWith("%%EOF");
    }

    private static boolean text(Path path) throws IOException {
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            var beginning = new StringBuilder(2048);
            char[] chars = new char[8192];
            int count;
            while ((count = reader.read(chars)) != -1) {
                for (int index = 0; index < count; index++) {
                    char value = chars[index];
                    if (Character.isISOControl(value) && value != '\t' && value != '\n' && value != '\r') {
                        return false;
                    }
                    if (beginning.length() < 2048) {
                        beginning.append(value);
                    }
                }
            }
            String lead = beginning.toString().replace("\uFEFF", "").stripLeading().toLowerCase(Locale.ROOT);
            return !lead.startsWith("#!") && !lead.startsWith("<") && !lead.isEmpty();
        } catch (java.nio.charset.CharacterCodingException exception) {
            return false;
        }
    }

    static String readAscii(RandomAccessFile file, int length) throws IOException {
        byte[] bytes = new byte[length];
        file.readFully(bytes);
        return new String(bytes, StandardCharsets.US_ASCII);
    }

    static long little32(RandomAccessFile file) throws IOException {
        return Integer.toUnsignedLong(Integer.reverseBytes(file.readInt()));
    }
}
