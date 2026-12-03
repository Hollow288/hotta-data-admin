package com.hollow.build.imagehost;

import com.hollow.build.auth.config.PublicEndpoint;
import com.hollow.build.common.ApiResponse;
import com.hollow.build.ratelimit.BypassRateLimit;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Instant;

@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping(ImageHostController.API_PATH)
public class ImageHostController {

    static final String API_PATH = "/api/v1/image-host";
    static final int MAX_BYTES = 10 * 1024 * 1024;
    private final ImageHostQuota quota;
    private final ImageHostStorage storage;

    @PublicEndpoint
    @BypassRateLimit
    @GetMapping("/quota")
    public ResponseEntity<ApiResponse<ImageHostQuota.Quota>> getQuota(HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(quota.current(request)));
    }

    @PublicEndpoint
    @BypassRateLimit
    @PostMapping(value = "/upload", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<ApiResponse<UploadResult>> upload(@RequestParam(defaultValue = "0") int days,
                                                            HttpServletRequest request) throws IOException {
        if (!ImageHostStorage.RETENTION_DAYS.contains(days)) {
            return reject(HttpStatus.BAD_REQUEST, "请选择保留 7、15 或 30 天");
        }
        String uploaderIp = quota.clientIp(request);
        ImageHostQuota.Quota remaining = quota.takeUpload(uploaderIp);
        if (remaining == null) {
            return reject(HttpStatus.TOO_MANY_REQUESTS, "此 IP 今天的 20 次上传额度已用完");
        }
        byte[] bytes = request.getInputStream().readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) {
            return reject(HttpStatus.PAYLOAD_TOO_LARGE, "图片不能超过 10 MB");
        }
        ImageHostFormat format = ImageHostFormat.detect(bytes);
        if (format == null) {
            return reject(HttpStatus.BAD_REQUEST, "请选择有效的 JPG、PNG、GIF 或 WebP 图片");
        }
        try {
            var stored = storage.store(bytes, format, days, uploaderIp);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(ApiResponse.success(new UploadResult(stored.path(), stored.expiresAt(), remaining)));
        } catch (Exception ex) {
            log.error("Image host upload failed", ex);
            return reject(HttpStatus.SERVICE_UNAVAILABLE, "图床暂时无法上传，请稍后再试");
        }
    }

    @PublicEndpoint
    @BypassRateLimit
    @GetMapping("/files/{days}/{fileName}")
    public ResponseEntity<InputStreamResource> getImage(@PathVariable int days, @PathVariable String fileName) {
        try {
            var image = storage.load(days, fileName);
            if (image == null) {
                return ResponseEntity.notFound().cacheControl(CacheControl.noStore()).build();
            }
            return ResponseEntity.ok()
                    .contentType(image.contentType())
                    .cacheControl(CacheControl.maxAge(image.maxAge()).cachePublic().mustRevalidate())
                    .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                    .header("X-Content-Type-Options", "nosniff")
                    .header("Content-Security-Policy", "default-src 'none'; sandbox")
                    .body(new InputStreamResource(image.stream()));
        } catch (Exception ex) {
            log.error("Image host read failed", ex);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore()).build();
        }
    }

    private static ResponseEntity<ApiResponse<UploadResult>> reject(HttpStatus status, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>(status.value(), message));
    }

    public record UploadResult(String path, Instant expiresAt, ImageHostQuota.Quota quota) {}
}
