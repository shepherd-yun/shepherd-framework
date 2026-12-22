package com.shepherdyun.boot.storage.s3;

import com.shepherdyun.boot.storage.ObjectRef;
import com.shepherdyun.boot.storage.StorageProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class S3ObjectStorageTest {

    /** SDK 重试时会再取一次流，文件上传必须每次都能从头读。 */
    @Test
    void an_uploaded_file_can_be_reread_for_a_retry(@TempDir Path dir) throws Exception {
        S3Client client = mock(S3Client.class);
        when(client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().eTag("etag").build());
        StorageProperties props = new StorageProperties();
        props.setBucket("b");
        Path file = Files.writeString(dir.resolve("a.txt"), "hello");

        ObjectRef ref = new S3ObjectStorage(client, mock(S3Presigner.class), props).put("a.txt", file, "text/plain");

        ArgumentCaptor<RequestBody> body = ArgumentCaptor.forClass(RequestBody.class);
        verify(client).putObject(any(PutObjectRequest.class), body.capture());
        assertThat(ref.size()).isEqualTo(5);
        for (int attempt = 0; attempt < 2; attempt++) {
            try (InputStream in = body.getValue().contentStreamProvider().newStream()) {
                assertThat(in.readAllBytes()).asString().isEqualTo("hello");
            }
        }
    }
}
