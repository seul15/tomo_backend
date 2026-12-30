package com.tomo.qa.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tomo.category.service.CategoryCommandService;
import com.tomo.common.auth.token.AccessTokenClaims;
import com.tomo.common.auth.token.AccessTokenProvider;
import com.tomo.common.auth.token.SignupTokenProvider;
import com.tomo.focus.service.FocusSessionOutboxScheduler;
import com.tomo.focus.service.FocusSessionRecoveryScheduler;
import com.tomo.integration.storage.ProfileImageClient;
import com.tomo.notification.service.NotificationScheduler;
import com.tomo.user.client.SocialOauthHttpClient;
import com.tomo.user.entity.LoginSession;
import com.tomo.user.entity.SocialIdentity;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.entity.User;
import com.tomo.user.repository.LoginSessionRepository;
import com.tomo.user.repository.SocialIdentityRepository;
import com.tomo.user.repository.UserRepository;
import com.tomo.user.service.FirebaseInstallationDeletionScheduler;
import com.tomo.user.service.LoginSessionFacade;
import com.tomo.user.service.ProfileImageCleanupScheduler;
import com.tomo.user.service.ProfileImageService;
import com.tomo.user.service.RefreshTokenService;
import com.tomo.user.service.UserSignupService;
import com.tomo.user.service.model.TokenRefreshResult;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(
    properties = {
      "tomo.profile.default-image-url=https://example.com/default.png",
      "tomo.oauth.google.client-id=qa",
      "tomo.oauth.google.redirect-uri=https://example.com/google",
      "tomo.oauth.kakao.rest-api-key=qa",
      "tomo.oauth.kakao.redirect-uri=https://example.com/kakao",
      "spring.datasource.url=jdbc:tc:mysql:8.4.6:///tomo_user_qa",
      "tomo.redis.redisson.enabled=true",
      "tomo.redis.redisson.connection-pool-size=8",
      "tomo.redis.redisson.connection-minimum-idle-size=1",
      "tomo.redis.redisson.subscription-connection-pool-size=4",
      "tomo.redis.redisson.subscription-connection-minimum-idle-size=1",
      "spring.data.redis.connect-timeout=5s",
      "spring.data.redis.timeout=5s"
    })
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(UserQaSupport.ClockConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers
@MockitoBean(
    types = {
      FocusSessionRecoveryScheduler.class,
      FocusSessionOutboxScheduler.class,
      NotificationScheduler.class,
      ProfileImageCleanupScheduler.class,
      FirebaseInstallationDeletionScheduler.class
    })
abstract class UserQaSupport {
  static final long REQUEST_TIMEOUT_SECONDS = 15L;
  static final String RECOVERY_DEADLINES = "focus:recovery:deadlines";
  static final String DISCONNECT_DEADLINES = "focus:disconnect:deadlines";
  private static final long BARRIER_TIMEOUT_SECONDS = 5L;
  private static final String REVOKED_REFRESH = "__REVOKED__";
  static final long ACCESS_TTL_SECONDS = 3600L;
  static final long REFRESH_TTL_SECONDS = 604800L;
  static final long SIGNUP_TTL_SECONDS = 600L;
  static final int REQUIRED_AGREEMENTS = 3;
  static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;
  static final String REFRESH_KEY_PREFIX = "auth:refresh:session:";
  static final String AUTH = "/api/v1/auth/";
  static final String PKCE = "A".repeat(43);
  static final String DEFAULT_IMAGE = "https://example.com/default.png";
  static final String INVALID_ACCESS = "INVALID_ACCESS_TOKEN";
  static final String INVALID_REFRESH = "INVALID_REFRESH_TOKEN";
  static final String INVALID = "INVALID_REQUEST";
  static final String INTERNAL = "INTERNAL_SERVER_ERROR";
  static final String REGISTRATION = "/api/v1/users/me/push-registration";
  static final String PROFILE = "/api/v1/users/me";
  static final String PROFILE_EDIT = PROFILE + "/profile";

  @Container
  @SuppressWarnings("resource")
  private static final GenericContainer<?> REDIS =
      new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine")).withExposedPorts(6379);

  @Autowired MockMvc mockMvc;
  @Autowired ObjectMapper objectMapper;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired UserRepository userRepository;
  @Autowired SocialIdentityRepository socialIdentityRepository;
  @Autowired UserSignupService userSignupService;
  @Autowired LoginSessionFacade loginSessionFacade;
  @Autowired AccessTokenProvider accessTokenProvider;
  @Autowired CategoryCommandService categoryCommandService;
  @Autowired LoginSessionRepository loginSessionRepository;
  @Autowired QaClock clock;

  @Autowired SignupTokenProvider signupTokens;
  @Autowired StringRedisTemplate redis;

  @MockitoBean SocialOauthHttpClient oauth;
  @MockitoBean ProfileImageClient images;
  @MockitoSpyBean RefreshTokenService refreshTokens;

  private final List<String> createdUserIds = new ArrayList<>();

  private final Set<Long> createdSessionIds = new HashSet<>();

  private final Set<String> createdFocusSessionIds = new HashSet<>();

  @DynamicPropertySource
  static void redisProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.data.redis.host", REDIS::getHost);
    registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
  }

  @BeforeEach
  void setUp() {
    clock.set(Instant.now().truncatedTo(ChronoUnit.SECONDS));
  }

  @AfterEach
  void cleanup() {
    for (String userId : createdUserIds) {
      createdSessionIds.addAll(
          jdbcTemplate.queryForList(
              "SELECT login_session_id FROM login_sessions WHERE users_id = ?",
              Long.class,
              userId));
      jdbcTemplate.update("DELETE FROM notifications WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM notification_settings WHERE users_id = ?", userId);
      createdFocusSessionIds.addAll(
          jdbcTemplate.queryForList(
              "SELECT session_id FROM focus_sessions WHERE users_id = ?", String.class, userId));
      jdbcTemplate.update(
          "DELETE FROM reflection_distractions WHERE focus_reflections_id IN "
              + "(SELECT fr.focus_reflections_id FROM focus_reflections fr "
              + "JOIN focus_sessions fs ON fr.session_id = fs.session_id WHERE fs.users_id = ?)",
          userId);
      jdbcTemplate.update(
          "DELETE FROM focus_reflections WHERE session_id IN "
              + "(SELECT session_id FROM focus_sessions WHERE users_id = ?)",
          userId);
      jdbcTemplate.update(
          "DELETE FROM focus_intervals WHERE round_id IN "
              + "(SELECT r.round_id FROM focus_rounds r JOIN focus_sessions s "
              + "ON r.session_id = s.session_id WHERE s.users_id = ?)",
          userId);
      jdbcTemplate.update(
          "DELETE FROM focus_rounds WHERE session_id IN "
              + "(SELECT session_id FROM focus_sessions WHERE users_id = ?)",
          userId);

      jdbcTemplate.update("DELETE FROM focus_sessions WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM todos WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM category WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM login_sessions WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM social_identities WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM user_agreement WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM users WHERE users_id = ?", userId);
    }
    for (String sessionId : createdFocusSessionIds) {
      jdbcTemplate.update("DELETE FROM focus_session_outbox WHERE session_id = ?", sessionId);
      redis.delete(List.of(focusKey(sessionId), focusVersionKey(sessionId)));
      redis.opsForZSet().remove(RECOVERY_DEADLINES, sessionId);
      redis.opsForZSet().remove(DISCONNECT_DEADLINES, sessionId);
    }
    createdFocusSessionIds.clear();
    for (Long sessionId : createdSessionIds) {
      String key = REFRESH_KEY_PREFIX + sessionId;
      redis.delete(List.of(key, key + ":history"));
    }
    createdSessionIds.clear();
    createdUserIds.clear();
  }

  String createPendingUser(SocialProvider provider) {
    User user = userRepository.saveAndFlush(new User(now()));
    String userId = user.getId();
    createdUserIds.add(userId);
    socialIdentityRepository.saveAndFlush(
        new SocialIdentity(userId, provider, "qa-" + userId, null));
    return userId;
  }

  TestAccount createAccount() {
    return createActiveAccount(SocialProvider.GOOGLE);
  }

  TestAccount createActiveAccount(SocialProvider provider) {
    String userId = createPendingUser(provider);
    userSignupService.completeSignup(
        userId,
        "qa" + userId.replace("-", "").substring(0, 8),
        new ProfileImageService.StoredImage(DEFAULT_IMAGE, null));
    categoryCommandService.createCategory(userId, "전공");
    return createSession(userId);
  }

  TestAccount createSession(String userId) {
    TokenRefreshResult tokens = loginSessionFacade.issueForActiveUser(userId);
    long sessionId = accessTokenProvider.verify(tokens.accessToken()).loginSessionId();
    createdSessionIds.add(sessionId);
    return new TestAccount(userId, sessionId, tokens.accessToken(), tokens.refreshToken());
  }

  LocalDateTime now() {
    return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
  }

  ResultActions request(TestAccount account, MockHttpServletRequestBuilder request)
      throws Exception {
    return mockMvc.perform(
        request.header(HttpHeaders.AUTHORIZATION, "Bearer " + account.accessToken()));
  }

  JsonNode success(ResultActions result) throws Exception {
    MvcResult response =
        result
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.error").doesNotExist())
            .andExpect(jsonPath("$.meta.requestId").exists())
            .andExpect(jsonPath("$.meta.timestamp").isNotEmpty())
            .andReturn();
    return objectMapper.readTree(response.getResponse().getContentAsString());
  }

  void error(ResultActions result, int httpStatus, String code) throws Exception {
    result
        .andExpect(status().is(httpStatus))
        .andExpect(jsonPath("$.success").value(false))
        .andExpect(jsonPath("$.data").doesNotExist())
        .andExpect(jsonPath("$.error.code").value(code))
        .andExpect(jsonPath("$.error.message").isNotEmpty())
        .andExpect(jsonPath("$.meta.requestId").exists())
        .andExpect(jsonPath("$.meta.timestamp").isNotEmpty());
  }

  ResultActions jsonPatch(TestAccount account, String path, String body) throws Exception {
    return request(account, patch(path).contentType(MediaType.APPLICATION_JSON).content(body));
  }

  JsonNode getProfile(TestAccount account) throws Exception {
    JsonNode response = success(request(account, get(PROFILE)));
    assertProfilePrivacy(response, account);
    JsonNode responseBody = response.path("data");
    assertThat(responseBody.path("notificationEnabled").isBoolean()).isTrue();
    assertThat(responseBody.path("pushEnabled").isBoolean()).isTrue();
    JsonNode version = responseBody.path("pushRegistrationVersion");
    assertThat(version.isNull() || version.isTextual()).isTrue();
    return responseBody;
  }

  private static void assertProfilePrivacy(JsonNode response, TestAccount account) {
    for (String field : List.of("userId", "accessToken", "refreshToken", "signupToken")) {
      assertThat(response.findValues(field).isEmpty()).as("프로필 응답의 %s 필드 미노출", field).isTrue();
    }
    String json = response.toString();
    assertThat(json.contains(account.userId())).as("회원 ID 미노출").isFalse();
    assertThat(json.contains(account.accessToken())).as("Access Token 미노출").isFalse();
    assertThat(json.contains(account.refreshToken())).as("Refresh Token 미노출").isFalse();
  }

  ResultActions register(TestAccount account, String fid, String version) throws Exception {
    ObjectNode body = objectMapper.createObjectNode();
    body.put("fid", fid);
    body.put("expectedVersion", version);
    return jsonPatch(account, REGISTRATION, objectMapper.writeValueAsString(body));
  }

  String registrationVersion(TestAccount account, String fid, String version) throws Exception {
    JsonNode responseBody = success(register(account, fid, version)).path("data");
    JsonNode value = responseBody.path("version");
    assertThat(value.isNull() || value.isTextual()).isTrue();
    return value.isNull() ? null : value.asText();
  }

  LoginSession getSession(TestAccount account) {
    return loginSessionRepository.findById(account.sessionId()).orElseThrow();
  }

  User getUser(String id) {
    return userRepository.findById(id).orElseThrow();
  }

  String trackIdentity(SocialProvider provider, String subject) {
    String id =
        socialIdentityRepository
            .findByProviderAndProviderSubject(provider, subject)
            .orElseThrow()
            .getUserId();
    if (!createdUserIds.contains(id)) {
      createdUserIds.add(id);
    }
    return id;
  }

  int countSessions(String id) {
    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM login_sessions WHERE users_id = ?", Integer.class, id));
  }

  int countAgreements(String id) {
    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM user_agreement WHERE users_id = ?", Integer.class, id));
  }

  void assertPendingUnchanged(String id) {
    User pending = getUser(id);
    assertThat(pending.getAccountStatus().name()).isEqualTo("PENDING");
    assertThat(pending.getNickname()).isNull();
    assertThat(pending.getProfileImage()).isNull();
    assertThat(pending.getProfileImagePublicId()).isNull();
    assertThat(countSettings(id)).isZero();
    assertThat(countAgreements(id)).isZero();
    assertThat(countSessions(id)).isZero();
  }

  String redisKey(TestAccount account) {
    return REFRESH_KEY_PREFIX + account.sessionId();
  }

  ResultActions refresh(String token) throws Exception {
    return mockMvc.perform(post(AUTH + "refresh").header("Authorization", "Bearer " + token));
  }

  void emptySuccess(ResultActions result) throws Exception {
    assertThat(success(result).has("data")).isFalse();
  }

  void assertTokensBlocked(TestAccount account) throws Exception {
    error(request(account, get(PROFILE)), 401, INVALID_ACCESS);
    error(refresh(account.refreshToken()), 401, INVALID_REFRESH);
  }

  void stubSocialIdentity(String subject) {
    when(oauth.postForm(anyString(), any()))
        .thenReturn(objectMapper.createObjectNode().put("access_token", "qa-access"));
    ObjectNode identity = objectMapper.createObjectNode();
    identity.put("sub", subject).put("id", subject);
    identity.put("email_verified", true).put("email", "qa@example.com");
    identity
        .putObject("kakao_account")
        .put("is_email_valid", true)
        .put("is_email_verified", true)
        .put("email", "qa@example.com");
    when(oauth.getProfile(anyString(), anyString())).thenReturn(identity);
    when(oauth.postBearer(anyString(), anyString())).thenReturn(identity);
  }

  ResultActions login(SocialProvider provider, String code) throws Exception {
    boolean isGoogle = provider == SocialProvider.GOOGLE;
    ObjectNode body = objectMapper.createObjectNode().put("authorizationCode", code);
    if (isGoogle) {
      body.put("codeVerifier", PKCE);
    }
    return mockMvc.perform(
        post(AUTH + (isGoogle ? "google" : "kakao"))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body.toString()));
  }

  ObjectNode signupBody(String nickname) {
    ObjectNode body = objectMapper.createObjectNode().put("nickname", nickname);
    body.putObject("agreements")
        .put("age14OrOlder", true)
        .put("termsAgreed", true)
        .put("privacyAgreed", true);
    return body;
  }

  ResultActions sendProfile(
      HttpMethod method, String token, String body, MockMultipartFile... files) throws Exception {
    MockMultipartHttpServletRequestBuilder builder = multipart(method, PROFILE_EDIT);
    builder.file(
        new MockMultipartFile(
            "request", "", "application/json", body.getBytes(StandardCharsets.UTF_8)));
    for (MockMultipartFile file : files) {
      builder.file(file);
    }
    return mockMvc.perform(builder.header("Authorization", "Bearer " + token));
  }

  ResultActions signup(String token, String nickname, MockMultipartFile... files) throws Exception {
    return sendProfile(HttpMethod.POST, token, signupBody(nickname).toString(), files);
  }

  ResultActions edit(TestAccount account, String body, MockMultipartFile... files)
      throws Exception {
    return sendProfile(HttpMethod.PATCH, account.accessToken(), body, files);
  }

  static <T> List<T> runConcurrently(Callable<T> first, Callable<T> second) throws Exception {
    CyclicBarrier start = new CyclicBarrier(2);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<T> firstResult =
          executor.submit(
              () -> {
                start.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                return first.call();
              });
      Future<T> secondResult =
          executor.submit(
              () -> {
                start.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                return second.call();
              });
      return Arrays.asList(
          firstResult.get(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS),
          secondResult.get(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS));
    } finally {
      executor.shutdownNow();
    }
  }

  record TestAccount(String userId, long sessionId, String accessToken, String refreshToken) {}

  @TestConfiguration
  static class ClockConfig {
    @Bean
    @Primary
    QaClock qaClock() {
      return new QaClock();
    }
  }

  static class QaClock extends Clock {
    private final AtomicReference<Instant> time = new AtomicReference<>(Instant.now());

    void set(Instant instant) {
      time.set(instant);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zoneId) {
      InstantSource source = this::instant;
      return source.withZone(zoneId);
    }

    @Override
    public Instant instant() {
      return time.get();
    }
  }

  void assertOneActiveSession(TestAccount account) throws Exception {
    assertThat(countSessions(account.userId())).isOne();
    getProfile(account);
  }

  void assertNoProfileChanges(TestAccount account, User before) {
    User after = getUser(account.userId());
    assertThat(after.getNickname()).isEqualTo(before.getNickname());
    assertThat(after.getProfileImage()).isEqualTo(before.getProfileImage());
    assertThat(after.getProfileImagePublicId()).isEqualTo(before.getProfileImagePublicId());
  }

  static String focusKey(String id) {
    return "focus:session:{%s}".formatted(id);
  }

  static String focusVersionKey(String id) {
    return "focus:session:version:{%s}".formatted(id);
  }

  void trackFocusSession(String sessionId) {
    assertThat(sessionId).isNotBlank();
    createdFocusSessionIds.add(sessionId);
  }

  int countSettings(String userId) {
    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM notification_settings WHERE users_id = ?",
            Integer.class,
            userId));
  }

  void assertDefaultSettings(String userId) {
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification_settings WHERE users_id = ? "
                    + "AND todo_enabled_yn = '1' AND push_enabled_at IS NULL",
                Integer.class,
                userId))
        .isOne();
  }

  void assertRefreshRevoked(TestAccount account) {
    assertThat(redis.opsForValue().get(redisKey(account))).isEqualTo(REVOKED_REFRESH);
  }

  long assertTokenOwner(TestAccount account, String access, String refreshToken) {
    AccessTokenClaims claims = accessTokenProvider.verify(access);
    assertThat(claims.userId()).isEqualTo(account.userId());
    assertThat(refreshTokens.extractSessionId(refreshToken)).isEqualTo(claims.loginSessionId());
    return claims.loginSessionId();
  }

  TestAccount rotatedAccount(TestAccount account, JsonNode data) {
    String access = data.path("accessToken").asText("");
    String refreshToken = data.path("refreshToken").asText("");
    assertThat(access).isNotBlank().isNotEqualTo(account.accessToken());
    assertThat(refreshToken).isNotBlank().isNotEqualTo(account.refreshToken());
    assertThat(assertTokenOwner(account, access, refreshToken)).isEqualTo(account.sessionId());
    return new TestAccount(account.userId(), account.sessionId(), access, refreshToken);
  }
}
