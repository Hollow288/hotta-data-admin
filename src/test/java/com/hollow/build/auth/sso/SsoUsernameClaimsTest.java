package com.hollow.build.auth.sso;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hollow.build.auth.dto.TokenSuccessResponseDto;
import com.hollow.build.auth.dto.UserLoginRequestDto;
import com.hollow.build.auth.dto.UserProfileDto;
import com.hollow.build.auth.entity.User;
import com.hollow.build.auth.repository.UserMapper;
import com.hollow.build.auth.service.LocalTokenService;
import com.hollow.build.utils.RedisUtil;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import jakarta.validation.Validation;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 使用本地模拟 OIDC Provider 验证签名、sub 校验和标准用户名声明。 */
class SsoUsernameClaimsTest {
    private final ObjectMapper mapper = new ObjectMapper()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private final RedisUtil redis = mock(RedisUtil.class);
    private final UserMapper users = mock(UserMapper.class);
    private final LocalTokenService localTokens = mock(LocalTokenService.class);
    private HttpServer provider;
    private SsoLoginService service;
    private User user;
    private Map<String, Object> userInfo;

    @BeforeEach
    void setUp() throws Exception {
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        RSAKey key = new RSAKeyGenerator(2048).keyID("test-key").generate();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer("https://sso.example.test").subject("sso-user-001").audience("test-client")
                .issueTime(new Date()).expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .claim("nonce", "test-nonce").claim("preferred_username", "alice").build();
        SignedJWT token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256)
                .keyID(key.getKeyID()).type(JOSEObjectType.JWT).build(), claims);
        token.sign(new RSASSASigner(key));
        userInfo = Map.of("sub", "sso-user-001", "preferred_username", "alice");
        provider.createContext("/sso/token", exchange -> {
            byte[] body = mapper.writeValueAsBytes(Map.of("id_token", token.serialize(), "access_token", "sso-access"));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        provider.createContext("/sso/jwks", exchange -> {
            byte[] body = mapper.writeValueAsBytes(Map.of("keys", List.of(key.toPublicJWK().toJSONObject())));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        provider.createContext("/sso/userinfo", exchange -> {
            byte[] body = mapper.writeValueAsBytes(userInfo);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        provider.start();

        SsoClientProperties properties = new SsoClientProperties();
        properties.setEnabled(true);
        properties.setInternalBaseUrl("http://127.0.0.1:" + provider.getAddress().getPort());
        properties.setIssuer("https://sso.example.test");
        properties.setClientId("test-client");
        properties.setClientSecret("test-secret");
        properties.setRedirectUri("https://app.example.test/auth/sso/callback");
        when(redis.getAndDelete(anyString())).thenReturn(
                "{\"nonce\":\"test-nonce\",\"redirectPath\":\"/dashboard\",\"codeVerifier\":\"test-verifier\"}");
        service = new SsoLoginService(properties, redis, mapper, users, localTokens);
        user = new User();
        user.setUserId(42L);
        user.setUsername("alice");
        user.setIsEnabled("1");
    }

    @AfterEach
    void stopProvider() {
        if (provider != null) provider.stop(0);
    }

    @Test
    void exchangesStandardUserInfoAndReturnsCanonicalLocalUserProfile() {
        when(users.selectByUsername("alice")).thenReturn(user);
        when(localTokens.issue(user)).thenReturn(TokenSuccessResponseDto.builder()
                .accessToken("local-access").refreshToken("local-refresh")
                .user(new UserProfileDto(42L, "alice", List.of("ROLE_USER"))).build());

        TokenSuccessResponseDto result = service.exchange("code", "state", "state");
        assertThat(result.getAccessToken()).isEqualTo("local-access");
        assertThat(result.getRedirectPath()).isEqualTo("/dashboard");
        JsonNode profile = mapper.valueToTree(result.getUser());
        assertThat(profile.get("userId").longValue()).isEqualTo(42L);
        assertThat(profile.get("preferred_username").asText()).isEqualTo("alice");
        assertThat(profile.has("username")).isFalse();
        assertThat(profile.has("preferredUsername")).isFalse();
        verify(users).selectByUsername("alice");
    }

    @Test
    void legacyUserInfoFieldIsRejected() {
        userInfo = Map.of("sub", "sso-user-001", "username", "alice");
        assertThatThrownBy(() -> service.exchange("code", "state", "state"))
                .isInstanceOfSatisfying(SsoLoginException.class, error -> assertThat(error.getCode()).isEqualTo(401));
        verifyNoInteractions(users, localTokens);
    }

    @Test
    void canonicalUserNameDoesNotBypassSubjectValidation() {
        userInfo = Map.of("sub", "another-user", "preferred_username", "alice");
        assertThatThrownBy(() -> service.exchange("code", "state", "state"))
                .isInstanceOfSatisfying(SsoLoginException.class, error -> assertThat(error.getCode()).isEqualTo(401));
        verifyNoInteractions(users, localTokens);
    }

    @Test
    void disabledLocalAccountStillCannotLogIn() {
        user.setIsEnabled("0");
        when(users.selectByUsername("alice")).thenReturn(user);
        assertThatThrownBy(() -> service.exchange("code", "state", "state"))
                .isInstanceOfSatisfying(SsoLoginException.class, error -> assertThat(error.getCode()).isEqualTo(403));
        verifyNoInteractions(localTokens);
    }

    @Test
    void passwordLoginAcceptsOnlyTheCanonicalField() throws Exception {
        UserLoginRequestDto request = mapper.readValue(
                "{\"preferred_username\":\"alice\",\"password\":\"secret\"}", UserLoginRequestDto.class);
        assertThat(request.getPreferredUsername()).isEqualTo("alice");
        assertThat(request.getPassword()).isEqualTo("secret");
        UserLoginRequestDto legacy = mapper.readValue(
                "{\"username\":\"alice\",\"password\":\"secret\"}", UserLoginRequestDto.class);
        assertThat(legacy.getPreferredUsername()).isNull();
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validate(request)).isEmpty();
            assertThat(factory.getValidator().validate(legacy)).isNotEmpty();
        }
    }
}
