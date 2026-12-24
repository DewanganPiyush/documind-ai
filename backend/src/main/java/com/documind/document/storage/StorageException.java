package com.documind.document.storage;

/**
 * Internal failure raised by a {@link FileStorageService} implementation on I/O errors.
 * Never exposed directly to API clients; services map it to user-safe errors.
 */
public class StorageException extends RuntimeException {

    public StorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
