package com.creatorhub.medialibrary;

import static com.creatorhub.medialibrary.LibraryFileTypes.readAscii;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Set;

final class VideoContainers {
    private static final Set<String> MP4_BRANDS = Set.of("isom", "iso2", "iso4", "iso5", "iso6", "mp41",
            "mp42", "avc1", "av01", "dash", "M4V ", "M4VH");
    private static final Set<String> MP4_CODECS = Set.of("avc1", "avc3", "av01", "vp09", "hvc1", "hev1");
    private static final Set<String> WEBM_CODECS = Set.of("V_VP8", "V_VP9", "V_AV1");

    private VideoContainers() {}

    static boolean mp4(RandomAccessFile file) throws IOException {
        Box first = nextBox(file, file.length());
        if (first == null || !"ftyp".equals(first.type()) || first.end() - first.content() < 8
                || first.end() - first.content() > 4096) {
            return false;
        }
        boolean brand = MP4_BRANDS.contains(readAscii(file, 4));
        file.readInt();
        while (file.getFilePointer() + 4 <= first.end()) {
            brand |= MP4_BRANDS.contains(readAscii(file, 4));
        }
        if (!brand || file.getFilePointer() != first.end()) {
            return false;
        }
        boolean videoTrack = false;
        boolean mediaData = false;
        file.seek(first.end());
        for (int count = 0; count < 4096 && file.getFilePointer() < file.length(); count++) {
            Box box = nextBox(file, file.length());
            if (box == null) {
                return false;
            }
            if ("moov".equals(box.type())) {
                videoTrack |= mp4HasVideoTrack(file, box.end());
            } else if ("mdat".equals(box.type())) {
                mediaData |= box.end() > box.content();
            }
            file.seek(box.end());
        }
        return videoTrack && mediaData && file.getFilePointer() == file.length();
    }

    private static boolean mp4HasVideoTrack(RandomAccessFile file, long end) throws IOException {
        for (int count = 0; count < 256 && file.getFilePointer() < end; count++) {
            Box child = nextBox(file, end);
            if (child == null) {
                return false;
            }
            if ("trak".equals(child.type())) {
                Box mdia = findBox(file, child.end(), "mdia");
                if (mdia != null) {
                    Box handler = findBox(file, mdia.end(), "hdlr");
                    if (handler != null && handler.end() - handler.content() >= 12) {
                        file.seek(handler.content() + 8);
                        if ("vide".equals(readAscii(file, 4))) {
                            file.seek(mdia.content());
                            if (mp4HasVideoCodec(file, mdia.end())) {
                                return true;
                            }
                        }
                    }
                }
            }
            file.seek(child.end());
        }
        return false;
    }

    private static boolean mp4HasVideoCodec(RandomAccessFile file, long end) throws IOException {
        for (String name : new String[] {"minf", "stbl", "stsd"}) {
            Box box = findBox(file, end, name);
            if (box == null) {
                return false;
            }
            end = box.end();
        }
        if (end - file.getFilePointer() < 8) {
            return false;
        }
        file.readInt();
        int samples = file.readInt();
        if (samples < 1 || samples > 64) {
            return false;
        }
        boolean valid = false;
        for (int index = 0; index < samples; index++) {
            Box sample = nextBox(file, end);
            if (sample == null || sample.end() - sample.content() < 78) {
                return false;
            }
            valid |= MP4_CODECS.contains(sample.type());
            file.seek(sample.end());
        }
        return valid;
    }

    private static Box findBox(RandomAccessFile file, long end, String type) throws IOException {
        for (int count = 0; count < 256 && file.getFilePointer() < end; count++) {
            Box box = nextBox(file, end);
            if (box == null || box.type().equals(type)) {
                return box;
            }
            file.seek(box.end());
        }
        return null;
    }

    private static Box nextBox(RandomAccessFile file, long end) throws IOException {
        long start = file.getFilePointer();
        if (end - start < 8) {
            return null;
        }
        long size = Integer.toUnsignedLong(file.readInt());
        String type = readAscii(file, 4);
        if (size == 1) {
            if (end - start < 16) {
                return null;
            }
            size = file.readLong();
        } else if (size == 0) {
            size = end - start;
        }
        long content = file.getFilePointer();
        return size < content - start || size > end - start ? null : new Box(size + start, content, type);
    }

    static boolean webm(RandomAccessFile file) throws IOException {
        Element ebml = nextElement(file, file.length());
        if (ebml == null || ebml.id() != 0x1a45dfa3 || ebml.unknown()) {
            return false;
        }
        Element doc = findElement(file, ebml.end(), 0x4282);
        if (doc == null || doc.end() - file.getFilePointer() != 4 || !"webm".equals(readAscii(file, 4))) {
            return false;
        }
        file.seek(ebml.end());
        Element segment = findElement(file, file.length(), 0x18538067);
        if (segment == null) {
            return false;
        }
        boolean tracks = false;
        boolean cluster = false;
        for (int count = 0; count < 4096 && file.getFilePointer() < segment.end(); count++) {
            Element child = nextElement(file, segment.end());
            if (child == null) {
                return false;
            }
            if (child.id() == 0x1654ae6b && !child.unknown()) {
                tracks = webmHasVideoTrack(file, child.end());
            } else if (child.id() == 0x1f43b675) {
                cluster = child.end() > file.getFilePointer();
            }
            if (tracks && cluster) {
                return true;
            }
            file.seek(child.end());
        }
        return false;
    }

    private static boolean webmHasVideoTrack(RandomAccessFile file, long end) throws IOException {
        Element entry;
        for (int count = 0; count < 128 && (entry = findElement(file, end, 0xae)) != null; count++) {
            long start = file.getFilePointer();
            Element type = findElement(file, entry.end(), 0x83);
            boolean video = type != null && type.end() - file.getFilePointer() == 1 && file.readUnsignedByte() == 1;
            if (video) {
                file.seek(start);
                Element codec = findElement(file, entry.end(), 0x86);
                long length = codec == null ? 0 : codec.end() - file.getFilePointer();
                if (length > 0 && length < 16 && WEBM_CODECS.contains(readAscii(file, (int) length))) {
                    return true;
                }
            }
            file.seek(entry.end());
        }
        return false;
    }

    private static Element findElement(RandomAccessFile file, long end, long id) throws IOException {
        for (int count = 0; count < 256 && file.getFilePointer() < end; count++) {
            Element element = nextElement(file, end);
            if (element == null || element.id() == id) {
                return element;
            }
            file.seek(element.end());
        }
        return null;
    }

    private static Element nextElement(RandomAccessFile file, long end) throws IOException {
        long id = vint(file, end, true);
        long size = vint(file, end, false);
        long content = file.getFilePointer();
        if (id < 0 || size < -1 || size >= 0 && size > end - content) {
            return null;
        }
        return new Element(id, size == -1 ? end : content + size, size == -1);
    }

    private static long vint(RandomAccessFile file, long end, boolean id) throws IOException {
        if (file.getFilePointer() >= end) {
            return -2;
        }
        int first = file.readUnsignedByte();
        int length = Integer.numberOfLeadingZeros(first) - 23;
        if (length < 1 || length > (id ? 4 : 8) || length - 1 > end - file.getFilePointer()) {
            return -2;
        }
        int marker = 0x80 >>> (length - 1);
        long value = id ? first : first & (marker - 1);
        for (int index = 1; index < length; index++) {
            value = (value << 8) | file.readUnsignedByte();
        }
        return !id && value == (1L << (7 * length)) - 1 ? -1 : value;
    }

    private record Box(long end, long content, String type) {}

    private record Element(long id, long end, boolean unknown) {}
}
