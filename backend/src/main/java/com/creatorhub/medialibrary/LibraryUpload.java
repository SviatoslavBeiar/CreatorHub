package com.creatorhub.medialibrary;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import com.creatorhub.medialibrary.LibraryAsset.Category;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class LibraryUpload implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(LibraryUpload.class);
    private final Path directory;
    private final Path submitted;
    private final Path normalized;
    private final Path thumbnail;

    LibraryUpload() throws IOException {
        directory = Files.createTempDirectory("creatorhub-upload-");
        submitted = directory.resolve("source");
        normalized = directory.resolve("normalized");
        thumbnail = directory.resolve("thumbnail");
    }

    Prepared prepare(InputStream input, long declaredSize, String suppliedType, String filename,
                     Category category, long maxBytes) throws IOException {
        if (declaredSize > maxBytes) {
            throw LibraryProblems.tooLarge();
        }
        long length = copyToDisk(input, maxBytes);
        if (length == 0) {
            throw LibraryProblems.invalid("Choose a nonempty file.");
        }
        LibraryFileTypes format = LibraryFileTypes.validate(submitted, category, filename, suppliedType);
        if (category != Category.IMAGE) {
            return new Prepared(submitted, length, format.mime, null, null, null, null);
        }
        LibraryImage.Result image = LibraryImage.render(submitted, format, normalized, thumbnail);
        long imageSize = Files.size(normalized);
        long thumbnailSize = Files.size(thumbnail);
        if (imageSize < 1 || imageSize > maxBytes || thumbnailSize < 1 || thumbnailSize > 2_097_152) {
            throw LibraryProblems.tooLarge();
        }
        return new Prepared(normalized, imageSize, image.contentType(), image.width(), image.height(),
                thumbnail, thumbnailSize);
    }

    private long copyToDisk(InputStream input, long maxBytes) throws IOException {
        try (var output = Files.newOutputStream(submitted)) {
            byte[] buffer = new byte[65_536];
            long total = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > maxBytes) {
                    throw LibraryProblems.tooLarge();
                }
                output.write(buffer, 0, count);
            }
            return total;
        }
    }

    @Override
    public void close() {
        for (Path path : new Path[] {thumbnail, normalized, submitted, directory}) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException exception) {
                LOG.warn("Could not remove a media upload temporary file");
            }
        }
    }

    record Prepared(Path file, long size, String contentType, Integer width, Integer height,
                    Path thumbnail, Long thumbnailSize) {}
}
