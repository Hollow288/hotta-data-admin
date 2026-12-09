package com.hollow.build.imagehost;

import com.hollow.build.auth.config.TokenConfigurationProperties;
import com.hollow.build.auth.util.LoginAttemptService;
import com.hollow.build.common.context.RequestContextFilter;
import com.hollow.build.config.MinioConfigurationProperties;
import com.hollow.build.utils.MinioUtil;
import com.hollow.build.utils.RedisUtil;
import io.minio.MinioClient;
import io.minio.ObjectWriteResponse;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.SetBucketLifecycleArgs;
import io.minio.SetBucketPolicyArgs;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ImageHostTest {

    private static final String UPLOAD = "/api/v1/image-host/upload";
    private static final String UPLOADER_IP = "2001:db8:2::7";
    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a0uUAAAAASUVORK5CYII=");
    private final ImageHostQuota quota = mock(ImageHostQuota.class);
    private final ImageHostStorage storage = mock(ImageHostStorage.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        when(quota.currentClientIp()).thenReturn(UPLOADER_IP);
        mvc = MockMvcBuilders.standaloneSetup(new ImageHostController(quota, storage))
                .addFilters(new RequestContextFilter(), new ImageHostRequestFilter()).build();
    }

    @Test
    void anonymousUploadUsesTheSelectedRetentionAndDetectedFormat() throws Exception {
        Instant expires = Instant.now().plusSeconds(15 * 86400L);
        when(quota.takeUpload(UPLOADER_IP)).thenReturn(new ImageHostQuota.Quota(20, 19, expires));
        when(storage.store(any(), eq(ImageHostFormat.PNG), eq(15), eq(UPLOADER_IP)))
                .thenReturn(new ImageHostStorage.StoredImage("https://media.ovovk.com/image-host/15d/example.png", expires));

        mvc.perform(post(UPLOAD).param("days", "15").contentType(MediaType.APPLICATION_OCTET_STREAM).content(PNG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.url").value("https://media.ovovk.com/image-host/15d/example.png"))
                .andExpect(jsonPath("$.data.quota.remaining").value(19));
    }

    @Test
    void exhaustedQuotaAndDisallowedBodiesDoNotWriteToStorage() throws Exception {
        mvc.perform(post(UPLOAD).param("days", "7").contentType(MediaType.APPLICATION_OCTET_STREAM).content(PNG))
                .andExpect(status().isTooManyRequests());
        mvc.perform(post(UPLOAD).param("days", "8").contentType(MediaType.APPLICATION_OCTET_STREAM).content(PNG))
                .andExpect(status().isBadRequest());
        mvc.perform(post(UPLOAD).param("days", "7").contentType(MediaType.MULTIPART_FORM_DATA))
                .andExpect(status().isUnsupportedMediaType());
        mvc.perform(post(UPLOAD).param("days", "7").contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(new byte[ImageHostController.MAX_BYTES + 1]))
                .andExpect(status().isPayloadTooLarge());
        when(quota.takeUpload(any())).thenReturn(new ImageHostQuota.Quota(20, 19, Instant.now()));
        mvc.perform(post(UPLOAD).param("days", "7").contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content("<svg xmlns=\"http://www.w3.org/2000/svg\"/>"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(storage);
    }

    @Test
    void ipResolutionUsesSharedClientIpExtractor() throws Exception {
        var loginAttemptService = new LoginAttemptService(mock(RedisUtil.class), new TokenConfigurationProperties());
        var limiter = new ImageHostQuota(mock(StringRedisTemplate.class));
        var filter = new RequestContextFilter();

        var directRequest = new MockHttpServletRequest();
        directRequest.setRemoteAddr("198.51.100.40");
        assertThat(loginAttemptService.getClientIP(directRequest)).isEqualTo("198.51.100.40");
        filter.doFilter(directRequest, new org.springframework.mock.web.MockHttpServletResponse(),
                (req, res) -> assertThat(limiter.currentClientIp()).isEqualTo("198.51.100.40"));

        var proxiedRequest = new MockHttpServletRequest();
        proxiedRequest.setRemoteAddr("172.19.0.4");
        proxiedRequest.addHeader("X-Forwarded-For", "2001:db8:2::7, 172.19.0.1");
        assertThat(loginAttemptService.getClientIP(proxiedRequest)).isEqualTo("2001:db8:2::7");
        filter.doFilter(proxiedRequest, new org.springframework.mock.web.MockHttpServletResponse(),
                (req, res) -> assertThat(limiter.currentClientIp()).isEqualTo("2001:db8:2::7"));
    }

    @Test
    void minioBucketConfiguresPublicReadPolicyAndLifecycleRulesAndReturnsPublicUrl() throws Exception {
        MinioClient minio = mock(MinioClient.class);
        var minioProperties = new MinioConfigurationProperties();
        minioProperties.setPublicEndpoint("https://media.ovovk.com/");
        var uploadMapper = mock(ImageHostUploadMapper.class);
        var imageStorage = new ImageHostStorage(minio, mock(MinioUtil.class), minioProperties, uploadMapper, "image-host");

        var uploaded = imageStorage.store(PNG, ImageHostFormat.PNG, 30, UPLOADER_IP);
        assertThat(uploaded.url()).startsWith("https://media.ovovk.com/image-host/30d/").endsWith(".png");

        var policy = ArgumentCaptor.forClass(SetBucketPolicyArgs.class);
        verify(minio).setBucketPolicy(policy.capture());
        assertThat(policy.getValue().bucket()).isEqualTo("image-host");
        assertThat(policy.getValue().config()).contains("\"s3:GetObject\"", "\"arn:aws:s3:::image-host/*\"");

        var lifecycle = ArgumentCaptor.forClass(SetBucketLifecycleArgs.class);
        verify(minio).setBucketLifecycle(lifecycle.capture());
        assertThat(lifecycle.getValue().config().rules()).allSatisfy(rule ->
                assertThat(rule.filter().prefix()).isEqualTo(rule.expiration().days() + "d/"));
        assertThat(lifecycle.getValue().config().rules()).extracting(rule -> rule.expiration().days())
                .containsExactly(7, 15, 30);

        var put = ArgumentCaptor.forClass(PutObjectArgs.class);
        verify(minio).putObject(put.capture());
        assertThat(put.getValue().object()).startsWith("30d/");
        assertThat(uploaded.url()).isEqualTo("https://media.ovovk.com/image-host/" + put.getValue().object());

        var audit = ArgumentCaptor.forClass(ImageHostUploadMapper.Upload.class);
        verify(uploadMapper).insert(audit.capture());
        var record = audit.getValue();
        assertThat(record.bucketName()).isEqualTo("image-host");
        assertThat(record.objectName()).isEqualTo(put.getValue().object());
        assertThat(record.uploaderIp()).isEqualTo(UPLOADER_IP);
        assertThat(record.expiresAt().toInstant(ZoneOffset.UTC)).isEqualTo(uploaded.expiresAt());
        assertThat(record.uploadedAt().plusDays(30)).isEqualTo(record.expiresAt());
        assertThat(record.retentionDays()).isEqualTo(30);
        assertThat(record.contentType()).isEqualTo("image/png");
        assertThat(record.sizeBytes()).isEqualTo(PNG.length);
    }

    @Test
    void removesTheUploadedVersionWhenTheAuditWriteFails() throws Exception {
        var minio = mock(MinioClient.class);
        var minioProperties = new MinioConfigurationProperties();
        minioProperties.setPublicEndpoint("https://media.ovovk.com");
        var uploadMapper = mock(ImageHostUploadMapper.class);
        var imageStorage = new ImageHostStorage(minio, mock(MinioUtil.class), minioProperties, uploadMapper, "image-host");
        var response = mock(ObjectWriteResponse.class);
        when(response.versionId()).thenReturn("uploaded-version");
        when(minio.putObject(any(PutObjectArgs.class))).thenReturn(response);
        var failure = new IllegalStateException("database unavailable");
        doThrow(failure).when(uploadMapper).insert(any());

        assertThatThrownBy(() -> imageStorage.store(PNG, ImageHostFormat.PNG, 7, UPLOADER_IP)).isSameAs(failure);
        var put = ArgumentCaptor.forClass(PutObjectArgs.class);
        var removed = ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(minio).putObject(put.capture());
        verify(minio).removeObject(removed.capture());
        assertThat(removed.getValue().object()).isEqualTo(put.getValue().object());
        assertThat(removed.getValue().versionId()).isEqualTo("uploaded-version");
    }

    @Test
    void mysqlMigrationAndMapperPersistTheAuditRecord() throws Exception {
        var dataSource = new UnpooledDataSource("org.h2.Driver", "jdbc:h2:mem:image_host_audit;MODE=MySQL", "sa", "");
        var config = new Configuration(new Environment("image-host-test", new JdbcTransactionFactory(), dataSource));
        config.addMapper(ImageHostUploadMapper.class);
        var factory = new SqlSessionFactoryBuilder().build(config);
        var uploadedAt = LocalDateTime.of(2026, 12, 3, 10, 0);

        try (var connection = dataSource.getConnection(); var sql = connection.createStatement()) {
            sql.execute(Files.readString(Path.of("docs/sql/image_host_uploads.sql")));
            try (var session = factory.openSession(true)) {
                session.getMapper(ImageHostUploadMapper.class).insert(new ImageHostUploadMapper.Upload(
                        "image-host", "7d/example.png", UPLOADER_IP,
                        uploadedAt, uploadedAt.plusDays(7), 7, "image/png", PNG.length));
            }
            try (var rows = sql.executeQuery("SELECT * FROM image_host_uploads")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString("object_name")).isEqualTo("7d/example.png");
                assertThat(rows.getString("uploader_ip")).isEqualTo(UPLOADER_IP);
                assertThat(rows.getObject("uploaded_at", LocalDateTime.class)).isEqualTo(uploadedAt);
                assertThat(rows.getObject("expires_at", LocalDateTime.class)).isEqualTo(uploadedAt.plusDays(7));
                assertThat(rows.getLong("size_bytes")).isEqualTo(PNG.length);
                assertThat(rows.next()).isFalse();
            }
        }
    }
}
