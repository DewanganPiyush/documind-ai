package com.documind.document.storage;

/** Raised when a requested server-generated storage key does not exist in storage. */
public class StoredFileNotFoundException extends StorageException {

    public StoredFileNotFoundException(String message, Throwable cause) {
        super(message, cause);
    }
}
