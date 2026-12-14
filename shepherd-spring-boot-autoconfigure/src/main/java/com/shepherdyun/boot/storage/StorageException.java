package com.shepherdyun.boot.storage;

import com.shepherdyun.boot.web.exception.BizException;

/**
 * 继承 BizException，使存储异常自动落入统一 Result 契约。
 */
public class StorageException extends BizException {

    public StorageException(StorageErrorCode code, String message) {
        super(code, message);
    }

    public StorageException(StorageErrorCode code, String message, Throwable cause) {
        super(code, message, cause);
    }
}
