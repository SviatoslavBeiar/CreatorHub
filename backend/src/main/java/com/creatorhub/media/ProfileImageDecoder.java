package com.creatorhub.media;

import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class ProfileImageDecoder {
    private final MediaSettings settings;
    private final Semaphore workers = new Semaphore(4);

    ProfileImageDecoder(MediaSettings settings) {
        this.settings = settings;
    }

    ProfileMedia.Prepared decode(ProfileMedia.Purpose purpose, InputStream input, long declaredSize, String declaredType) {
        int maxBytes = purpose == ProfileMedia.Purpose.USER_AVATAR ? settings.maxAvatarBytes() : settings.maxCoverBytes();
        if (declaredSize > maxBytes) {
            throw tooLarge();
        }
        if (!workers.tryAcquire()) {
            throw new ApiProblem(HttpStatus.TOO_MANY_REQUESTS, "media_busy", "Too many images are being processed. Try again shortly.");
        }
        try {
            byte[] submitted = input.readNBytes(maxBytes + 1);
            if (submitted.length > maxBytes) {
                throw tooLarge();
            }
            if (submitted.length == 0) {
                throw invalid();
            }
            return render(purpose, submitted, declaredType);
        } catch (IOException | IllegalArgumentException exception) {
            throw invalid();
        } finally {
            workers.release();
        }
    }

    private ProfileMedia.Prepared render(ProfileMedia.Purpose purpose, byte[] submitted, String declaredType) throws IOException {
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(submitted))) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) {
                throw unsupported();
            }
            ImageReader reader = readers.next();
            try {
                return convert(purpose, stream, reader, declaredType);
            } finally {
                reader.dispose();
            }
        }
    }

    private ProfileMedia.Prepared convert(ProfileMedia.Purpose purpose, MemoryCacheImageInputStream stream, ImageReader reader,
                                          String declaredType) throws IOException {
        String format = reader.getFormatName().toUpperCase(Locale.ROOT);
        if (!("PNG".equals(format) || "JPEG".equals(format))) {
            throw unsupported();
        }
        String actualType = "PNG".equals(format) ? "image/png" : "image/jpeg";
        if (declaredType != null && !declaredType.isBlank() && !"application/octet-stream".equalsIgnoreCase(declaredType)
                && !actualType.equalsIgnoreCase(declaredType)) {
            throw new ApiProblem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "image_type_mismatch",
                    "The image format does not match the declared content type.");
        }
        var warning = new AtomicBoolean();
        reader.addIIOReadWarningListener((source, message) -> warning.set(true));
        reader.setInput(stream, true, true);
        int width = reader.getWidth(0);
        int height = reader.getHeight(0);
        if (width < 1 || height < 1 || width > settings.maxDimension() || height > settings.maxDimension()
                || (long) width * height > settings.maxPixels()) {
            throw new ApiProblem(HttpStatus.BAD_REQUEST, "image_dimensions_invalid", "The image exceeds the allowed dimensions or pixel count.");
        }

        int maxWidth = purpose == ProfileMedia.Purpose.USER_AVATAR ? 512 : 1920;
        int maxHeight = purpose == ProfileMedia.Purpose.USER_AVATAR ? 512 : 1080;
        double scale = Math.min(1, Math.min((double) maxWidth / width, (double) maxHeight / height));
        int targetWidth = Math.max(1, (int) Math.round(width * scale));
        int targetHeight = Math.max(1, (int) Math.round(height * scale));
        int sampling = Math.max(1, (int) Math.floor(1.0 / scale));
        var params = reader.getDefaultReadParam();
        params.setSourceSubsampling(sampling, sampling, 0, 0);
        BufferedImage source = reader.read(0, params);
        if (warning.get()) {
            source.flush();
            throw invalid();
        }
        return jpeg(source, targetWidth, targetHeight);
    }

    private static ProfileMedia.Prepared jpeg(BufferedImage source, int width, int height) throws IOException {
        var output = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = output.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
            source.flush();
        }
        var bytes = new ByteArrayOutputStream();
        try (var stream = new MemoryCacheImageOutputStream(bytes)) {
            if (!ImageIO.write(output, "jpeg", stream)) {
                throw new IllegalStateException("The Java JPEG encoder is unavailable.");
            }
        } finally {
            output.flush();
        }
        return new ProfileMedia.Prepared(bytes.toByteArray(), width, height);
    }

    private static ApiProblem invalid() {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "invalid_image", "Choose a valid JPEG or PNG image.");
    }

    private static ApiProblem unsupported() {
        return new ApiProblem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported_image", "Only JPEG and PNG images are supported.");
    }

    private static ApiProblem tooLarge() {
        return new ApiProblem(HttpStatus.CONTENT_TOO_LARGE, "upload_too_large", "The image is larger than the allowed upload size.");
    }
}
