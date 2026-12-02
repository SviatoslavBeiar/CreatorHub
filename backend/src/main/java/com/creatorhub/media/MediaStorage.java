package com.creatorhub.media;

interface MediaStorage {
    void put(String key, byte[] image);

    byte[] read(String key, int expectedSize);

    void delete(String key);
}
