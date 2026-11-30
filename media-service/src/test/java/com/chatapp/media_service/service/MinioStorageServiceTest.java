package com.chatapp.media_service.service;

import com.chatapp.media_service.entity.MediaFile;
import com.chatapp.media_service.repository.MediaFileRepository;
import io.minio.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MinioStorageServiceTest {
    @Mock MinioClient client;
    @Mock MediaFileRepository files;
    @InjectMocks MinioStorageService storage;

    @BeforeEach void configure() {
        ReflectionTestUtils.setField(storage,"bucketName","attachments");
        ReflectionTestUtils.setField(storage,"minioPublicUrl","https://demo.test");
    }

    @Test void existingBucketHasItsAnonymousPolicyRemoved() throws Exception {
        when(client.bucketExists(any())).thenReturn(true);
        storage.ensurePrivateBucket();
        verify(client,never()).makeBucket(any());
        verify(client).deleteBucketPolicy(argThat(args -> args.bucket().equals("attachments")));
    }

    @ParameterizedTest @CsvSource({"AVATAR,avatars","CHAT,chatapp-files"})
    void writesObjectAndRecordsOwnershipAndPublicRoute(String purpose, String path) throws Exception {
        when(files.save(any())).thenAnswer(call -> call.getArgument(0));
        var file = new MockMultipartFile("file","demo.png","image/png",new byte[]{0,1,2});
        MediaFile stored = storage.uploadFile(file,"A",purpose);
        verify(client).putObject(argThat(args -> args.bucket().equals("attachments") && args.object().equals(stored.getFileName())));
        assertThat(stored.getUploaderId()).isEqualTo("A");
        assertThat(stored.getUrl()).isEqualTo("https://demo.test/"+path+"/"+stored.getFileName());
        assertThat(stored.getSize()).isEqualTo(3);
        storage.open(stored);
        verify(client).getObject(argThat(args -> args.object().equals(stored.getFileName())));
    }

    @Test void failedObjectWriteDoesNotCreateDownloadMetadata() throws Exception {
        when(client.putObject(any())).thenThrow(new java.io.IOException("storage offline"));
        var file = new MockMultipartFile("file","document","text/plain",new byte[]{1});
        assertThatThrownBy(() -> storage.uploadFile(file,"A","CHAT")).isInstanceOf(RuntimeException.class);
        verifyNoInteractions(files);
    }
}
