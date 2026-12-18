package com.tomo.qa.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tomo.category.service.CategoryCommandService;
import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.common.auth.token.AccessTokenProvider;
import com.tomo.focus.service.FocusSessionOutboxScheduler;
import com.tomo.focus.service.FocusSessionRecoveryScheduler;
import com.tomo.integration.messaging.FcmClient;
import com.tomo.integration.messaging.FcmClient.Outcome;
import com.tomo.notification.entity.Notification;
import com.tomo.notification.entity.NotificationType;
import com.tomo.notification.repository.NotificationRepository;
import com.tomo.notification.service.NotificationFacade;
import com.tomo.notification.service.NotificationPushService;
import com.tomo.notification.service.NotificationScheduler;
import com.tomo.notification.service.NotificationService;
import com.tomo.todo.entity.Todo;
import com.tomo.todo.entity.TodoPriority;
import com.tomo.todo.repository.TodoRepository;
import com.tomo.todo.service.TodoCommandService;
import com.tomo.todo.service.command.CreateTodoCommand;
import com.tomo.user.entity.LoginSession;
import com.tomo.user.entity.SocialIdentity;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.entity.User;
import com.tomo.user.repository.LoginSessionRepository;
import com.tomo.user.repository.SocialIdentityRepository;
import com.tomo.user.repository.UserRepository;
import com.tomo.user.service.LoginSessionFacade;
import com.tomo.user.service.ProfileImageCleanupScheduler;
import com.tomo.user.service.ProfileImageService;
import com.tomo.user.service.UserSignupService;
import com.tomo.user.service.model.TokenRefreshResult;
import java.time.Clock;
import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:tc:mysql:8.4.6:///tomo_notification_qa",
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
@Import(NotificationQaSupport.ClockConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers
@MockitoBean(
    types = {
      FocusSessionRecoveryScheduler.class,
      FocusSessionOutboxScheduler.class,
      NotificationScheduler.class,
      ProfileImageCleanupScheduler.class
    })
abstract class NotificationQaSupport {
  static final String NOTIFICATIONS = "/api/v1/notifications";
  static final String SETTINGS = "/api/v1/users/me/notification-settings";
  static final String REGISTRATION = "/api/v1/users/me/push-registration";
  static final String PROFILE = "/api/v1/users/me";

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
  @Autowired TodoCommandService todoCommandService;
  @Autowired LoginSessionRepository loginSessionRepository;
  @Autowired NotificationRepository notificationRepository;
  @Autowired TodoRepository todoRepository;
  @Autowired NotificationFacade notificationFacade;
  @Autowired NotificationService notificationService;
  @Autowired NotificationPushService notificationPushService;
  @Autowired QaClock clock;
  @Autowired ActiveUserWriteLock activeUserWriteLock;
  @Autowired PlatformTransactionManager transactionManager;

  @MockitoBean FcmClient fcmClient;

  @MockitoBean(name = "notificationPushExecutor")
  ThreadPoolTaskExecutor pushExecutor;

  private final List<String> createdUserIds = new ArrayList<>();

  @DynamicPropertySource
  static void redisProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.data.redis.host", REDIS::getHost);
    registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
  }

  @BeforeEach
  void setUp() {
    clock.set(Instant.now().truncatedTo(ChronoUnit.SECONDS));
    when(fcmClient.isAvailable()).thenReturn(true);
    when(fcmClient.sendEach(anyList(), anyLong()))
        .thenAnswer(
            invocation -> {
              List<?> targets = invocation.getArgument(0);
              return Collections.nCopies(targets.size(), Outcome.ACCEPTED);
            });
    doAnswer(
            invocation -> {
              Runnable task = invocation.getArgument(0);
              task.run();
              return null;
            })
        .when(pushExecutor)
        .execute(any(Runnable.class));
  }

  @AfterEach
  void cleanup() {
    for (String userId : createdUserIds) {
      jdbcTemplate.update("DELETE FROM notifications WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM notification_settings WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM focus_sessions WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM todos WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM category WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM login_sessions WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM social_identities WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM user_agreement WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM users WHERE users_id = ?", userId);
    }
    createdUserIds.clear();
  }

  TestAccount createAccount() {
    User user = userRepository.saveAndFlush(new User(now()));
    String userId = user.getId();
    createdUserIds.add(userId);
    socialIdentityRepository.saveAndFlush(
        new SocialIdentity(userId, SocialProvider.GOOGLE, "qa-" + userId, null));
    userSignupService.completeSignup(
        userId,
        "qa" + userId.replace("-", "").substring(0, 8),
        new ProfileImageService.StoredImage("https://example.com/default.png", null));
    categoryCommandService.createCategory(userId, "전공");
    return createSession(userId);
  }

  TestAccount createSession(String userId) {
    TokenRefreshResult tokens = loginSessionFacade.issueForActiveUser(userId);
    long sessionId = accessTokenProvider.verify(tokens.accessToken()).loginSessionId();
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

  JsonNode profile(TestAccount account) throws Exception {
    JsonNode data = success(request(account, get(PROFILE))).path("data");
    assertThat(data.path("notificationEnabled").isBoolean()).isTrue();
    assertThat(data.path("pushEnabled").isBoolean()).isTrue();
    JsonNode version = data.path("pushRegistrationVersion");
    assertThat(version.isNull() || version.isTextual()).isTrue();
    return data;
  }

  JsonNode list(TestAccount account, MockHttpServletRequestBuilder query) throws Exception {
    JsonNode data = success(request(account, query)).path("data");
    assertThat(data.path("page").isIntegralNumber()).isTrue();
    assertThat(data.path("size").isIntegralNumber()).isTrue();
    assertThat(data.path("totalElements").isIntegralNumber()).isTrue();
    assertThat(data.path("suppressTodoNotification").isBoolean()).isTrue();
    assertThat(data.path("notification").isArray()).isTrue();
    for (JsonNode item : data.path("notification")) {
      assertThat(item.path("notificationId").isIntegralNumber()).isTrue();
      assertThat(item.path("read").isBoolean()).isTrue();
    }
    return data;
  }

  void updateSettings(TestAccount account, String body) throws Exception {
    assertThat(success(jsonPatch(account, SETTINGS, body)).has("data")).isFalse();
  }

  ResultActions register(TestAccount account, String fid, String version) throws Exception {
    ObjectNode body = objectMapper.createObjectNode();
    body.put("fid", fid);
    body.put("expectedVersion", version);
    return jsonPatch(account, REGISTRATION, objectMapper.writeValueAsString(body));
  }

  String registrationVersion(TestAccount account, String fid, String version) throws Exception {
    JsonNode data = success(register(account, fid, version)).path("data");
    JsonNode value = data.path("version");
    assertThat(value.isNull() || value.isTextual()).isTrue();
    return value.isNull() ? null : value.asText();
  }

  LoginSession session(TestAccount account) {
    return loginSessionRepository.findById(account.sessionId()).orElseThrow();
  }

  Notification notification(long id) {
    return notificationRepository.findById(id).orElseThrow();
  }

  long seedSystem(TestAccount account, LocalDateTime createdAt, LocalDateTime expiresAt) {
    return notificationRepository
        .saveAndFlush(
            new Notification(
                account.userId(),
                NotificationType.SYSTEM,
                "공지",
                "안내",
                null,
                null,
                createdAt,
                expiresAt))
        .getId();
  }

  Todo createTodo(TestAccount account, LocalDateTime scheduledFor) {
    todoCommandService.createTodo(
        new CreateTodoCommand(
            account.userId(),
            "학습",
            "전공",
            TodoPriority.HIGH,
            now().toLocalDate().plusDays(1),
            60,
            scheduledFor == null ? null : scheduledFor.atOffset(ZoneOffset.UTC)));
    Long todoId =
        jdbcTemplate.queryForObject(
            "SELECT MAX(todo_id) FROM todos WHERE users_id = ?", Long.class, account.userId());
    assertThat(todoId).isNotNull();
    return todoRepository.findById(todoId).orElseThrow();
  }

  NotificationScheduler scheduler() {
    return new NotificationScheduler(
        notificationFacade, notificationService, notificationPushService);
  }

  int notificationCount(TestAccount account) {
    Integer count =
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM notifications WHERE users_id = ?",
            Integer.class,
            account.userId());
    assertThat(count).isNotNull();
    return count;
  }

  Map<String, Object> settingsRow(TestAccount account) {
    return jdbcTemplate.queryForMap(
        "SELECT todo_enabled_yn, updated_at, push_enabled_at FROM notification_settings WHERE users_id = ?",
        account.userId());
  }

  static String testFid(char character) {
    return String.valueOf(character).repeat(22);
  }

  void assertUserLockConflict(TestAccount account, Callable<ResultActions> action)
      throws Exception {
    TransactionTemplate transaction = new TransactionTemplate(transactionManager);
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<?> holder =
          executor.submit(
              () ->
                  transaction.executeWithoutResult(
                      status -> {
                        activeUserWriteLock.requireActiveUser(account.userId());
                        locked.countDown();
                        await(release);
                      }));
      await(locked);
      transaction.executeWithoutResult(
          status -> {
            Integer previous =
                jdbcTemplate.queryForObject(
                    "SELECT @@SESSION.innodb_lock_wait_timeout", Integer.class);
            assertThat(previous).isNotNull();
            jdbcTemplate.update("SET SESSION innodb_lock_wait_timeout = 1");
            try {
              error(action.call(), 409, "CONCURRENT_REQUEST_CONFLICT");
            } catch (Exception exception) {
              throw new IllegalStateException("잠금 경합 요청 검증 실패", exception);
            } finally {
              jdbcTemplate.update("SET SESSION innodb_lock_wait_timeout = ?", previous);
              status.setRollbackOnly();
            }
          });
      release.countDown();
      holder.get(15, TimeUnit.SECONDS);
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }

  static <T> List<T> runConcurrently(Callable<T> first, Callable<T> second) throws Exception {
    CyclicBarrier start = new CyclicBarrier(2);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<T> firstResult =
          executor.submit(
              () -> {
                start.await(5, TimeUnit.SECONDS);
                return first.call();
              });
      Future<T> secondResult =
          executor.submit(
              () -> {
                start.await(5, TimeUnit.SECONDS);
                return second.call();
              });
      return Arrays.asList(
          firstResult.get(15, TimeUnit.SECONDS), secondResult.get(15, TimeUnit.SECONDS));
    } finally {
      executor.shutdownNow();
    }
  }

  static void await(CountDownLatch latch) {
    try {
      if (!latch.await(15, TimeUnit.SECONDS)) {
        throw new IllegalStateException("동시성 테스트의 대기 시간이 초과되었습니다.");
      }
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("동시성 테스트가 중단되었습니다.", exception);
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
}
