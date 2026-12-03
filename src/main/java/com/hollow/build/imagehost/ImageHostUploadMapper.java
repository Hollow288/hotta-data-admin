package com.hollow.build.imagehost;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDateTime;

@Mapper
public interface ImageHostUploadMapper {

    @Insert("""
            INSERT INTO image_host_uploads (
                bucket_name, object_name, uploader_ip, uploaded_at, expires_at,
                retention_days, content_type, size_bytes
            ) VALUES (
                #{bucketName}, #{objectName}, #{uploaderIp}, #{uploadedAt}, #{expiresAt},
                #{retentionDays}, #{contentType}, #{sizeBytes}
            )
            """)
    void insert(Upload upload);

    record Upload(String bucketName, String objectName, String uploaderIp, LocalDateTime uploadedAt,
                  LocalDateTime expiresAt, int retentionDays, String contentType, long sizeBytes) {}
}
