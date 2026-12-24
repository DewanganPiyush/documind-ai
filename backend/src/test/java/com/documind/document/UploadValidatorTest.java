package com.documind.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.documind.document.UploadValidator.ValidatedUpload;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.util.unit.DataSize;

class UploadValidatorTest {

    private static final long TWENTY_MB = DataSize.ofMegabytes(20).toBytes();
    private final UploadValidator validator = new UploadValidator(new UploadProperties(DataSize.ofMegabytes(20), 500));

    @Test
    void acceptsValidPdfMetadata() {
        MockMultipartFile file = pdf("Employee-Policy.PDF", "application/pdf; charset=utf-8", 128);

        ValidatedUpload result = validator.validate(file);

        assertThat(result.originalFilename()).isEqualTo("Employee-Policy.PDF");
        assertThat(result.normalizedContentType()).isEqualTo("application/pdf");
    }

    @Test
    void acceptsFileExactlyAtMaxLimit() {
        MockMultipartFile file = new MockMultipartFile("file", "max.pdf", "application/pdf", new byte[]{1}) {
            @Override
            public long getSize() {
                return TWENTY_MB;
            }
        };

        assertThat(validator.validate(file).originalFilename()).isEqualTo("max.pdf");
    }

    @Test
    void rejectsNullOrEmptyFile() {
        assertThatThrownBy(() -> validator.validate(null)).isInstanceOf(InvalidFileException.class);
        assertThatThrownBy(() -> validator.validate(
                new MockMultipartFile("file", "empty.pdf", "application/pdf", new byte[0])))
                .isInstanceOf(InvalidFileException.class);
    }

    @Test
    void rejectsFileExceedingMaxLimit() {
        MockMultipartFile oversized = new MockMultipartFile("file", "big.pdf", "application/pdf", new byte[]{1}) {
            @Override
            public long getSize() {
                return TWENTY_MB + 1;
            }
        };

        assertThatThrownBy(() -> validator.validate(oversized)).isInstanceOf(FileTooLargeException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   ",
            "notes.txt",
            ".pdf",
            "../../etc/passwd.pdf",
            "..\\windows\\evil.pdf",
            "dir/sub.pdf",
            "bad\u0000name.pdf",
            "evil..name.pdf"
    })
    void rejectsInvalidOrTraversalFilenames(String filename) {
        MockMultipartFile file = pdf(filename, "application/pdf", 32);

        assertThatThrownBy(() -> validator.validate(file)).isInstanceOf(InvalidFileException.class);
    }

    @Test
    void rejectsFilenameLongerThan255Characters() {
        String longName = "a".repeat(252) + ".pdf";
        assertThatThrownBy(() -> validator.validate(pdf(longName, "application/pdf", 32)))
                .isInstanceOf(InvalidFileException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "text/plain", "image/png", "application/octet-stream", "not-a-media-type"})
    void rejectsInvalidContentTypes(String contentType) {
        MockMultipartFile file = pdf("doc.pdf", contentType, 32);

        assertThatThrownBy(() -> validator.validate(file)).isInstanceOf(InvalidFileException.class);
    }

    private static MockMultipartFile pdf(String name, String contentType, int size) {
        byte[] bytes = ("%PDF-1.7\n" + "x".repeat(Math.max(0, size - 9))).getBytes(StandardCharsets.US_ASCII);
        return new MockMultipartFile("file", name, contentType, bytes);
    }
}
