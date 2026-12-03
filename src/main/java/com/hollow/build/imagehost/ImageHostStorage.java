package com.hollow.build.imagehost;

import com.hollow.build.config.MinioConfigurationProperties;
import com.hollow.build.utils.MinioUtil;
import io.minio.GetBucketLifecycleArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.SetBucketLifecycleArgs;
import io.minio.SetBucketPolicyArgs;
import io.minio.errors.ErrorResponseException;
import io.minio.messages.Expiration;
import io.minio.messages.LifecycleConfiguration;
import io.minio.messages.LifecycleRule;
import io.minio.messages.NoncurrentVersionExpiration;
import io.minio.messages.RuleFilter;
import io.minio.messages.Status;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class ImageHostStorage {

    static final List<Integer> RETENTION_DAYS = List.of(7, 15, 30);

    private final MinioClient minioClient;
    private final MinioUtil minioUtil;
    private final MinioConfigurationProperties minioProperties;
    private final ImageHostUploadMapper uploadMapper;
    private final String bucket;
    private boolean bucketReady;

    public ImageHostStorage(MinioClient minioClient,
                            MinioUtil minioUtil,
                            MinioConfigurationProperties minioProperties,
                            ImageHostUploadMapper uploadMapper,
                            @Value("${IMAGE_HOST_BUCKET:image-host}") String bucket) {
        this.minioClient = minioClient;
        this.minioUtil = minioUtil;
        this.minioProperties = minioProperties;
        this.uploadMapper = uploadMapper;
        this.bucket = bucket;
    }

    public StoredImage store(byte[] bytes, ImageHostFormat format, int days, String uploaderIp) throws Exception {
        ensureBucketReady();
        Instant uploadedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant expiresAt = uploadedAt.plus(days, ChronoUnit.DAYS);
        String fileName = expiresAt.getEpochSecond() + "-" + UUID.randomUUID().toString().replace("-", "")
                + "." + format.extension;
        String objectName = prefix(days) + fileName;
        String contentType = format.contentType.toString();
        var stored = minioClient.putObject(PutObjectArgs.builder()
                .bucket(bucket)
                .object(objectName)
                .stream(new ByteArrayInputStream(bytes), bytes.length, -1)
                .contentType(contentType)
                .build());
        try {
            uploadMapper.insert(new ImageHostUploadMapper.Upload(bucket, objectName, uploaderIp,
                    LocalDateTime.ofInstant(uploadedAt, ZoneOffset.UTC), LocalDateTime.ofInstant(expiresAt, ZoneOffset.UTC),
                    days, contentType, bytes.length));
        } catch (RuntimeException failure) {
            try {
                minioClient.removeObject(RemoveObjectArgs.builder()
                        .bucket(bucket).object(objectName).versionId(stored.versionId()).build());
            } catch (Exception cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
        return new StoredImage(buildPublicUrl(objectName), expiresAt);
    }

    private String buildPublicUrl(String objectName) {
        String endpoint = minioProperties.resolvePublicEndpoint();
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalStateException("MinIO public endpoint is not configured");
        }
        return endpoint.trim().replaceAll("/+$", "") + "/" + bucket + "/" + objectName;
    }

    private synchronized void ensureBucketReady() throws Exception {
        if (bucketReady) {
            return;
        }
        ensureBucket();
        ensurePublicReadPolicy();
        ensureLifecycle();
        bucketReady = true;
    }

    private void ensurePublicReadPolicy() throws Exception {
        String policy = """
                {"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"AWS":["*"]},"Action":["s3:GetObject"],"Resource":["arn:aws:s3:::%s/*"]}]}
                """.formatted(bucket).strip();
        minioClient.setBucketPolicy(SetBucketPolicyArgs.builder()
                .bucket(bucket)
                .config(policy)
                .build());
    }

    private void ensureLifecycle() throws Exception {
        LifecycleConfiguration current = null;
        try {
            current = minioClient.getBucketLifecycle(GetBucketLifecycleArgs.builder()
                    .bucket(bucket).build());
        } catch (ErrorResponseException ex) {
            if (!"NoSuchLifecycleConfiguration".equals(ex.errorResponse().code())) {
                throw ex;
            }
        }
        List<LifecycleRule> rules = current == null ? new ArrayList<>() : new ArrayList<>(current.rules());
        for (int days : RETENTION_DAYS) {
            String id = "image-host-expire-" + days + "d";
            rules.removeIf(rule -> id.equals(rule.id()));
            rules.add(new LifecycleRule(Status.ENABLED, null,
                    new Expiration((ZonedDateTime) null, days, null), new RuleFilter(prefix(days)),
                    id, new NoncurrentVersionExpiration(1), null, null));
        }
        minioClient.setBucketLifecycle(SetBucketLifecycleArgs.builder()
                .bucket(bucket).config(new LifecycleConfiguration(rules)).build());
    }

    private void ensureBucket() throws Exception {
        try {
            minioUtil.ensureBucketExists(bucket);
        } catch (Exception ex) {
            if (!(ex instanceof ErrorResponseException response)
                    || !"BucketAlreadyOwnedByYou".equals(response.errorResponse().code())) {
                throw ex;
            }
        }
    }

    private static String prefix(int days) {
        return days + "d/";
    }

    record StoredImage(String url, Instant expiresAt) {}
}
