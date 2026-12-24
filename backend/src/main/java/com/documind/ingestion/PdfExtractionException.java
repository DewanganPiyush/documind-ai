package com.documind.ingestion;

/**
 * Raised when PDF text extraction cannot complete. {@link #getMessage()} and {@link #userSafeMessage()} always
 * contain a fixed, user-safe reason without internal filesystem paths, storage keys, or parser internals.
 */
public class PdfExtractionException extends RuntimeException {

    public enum Reason {
        FILE_MISSING,
        ENCRYPTED,
        TOO_MANY_PAGES,
        NO_EXTRACTABLE_TEXT,
        CORRUPT_OR_INVALID_PDF,
        STORAGE_ERROR,
        EXTRACTION_FAILED
    }

    private final Reason reason;

    private PdfExtractionException(Reason reason, String userSafeMessage, Throwable cause) {
        super(userSafeMessage, cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public String userSafeMessage() {
        return getMessage();
    }

    public static PdfExtractionException fileMissing(Throwable cause) {
        return new PdfExtractionException(Reason.FILE_MISSING,
                "Stored file is missing. Please upload again.", cause);
    }

    public static PdfExtractionException encrypted(Throwable cause) {
        return new PdfExtractionException(Reason.ENCRYPTED,
                "Password-protected or extraction-restricted PDFs are not supported.", cause);
    }

    public static PdfExtractionException tooManyPages(int maxPages) {
        return new PdfExtractionException(Reason.TOO_MANY_PAGES,
                "Document exceeds the maximum allowed limit of " + maxPages + " pages.", null);
    }

    public static PdfExtractionException noExtractableText() {
        return new PdfExtractionException(Reason.NO_EXTRACTABLE_TEXT,
                "No extractable text was found in this PDF. It may be blank or contain only images without selectable text.",
                null);
    }

    public static PdfExtractionException corruptOrInvalid(Throwable cause) {
        return new PdfExtractionException(Reason.CORRUPT_OR_INVALID_PDF,
                "The uploaded PDF file could not be read or appears corrupted.", cause);
    }

    public static PdfExtractionException storageError(Throwable cause) {
        return new PdfExtractionException(Reason.STORAGE_ERROR,
                "Unable to read the stored document. Please retry.", cause);
    }

    public static PdfExtractionException extractionFailed(Throwable cause) {
        return new PdfExtractionException(Reason.EXTRACTION_FAILED,
                "Unable to extract text from this PDF. Please retry.", cause);
    }
}
