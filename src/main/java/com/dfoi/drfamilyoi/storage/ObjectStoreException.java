package com.dfoi.drfamilyoi.storage;

/** An object store operation failed for a reason other than "not found". */
public class ObjectStoreException extends RuntimeException {

    public ObjectStoreException(String message, Throwable cause) {
        super(message, cause);
    }
}
