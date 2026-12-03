package com.hollow.build.imagehost;

import com.hollow.build.auth.util.LoginAttemptService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class ImageHostQuota {

    static final int DAILY_LIMIT = 20;
    private static final ZoneId QUOTA_ZONE = ZoneId.of("Asia/Shanghai");
    private static final RedisScript<Long> TAKE_UPLOAD = RedisScript.of("""
            local used = tonumber(redis.call('GET', KEYS[1]) or '0')
            local limit = tonumber(ARGV[1])
            if used >= limit then return -1 end
            local count = redis.call('INCR', KEYS[1])
            redis.call('PEXPIREAT', KEYS[1], ARGV[2])
            return limit - count
            """, Long.class);

    private final StringRedisTemplate redis;
    private final LoginAttemptService loginAttemptService;

    public Quota current(HttpServletRequest request) {
        Window window = window(clientIp(request));
        String used = redis.opsForValue().get(window.key());
        int remaining = used == null ? DAILY_LIMIT : DAILY_LIMIT - Integer.parseInt(used);
        return new Quota(DAILY_LIMIT, Math.max(0, remaining), window.resetAt());
    }

    public Quota takeUpload(String ip) {
        Window window = window(ip);
        Long remaining = redis.execute(TAKE_UPLOAD, List.of(window.key()),
                String.valueOf(DAILY_LIMIT), String.valueOf(window.resetAt().toEpochMilli()));
        if (remaining == null) {
            throw new IllegalStateException("Redis did not return the upload quota");
        }
        return remaining < 0 ? null : new Quota(DAILY_LIMIT, remaining.intValue(), window.resetAt());
    }

    private Window window(String ip) {
        var date = ZonedDateTime.now(QUOTA_ZONE).toLocalDate();
        return new Window("image-host:quota:" + date + ":" + ip,
                date.plusDays(1).atStartOfDay(QUOTA_ZONE).toInstant());
    }

    String clientIp(HttpServletRequest request) {
        return loginAttemptService.getClientIP(request);
    }

    private record Window(String key, Instant resetAt) {}

    public record Quota(int limit, int remaining, Instant resetAt) {}
}
