package com.creatorhub.medialibrary;

import static com.creatorhub.medialibrary.LibraryFileTypes.little32;
import static com.creatorhub.medialibrary.LibraryFileTypes.readAscii;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Set;

final class AudioContainers {
    private static final int[] MPEG_ONE_BITRATES = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};
    private static final int[] MPEG_TWO_BITRATES = {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160};
    private static final int[] MPEG_ONE_RATES = {44_100, 48_000, 32_000};

    private AudioContainers() {}

    static boolean wav(RandomAccessFile file) throws IOException {
        if (!"RIFF".equals(readAscii(file, 4)) || little32(file) + 8 != file.length() || !"WAVE".equals(readAscii(file, 4))) {
            return false;
        }
        int blockAlign = 0;
        for (int index = 0; index < 2048 && file.getFilePointer() + 8 <= file.length(); index++) {
            String name = readAscii(file, 4);
            long size = little32(file);
            long end = file.getFilePointer() + size + size % 2;
            if (end > file.length()) {
                return false;
            }
            if ("fmt ".equals(name)) {
                if (size < 16 || blockAlign != 0) {
                    return false;
                }
                int codec = little16(file);
                int channels = little16(file);
                long sampleRate = little32(file);
                long byteRate = little32(file);
                blockAlign = little16(file);
                int bits = little16(file);
                if (codec != 1 && codec != 3 || channels < 1 || channels > 8 || sampleRate < 1 || sampleRate > 192_000
                        || !Set.of(8, 16, 24, 32).contains(bits) || codec == 3 && bits != 32
                        || blockAlign != channels * bits / 8 || byteRate != sampleRate * blockAlign) {
                    return false;
                }
            } else if ("data".equals(name)) {
                return blockAlign > 0 && size > 0 && size % blockAlign == 0;
            }
            file.seek(end);
        }
        return false;
    }

    private static int little16(RandomAccessFile file) throws IOException {
        return Short.toUnsignedInt(Short.reverseBytes(file.readShort()));
    }

    static boolean mp3(RandomAccessFile file) throws IOException {
        if ("ID3".equals(readAscii(file, 3))) {
            int version = file.readUnsignedByte();
            file.readUnsignedByte();
            int flags = file.readUnsignedByte();
            if (version < 2 || version > 4) {
                return false;
            }
            int tagSize = 0;
            for (int index = 0; index < 4; index++) {
                int value = file.readUnsignedByte();
                if ((value & 0x80) != 0) {
                    return false;
                }
                tagSize = (tagSize << 7) | value;
            }
            file.seek(10L + tagSize + (version == 4 && (flags & 16) != 0 ? 10 : 0));
        } else {
            file.seek(0);
        }
        long start = file.getFilePointer();
        int first = frameSize(file.readInt());
        if (first < 1 || start + first > file.length()) {
            return false;
        }
        file.seek(start + first);
        if (file.getFilePointer() == file.length()) {
            return true;
        }
        if (file.length() - file.getFilePointer() == 128 && "TAG".equals(readAscii(file, 3))) {
            return true;
        }
        file.seek(start + first);
        int next = frameSize(file.readInt());
        return next > 0 && start + first + next <= file.length();
    }

    private static int frameSize(int header) {
        int version = (header >>> 19) & 3;
        int layer = (header >>> 17) & 3;
        int bitrate = (header >>> 12) & 15;
        int sampleRate = (header >>> 10) & 3;
        if ((header & 0xffe00000) != 0xffe00000 || version == 1 || layer != 1
                || bitrate == 0 || bitrate == 15 || sampleRate == 3) {
            return -1;
        }
        int rate = MPEG_ONE_RATES[sampleRate] / (version == 3 ? 1 : version == 2 ? 2 : 4);
        int bits = (version == 3 ? MPEG_ONE_BITRATES : MPEG_TWO_BITRATES)[bitrate];
        return (version == 3 ? 144_000 : 72_000) * bits / rate + ((header >>> 9) & 1);
    }

    static boolean ogg(RandomAccessFile file) throws IOException {
        if (!"OggS".equals(readAscii(file, 4)) || file.readUnsignedByte() != 0 || file.readUnsignedByte() != 2) {
            return false;
        }
        file.seek(26);
        int segments = file.readUnsignedByte();
        int firstSize = 0;
        int pageSize = 0;
        boolean firstDone = false;
        for (int index = 0; index < segments; index++) {
            int part = file.readUnsignedByte();
            pageSize += part;
            if (!firstDone) {
                firstSize += part;
                firstDone = part < 255;
            }
        }
        if (!firstDone || firstSize < 19 || file.getFilePointer() + pageSize + 27 > file.length()) {
            return false;
        }
        long packet = file.getFilePointer();
        boolean opus = "OpusHead".equals(readAscii(file, 8));
        file.seek(packet);
        boolean vorbis = file.readUnsignedByte() == 1 && "vorbis".equals(readAscii(file, 6)) && firstSize >= 30;
        file.seek(packet + pageSize);
        return (opus || vorbis) && "OggS".equals(readAscii(file, 4));
    }
}
