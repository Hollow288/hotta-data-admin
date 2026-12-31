package com.hollow.build.config;

import io.minio.MinioClient;
import jakarta.servlet.MultipartConfigElement;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.web.servlet.MultipartConfigFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

/**
 * S3 对象存储客户端配置类，负责创建 S3 客户端实例及文件上传大小限制配置
 */
@Data
@Component
@RequiredArgsConstructor
public class S3ClientConfig {

    private final S3ConfigurationProperties s3ConfigurationProperties;

    /**
     * 注入 S3 客户端
     *
     * @return s3Client
     */
    @Bean("s3Client")
    @Primary
    public MinioClient s3Client() {
        return buildClient(s3ConfigurationProperties.getEndpoint());
    }

    /**
     * 注入用于生成浏览器预签名 URL 的 S3 客户端。
     *
     * @return 使用公开端点的 s3Client
     */
    @Bean("publicS3Client")
    public MinioClient publicS3Client() {
        return buildClient(s3ConfigurationProperties.resolvePublicEndpoint());
    }

    private MinioClient buildClient(String endpoint) {
        return MinioClient.builder()
                .endpoint(endpoint)
                .credentials(s3ConfigurationProperties.getAccessKey(), s3ConfigurationProperties.getSecretKey())
                .build();
    }

    /**
     * 控制上传文件的大小
     */
    @Bean
    public MultipartConfigElement multipartConfigElement() {
        MultipartConfigFactory factory = new MultipartConfigFactory();
        // 单个数据大小
        factory.setMaxFileSize(DataSize.parse("1024MB")); // KB,MB
        /// 总上传数据大小
        factory.setMaxRequestSize(DataSize.parse("10240MB"));
        return factory.createMultipartConfig();
    }

}
