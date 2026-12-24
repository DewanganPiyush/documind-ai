package com.documind.document;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * PDF upload validation limits (docs/architecture.md, §1.3 and §7).
 *
 * @param maxFileSize maximum permitted PDF size (default 20MB)
 * @param maxPages    maximum permitted PDF page count (default 500)
 */
@Validated
@ConfigurationProperties(prefix = "documind.upload")
public record UploadProperties(
        @NotNull DataSize maxFileSize,
        @Min(1) @Max(5000) int maxPages) {

    @AssertTrue(message = "Upload maxFileSize must be positive")
    public boolean isMaxFileSizePositive() {
        return maxFileSize == null || maxFileSize.toBytes() > 0;
    }
}
