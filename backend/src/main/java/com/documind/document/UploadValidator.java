package com.documind.document;

import java.util.Locale;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/**
 * Validates multipart PDF upload metadata before streaming the file body to storage. Content validation
 * ({@code %PDF-} signature, exact byte cap, SHA-256) happens while streaming in
 * {@link com.documind.document.storage.FileStorageService#stagePdf}.
 */
@Component
public class UploadValidator {

    static final String PDF_CONTENT_TYPE = MediaType.APPLICATION_PDF_VALUE;
    private static final int MAX_FILENAME_LENGTH = 255;

    private final UploadProperties uploadProperties;

    public UploadValidator(UploadProperties uploadProperties) {
        this.uploadProperties = uploadProperties;
    }

    /** Validated display filename and canonical {@code application/pdf} content type. */
    public record ValidatedUpload(String originalFilename, String normalizedContentType) {
    }

    public ValidatedUpload validate(MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() <= 0) {
            throw new InvalidFileException("Uploaded file is empty");
        }
        if (file.getSize() > uploadProperties.maxFileSize().toBytes()) {
            throw new FileTooLargeException();
        }
        String originalFilename = validateFilename(file.getOriginalFilename());
        validateContentType(file.getContentType());
        return new ValidatedUpload(originalFilename, PDF_CONTENT_TYPE);
    }

    private static String validateFilename(String rawFilename) {
        if (rawFilename == null || rawFilename.isBlank()) {
            throw new InvalidFileException("Filename is required");
        }
        String filename = rawFilename.trim();
        if (filename.length() > MAX_FILENAME_LENGTH) {
            throw new InvalidFileException("Filename must be at most " + MAX_FILENAME_LENGTH + " characters");
        }
        for (int i = 0; i < filename.length(); i++) {
            char ch = filename.charAt(i);
            if (ch <= 0x1F || ch == 0x7F || ch == '/' || ch == '\\') {
                throw new InvalidFileException("Filename contains invalid characters");
            }
        }
        if (filename.contains("..")) {
            throw new InvalidFileException("Filename contains invalid characters");
        }
        String lower = filename.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".pdf") || filename.length() <= 4) {
            throw new InvalidFileException("Only PDF files are supported");
        }
        return filename;
    }

    private static void validateContentType(String rawContentType) {
        if (rawContentType == null || rawContentType.isBlank()) {
            throw new InvalidFileException("Content-Type must be application/pdf");
        }
        try {
            MediaType mediaType = MediaType.parseMediaType(rawContentType.trim());
            if (!MediaType.APPLICATION_PDF.getType().equalsIgnoreCase(mediaType.getType())
                    || !MediaType.APPLICATION_PDF.getSubtype().equalsIgnoreCase(mediaType.getSubtype())) {
                throw new InvalidFileException("Content-Type must be application/pdf");
            }
        } catch (InvalidMediaTypeException e) {
            throw new InvalidFileException("Content-Type must be application/pdf");
        }
    }
}
