package com.creatorhub.media;

import java.io.InputStream;
import java.nio.file.Path;

public interface MediaStorage {
    void put(String key, byte[] image);

    byte[] read(String key, int expectedSize);

    void put(String key, Path file, long size, String contentType);

    InputStream open(String key, long offset, long length);

    void delete(String key);
}
