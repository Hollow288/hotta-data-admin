package com.hollow.build.imagehost;

import com.hollow.build.utils.MinioUtil;
import io.minio.GetBucketLifecycleArgs;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.SetBucketLifecycleArgs;
import io.minio.errors.ErrorResponseException;
import io.minio.messages.Expiration;
import io.minio.messages.LifecycleConfiguration;
import io.minio.messages.LifecycleRule;
import io.minio.messages.NoncurrentVersionExpiration;
import io.minio.messages.RuleFilter;
import io.minio.messages.Status;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class ImageHostStorage {

    static final List<Integer> RETENTION_DAYS = List.of(7, 15, 30);
    private static final Pattern FILE_NAME = Pattern.compile("([0-9]{1,12})-[0-9a-f]{32}\\.(jpg|png|gif|webp)");
    private static final Set<String> MISSING_OBJECT = Set.of("NoSuchKey", "NoSuchBucket", "NoSuchObject");

    private final MinioClient minioClient;
    private final MinioUtil minioUtil;
    private final ImageHostUploadMapper uploadMapper;
    private final String bucket;
    private boolean lifecycleReady;

    public ImageHostStorage(MinioClient minioClient, MinioUtil minioUtil, ImageHostUploadMapper uploadMapper,
                            @Value("${IMAGE_HOST_BUCKET:hotta-image-host}") String bucket) {
        this.minioClient = minioClient;
        this.minioUtil = minioUtil;
        this.uploadMapper = uploadMapper;
        this.bucket = bucket;
    }

    public StoredImage store(byte[] bytes, ImageHostFormat format, int days, String uploaderIp) throws Exception {
        ensureLifecycle();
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
        return new StoredImage("image-host/files/" + days + "/" + fileName, expiresAt);
    }

    public ImageFile load(int days, String fileName) throws Exception {
        var matcher = FILE_NAME.matcher(fileName);
        if (!RETENTION_DAYS.contains(days) || !matcher.matches()) {
            return null;
        }
        Instant expiresAt = Instant.ofEpochSecond(Long.parseLong(matcher.group(1)));
        if (!Instant.now().isBefore(expiresAt)) {
            return null;
        }
        ImageHostFormat format = ImageHostFormat.forExtension(matcher.group(2));
        try {
            InputStream stream = minioClient.getObject(GetObjectArgs.builder()
                    .bucket(bucket).object(prefix(days) + fileName).build());
            return new ImageFile(stream, format.contentType, expiresAt);
        } catch (ErrorResponseException ex) {
            if (MISSING_OBJECT.contains(ex.errorResponse().code())) {
                return null;
            }
            throw ex;
        }
    }

    private synchronized void ensureLifecycle() throws Exception {
        if (lifecycleReady) {
            return;
        }
        ensureBucket();
        LifecycleConfiguration current = minioClient.getBucketLifecycle(GetBucketLifecycleArgs.builder()
                .bucket(bucket).build());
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
        lifecycleReady = true;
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
        return "image-host/" + days + "d/";
    }

    record StoredImage(String path, Instant expiresAt) {}

    record ImageFile(InputStream stream, MediaType contentType, Instant expiresAt) {
        Duration maxAge() {
            long seconds = Duration.between(Instant.now(), expiresAt).toSeconds();
            return Duration.ofSeconds(Math.clamp(seconds, 0, 3600));
        }
    }
}
