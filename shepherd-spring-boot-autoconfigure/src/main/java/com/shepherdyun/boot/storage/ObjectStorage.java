package com.shepherdyun.boot.storage;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * 对象存储通用操作。分片上传由预签名直传绕过（浏览器直传，不经应用服务器）；
 * 桶管理与厂商特有能力（图片处理、生命周期规则）不在此接口内——
 * 需要时直接注入底层客户端 Bean（S3Client / OSS）。
 */
public interface ObjectStorage {

    ObjectRef put(String key, InputStream in, long size, @Nullable String contentType);

    ObjectRef put(String key, byte[] bytes, @Nullable String contentType);

    /**
     * 从本地文件上传，大文件用它而不是读成 byte[]。
     *
     * <p>内置实现都改用 SDK 的文件入口：上传中途失败时 SDK 能重新打开文件重试，
     * 而普通流读过就回不去。默认实现只是兜底，让下游已有的自定义实现不必跟着改。
     */
    default ObjectRef put(String key, Path file, @Nullable String contentType) {
        try (InputStream in = Files.newInputStream(file)) {
            return put(key, in, Files.size(file), contentType);
        } catch (IOException e) {
            throw new StorageException(StorageErrorCode.UPLOAD_FAILED, "读取待上传文件失败：" + key, e);
        }
    }

    /** 调用方负责关闭返回的流。 */
    InputStream get(String key);

    boolean exists(String key);

    void delete(String key);

    URI presignGet(String key, Duration ttl);

    PresignedUpload presignPut(String key, Duration ttl, @Nullable String contentType);

    /** 基于 public-base-url 拼出的公开访问地址；未配置该项时回落为默认 TTL 的预签名 GET。 */
    String publicUrl(String key);
}
