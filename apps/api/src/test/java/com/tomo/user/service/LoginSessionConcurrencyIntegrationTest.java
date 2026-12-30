package com.tomo.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomo.category.entity.Category;
import com.tomo.category.repository.CategoryRepository;
import com.tomo.category.service.CategoryCommandService;
import com.tomo.category.service.CategoryQueryService;
import com.tomo.category.service.CategoryWithdrawalService;
import com.tomo.common.auth.config.JwtConfig;
import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.auth.token.AccessTokenProvider;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.ErrorCode;
import com.tomo.focus.entity.FocusSessionOutboxEventType;
import com.tomo.focus.entity.FocusSessionStatus;
import com.tomo.focus.repository.FocusIntervalRepository;
import com.tomo.focus.repository.FocusRoundRepository;
import com.tomo.focus.repository.FocusSessionOutboxRepository;
import com.tomo.focus.repository.FocusSessionRepository;
import com.tomo.focus.service.FocusCommandService;
import com.tomo.focus.service.FocusQueryService;
import com.tomo.focus.service.FocusSessionOutboxPublisher;
import com.tomo.focus.service.command.StartFocusSessionCommand;
import com.tomo.integration.redis.RedisStringClient;
import com.tomo.notification.entity.NotificationSettings;
import com.tomo.notification.repository.NotificationSettingsRepository;
import com.tomo.notification.service.NotificationFacade;
import com.tomo.notification.service.NotificationService;
import com.tomo.notification.service.NotificationSettingsService;
import com.tomo.notification.service.NotificationWithdrawalService;
import com.tomo.retrospective.entity.FocusDistractionCode;
import com.tomo.retrospective.repository.FocusReflectionRepository;
import com.tomo.retrospective.repository.ReflectionDistractionRepository;
import com.tomo.retrospective.service.RetrospectiveCommandService;
import com.tomo.retrospective.service.RetrospectiveFacade;
import com.tomo.retrospective.service.RetrospectiveQueryService;
import com.tomo.retrospective.service.command.CreateFocusReflectionCommand;
import com.tomo.todo.entity.Todo;
import com.tomo.todo.entity.TodoPriority;
import com.tomo.todo.repository.TodoRepository;
import com.tomo.todo.service.TodoAccessService;
import com.tomo.todo.service.TodoCommandService;
import com.tomo.todo.service.TodoFacade;
import com.tomo.todo.service.TodoQueryService;
import com.tomo.todo.service.command.CreateTodoCommand;
import com.tomo.user.entity.AccountStatus;
import com.tomo.user.entity.DocumentVersion;
import com.tomo.user.entity.LoginSession;
import com.tomo.user.entity.SocialIdentity;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.entity.User;
import com.tomo.user.entity.UserAgreement;
import com.tomo.user.exception.UserErrorCode;
import com.tomo.user.repository.DocumentVersionRepository;
import com.tomo.user.repository.LoginSessionRepository;
import com.tomo.user.repository.SocialIdentityRepository;
import com.tomo.user.repository.UserAgreementRepository;
import com.tomo.user.repository.UserRepository;
import com.tomo.user.service.model.TokenRefreshResult;
import io.jsonwebtoken.Jwts;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@DataJpaTest
@Import({
  JwtConfig.class,
  LoginSessionConcurrencyIntegrationTest.WithdrawalTestConfig.class,
  LoginSessionService.class,
  FirebaseInstallationDeletionService.class,
  UserCommandService.class,
  UserProfileFacade.class,
  UserProfileReadService.class,
  NotificationFacade.class,
  NotificationService.class,
  NotificationSettingsService.class,
  UserProfileQueryService.class,
  SocialIdentityQueryService.class,
  SocialAccountService.class,
  NicknameService.class,
  UserFocusSessionLockServiceImpl.class,
  FocusCommandService.class,
  FocusQueryService.class,
  FocusSessionOutboxPublisher.class,
  RetrospectiveCommandService.class,
  RetrospectiveQueryService.class,
  RetrospectiveFacade.class,
  TodoAccessService.class,
  TodoCommandService.class,
  TodoQueryService.class,
  TodoFacade.class,
  CategoryCommandService.class,
  CategoryQueryService.class
})
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
class LoginSessionConcurrencyIntegrationTest {
  @Container
  private static final GenericContainer<?> REDIS =
      new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine")).withExposedPorts(6379);

  private static LettuceConnectionFactory connectionFactory;
  private static StringRedisTemplate redisTemplate;
  private static RedissonClient lockClient;

  @Autowired private EntityManager entityManager;
  @Autowired private UserRepository userRepository;
  @Autowired private LoginSessionRepository loginSessionRepository;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private LoginSessionService sessionService;
  @Autowired private FirebaseInstallationDeletionService installationDeletionService;
  @Autowired private UserCommandService userCommandService;
  @Autowired private SocialAccountService socialAccountService;
  @Autowired private UserProfileFacade userProfileFacade;
  @Autowired private NotificationSettingsRepository notificationSettingsRepository;
  @Autowired private NotificationWithdrawalService notificationWithdrawalService;
  @Autowired private CategoryCommandService categoryCommandService;
  @Autowired private CategoryRepository categoryRepository;
  @Autowired private TodoCommandService todoCommandService;
  @Autowired private TodoFacade todoFacade;
  @Autowired private TodoRepository todoRepository;
  @Autowired private FocusCommandService focusCommandService;
  @Autowired private FocusSessionRepository focusSessionRepository;
  @Autowired private FocusRoundRepository focusRoundRepository;
  @Autowired private FocusIntervalRepository focusIntervalRepository;
  @Autowired private FocusSessionOutboxRepository outboxRepository;
  @Autowired private RetrospectiveCommandService retrospectiveCommandService;
  @Autowired private RetrospectiveFacade retrospectiveFacade;
  @Autowired private FocusReflectionRepository reflectionRepository;
  @Autowired private ReflectionDistractionRepository distractionRepository;
  @Autowired private SocialIdentityRepository socialIdentityRepository;
  @Autowired private UserAgreementRepository userAgreementRepository;
  @Autowired private DocumentVersionRepository documentVersionRepository;

  @MockitoBean private SocialLoginFacade socialLoginFacade;
  @MockitoBean private ProfileImageService profileImageService;

  private TransactionTemplate transactionTemplate;
  private LoginSessionFacade facade;
  private RefreshTokenService refreshTokenService;
  private Clock clock;
  private String userId;
  private volatile long sessionId;
  private String initialRefreshToken;
  private String createdFocusId;
  private final AtomicLong additionalSessionId = new AtomicLong();

  @BeforeAll
  static void initializeRedis() {
    RedisStandaloneConfiguration redisConfiguration =
        new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379));

    connectionFactory = new LettuceConnectionFactory(redisConfiguration);
    connectionFactory.afterPropertiesSet();

    redisTemplate = new StringRedisTemplate(connectionFactory);
    redisTemplate.afterPropertiesSet();

    Config config = new Config();
    config
        .useSingleServer()
        .setAddress("redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));

    lockClient = Redisson.create(config);
  }

  @AfterAll
  static void closeRedis() {
    lockClient.shutdown();
    connectionFactory.destroy();
  }

  @BeforeEach
  void createActiveSession() {
    Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    clock = Clock.fixed(now, ZoneOffset.UTC);
    transactionTemplate = new TransactionTemplate(transactionManager);
    refreshTokenService = new RefreshTokenService(new RedisStringClient(redisTemplate), clock);
    AccessTokenProvider accessTokenProvider =
        new AccessTokenProvider(Jwts.SIG.HS256.key().build(), clock);
    facade =
        new LoginSessionFacade(
            sessionService,
            refreshTokenService,
            accessTokenProvider,
            clock,
            transactionManager,
            lockClient,
            Duration.ofHours(1),
            Duration.ofDays(7));

    User user = userRepository.saveAndFlush(new User(LocalDateTime.now(ZoneOffset.UTC)));
    userId = user.getId();
    transactionTemplate.executeWithoutResult(
        status ->
            entityManager
                .createNativeQuery(
                    "update users "
                        + "set nickname = :nickname, account_status = 'ACTIVE' "
                        + "where users_id = :userId")
                .setParameter("nickname", "test-" + userId)
                .setParameter("userId", userId)
                .executeUpdate());

    LocalDateTime issuedAt = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
    notificationSettingsRepository.saveAndFlush(new NotificationSettings(userId, "1", issuedAt));
    LocalDateTime expiresAt = issuedAt.plusDays(2);
    LoginSession session =
        loginSessionRepository.saveAndFlush(new LoginSession(userId, issuedAt, expiresAt));
    sessionId = session.getId();
    initialRefreshToken = refreshTokenService.issue(sessionId, expiresAt);
  }

  @AfterEach
  void removeTestState() {
    if (userId != null) {
      for (LoginSession session : loginSessionRepository.findByUserId(userId)) {
        removeRedisSession(session.getId());
      }
      transactionTemplate.executeWithoutResult(
          status -> {
            List<String> sessionIds = focusSessionRepository.findSessionIdsByUserId(userId);
            if (!sessionIds.isEmpty()) {
              retrospectiveCommandService.deleteBySessionIds(sessionIds);
              focusIntervalRepository.deleteAllBySessionIds(sessionIds);
              focusRoundRepository.deleteAllBySessionIds(sessionIds);
              focusSessionRepository.deleteAllByUserId(userId);
              outboxRepository.deleteAllBySessionIds(sessionIds);
            }
            if (createdFocusId != null && !sessionIds.contains(createdFocusId)) {
              outboxRepository.deleteAllBySessionIds(List.of(createdFocusId));
            }
            notificationWithdrawalService.deleteAllByUserId(userId);
            todoRepository.deleteAllByUserId(userId);
            categoryRepository.deleteAllByUserId(userId);
            socialIdentityRepository.deleteAllByUserId(userId);
            userAgreementRepository.deleteAllByUserId(userId);
            loginSessionRepository.deleteAllByUserId(userId);
            userRepository.findById(userId).ifPresent(userRepository::delete);
          });
    }
    removeRedisSession(sessionId);
    removeRedisSession(additionalSessionId.get());
  }

  private void removeRedisSession(long id) {
    if (id > 0) {
      String key = "auth:refresh:session:" + id;
      redisTemplate.delete(List.of(key, key + ":history"));
    }
  }

  @Test
  @DisplayName("같은 Refresh Token의 동시 재발급은 한 번만 성공하고 DB 만료는 7일로 연장된다")
  void allowsOnlyOneConcurrentRefresh() throws Exception {
    // given
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      Future<Object> first =
          executor.submit(
              () -> {
                start.await();
                try {
                  return facade.refresh(initialRefreshToken);
                } catch (BusinessException exception) {
                  return exception.getErrorCode();
                }
              });
      Future<Object> second =
          executor.submit(
              () -> {
                start.await();
                try {
                  return facade.refresh(initialRefreshToken);
                } catch (BusinessException exception) {
                  return exception.getErrorCode();
                }
              });

      // when
      start.countDown();
      Object firstResult = first.get(20, TimeUnit.SECONDS);
      Object secondResult = second.get(20, TimeUnit.SECONDS);

      // then
      assertThat(List.of(firstResult, secondResult))
          .filteredOn(value -> value instanceof TokenRefreshResult)
          .hasSize(1);
      assertThat(List.of(firstResult, secondResult)).contains(AuthErrorCode.INVALID_REFRESH_TOKEN);
      LocalDateTime expectedExpiration =
          LocalDateTime.ofInstant(clock.instant().plus(Duration.ofDays(7)), ZoneOffset.UTC);
      assertThat(loginSessionRepository.findById(sessionId).orElseThrow().getExpiresAt())
          .isEqualTo(expectedExpiration);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("로그아웃과 재발급이 경합해도 폐기된 세션이 다시 활성화되지 않는다")
  void doesNotRecreateSessionAfterLogout() throws Exception {
    // given
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      Future<String> logout =
          executor.submit(
              () -> {
                start.await();
                facade.logout(userId, sessionId);
                return "LOGGED_OUT";
              });
      Future<String> refresh =
          executor.submit(
              () -> {
                start.await();
                try {
                  facade.refresh(initialRefreshToken);
                  return "REFRESHED";
                } catch (BusinessException exception) {
                  if (exception.getErrorCode() != AuthErrorCode.INVALID_REFRESH_TOKEN) {
                    throw exception;
                  }
                  return "REJECTED";
                }
              });

      // when
      start.countDown();
      String logoutResult = logout.get(20, TimeUnit.SECONDS);
      String refreshResult = refresh.get(20, TimeUnit.SECONDS);

      // then
      assertThat(logoutResult).isEqualTo("LOGGED_OUT");
      assertThat(refreshResult).isIn("REFRESHED", "REJECTED");
      assertThat(loginSessionRepository.findById(sessionId)).isEmpty();
      assertThat(redisTemplate.opsForValue().get("auth:refresh:session:" + sessionId))
          .isEqualTo("__REVOKED__");
      assertThat(sessionService.isValidAccessSession(userId, sessionId)).isFalse();
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("10초 후 직전 Refresh Token 재사용은 해당 기기 세션만 폐기한다")
  void revokesAfterLatePreviousTokenReplay() {
    // given
    facade.refresh(initialRefreshToken);
    String key = "auth:refresh:session:" + sessionId;
    String historyKey = key + ":history";
    String stored = redisTemplate.opsForValue().get(historyKey);
    assertThat(stored).isNotNull();
    String[] segments = stored.split(":");
    assertThat(segments).hasSize(3);
    long oldRotationTime = System.currentTimeMillis() - Duration.ofMinutes(5).toMillis();
    redisTemplate
        .opsForValue()
        .set(
            historyKey,
            segments[0] + ":" + segments[1] + ":" + oldRotationTime,
            Duration.ofDays(7));

    // when
    // then
    assertThatThrownBy(() -> facade.refresh(initialRefreshToken))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(AuthErrorCode.INVALID_REFRESH_TOKEN));
    assertThat(loginSessionRepository.findById(sessionId)).isEmpty();
    assertThat(redisTemplate.opsForValue().get(key)).isEqualTo("__REVOKED__");
  }

  @Test
  @DisplayName("10초 이내 직전 Refresh Token 재사용은 거부하되 로그인 세션을 유지한다")
  void rejectsPreviousWithinGraceWithoutRevokingSession() {
    // given
    TokenRefreshResult refreshed = facade.refresh(initialRefreshToken);

    assertThat(refreshed.refreshToken()).isNotEqualTo(initialRefreshToken);

    // when
    // then
    assertThatThrownBy(() -> facade.refresh(initialRefreshToken))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(AuthErrorCode.INVALID_REFRESH_TOKEN));

    assertThat(loginSessionRepository.findById(sessionId)).isPresent();

    String key = "auth:refresh:session:" + sessionId;

    assertThat(redisTemplate.opsForValue().get(key)).isNotNull().isNotEqualTo("__REVOKED__");
  }

  @Test
  @DisplayName("실제 탈퇴 트랜잭션을 커밋하면 회원 개인정보와 MVP 연관 데이터 및 모든 세션을 삭제한다")
  void commitsWithdrawalWithOwnedData() {
    // given
    prepareSocialIdentity();
    LearningData data = prepareLearningData();
    prepareAgreement();
    UserWithdrawalFacade withdrawal = withdrawalFacade(categoryCommandService);

    // when
    withdraw(withdrawal);

    // then
    assertWithdrawn();
    assertThat(userAgreementRepository.findByUserId(userId)).isEmpty();
    assertThat(todoRepository.existsById(data.todoId())).isFalse();
    assertThat(categoryRepository.existsById(data.categoryId())).isFalse();
    assertThat(focusSessionRepository.existsById(data.focusId())).isFalse();
    assertThat(focusRoundRepository.existsById(data.roundId())).isFalse();
    assertThat(focusIntervalRepository.existsById(data.intervalId())).isFalse();
    assertThat(reflectionRepository.existsById(data.reflectionId())).isFalse();
    assertThat(distractionRepository.findAllByFocusReflectionId(data.reflectionId())).isEmpty();
    assertThat(
            outboxRepository.findAll().stream()
                .filter(event -> data.focusId().equals(event.getSessionId()))
                .toList())
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event.getEventType())
                  .isEqualTo(FocusSessionOutboxEventType.DELETE_SESSION);
              assertThat(event.getEventVersion()).isEqualTo(data.eventVersion() + 1);
            });
  }

  @Test
  @DisplayName("탈퇴 DB 커밋 직전 예외가 발생하면 삭제한 연관 데이터와 회원 상태를 모두 롤백한다")
  void rollsBackActualWithdrawalBeforeCommit() {
    // given
    prepareSocialIdentity();
    LearningData data = prepareLearningData();
    prepareAgreement();
    User before = userRepository.findById(userId).orElseThrow();
    String refreshKey = "auth:refresh:session:" + sessionId;
    String storedRefresh = redisTemplate.opsForValue().get(refreshKey);
    CategoryWithdrawalService failingAtCommit =
        id -> {
          categoryCommandService.deleteAllByUserId(id);
          TransactionSynchronizationManager.registerSynchronization(
              new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                  throw new IllegalStateException("forced withdrawal commit failure");
                }
              });
        };
    UserWithdrawalFacade withdrawal = withdrawalFacade(failingAtCommit);

    // when
    Throwable thrown = catchThrowable(() -> withdraw(withdrawal));

    // then
    assertThat(thrown)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("forced withdrawal commit failure");
    User restored = userRepository.findById(userId).orElseThrow();
    assertThat(restored.getAccountStatus()).isEqualTo(AccountStatus.ACTIVE);
    assertThat(restored.getNickname()).isEqualTo(before.getNickname());
    assertThat(restored.getProfileImage()).isEqualTo(before.getProfileImage());
    assertThat(restored.getProfileImagePublicId()).isEqualTo(before.getProfileImagePublicId());
    assertThat(sessionService.isValidAccessSession(userId, sessionId)).isTrue();
    assertThat(socialIdentityRepository.findByUserId(userId)).isPresent();
    assertThat(userAgreementRepository.findByUserId(userId)).hasSize(1);
    assertThat(todoRepository.existsById(data.todoId())).isTrue();
    assertThat(categoryRepository.existsById(data.categoryId())).isTrue();
    assertThat(focusSessionRepository.existsById(data.focusId())).isTrue();
    assertThat(focusRoundRepository.existsById(data.roundId())).isTrue();
    assertThat(focusIntervalRepository.existsById(data.intervalId())).isTrue();
    assertThat(reflectionRepository.existsById(data.reflectionId())).isTrue();
    assertThat(distractionRepository.findAllByFocusReflectionId(data.reflectionId())).hasSize(1);
    assertThat(
            outboxRepository.findAll().stream()
                .filter(event -> data.focusId().equals(event.getSessionId()))
                .toList())
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event.getEventType()).isEqualTo(FocusSessionOutboxEventType.SYNC_SESSION);
              assertThat(event.getEventVersion()).isEqualTo(data.eventVersion());
            });
    assertThat(storedRefresh).isNotNull();
    assertThat(redisTemplate.opsForValue().get(refreshKey)).isEqualTo(storedRefresh);
    verify(profileImageService, never()).deleteQuietly(any());
  }

  @Test
  @DisplayName("탈퇴가 사용자 행을 잠근 상태에서는 새 로그인 세션이 생성되지 않는다")
  void rejectsLoginDuringWithdrawal() throws Exception {
    // given
    prepareSocialIdentity();

    // when
    Throwable thrown = runDuringWithdrawal(() -> facade.issueForActiveUser(userId));

    // then
    assertBusinessError(thrown, AuthErrorCode.SOCIAL_LOGIN_FORBIDDEN);
    assertWithdrawn();
  }

  @Test
  @DisplayName("탈퇴 중 기존 Refresh Token 재발급 요청은 세션 삭제 후 거부된다")
  void rejectsRefreshDuringWithdrawal() throws Exception {
    // given
    prepareSocialIdentity();

    // when
    Throwable thrown = runDuringWithdrawal(() -> facade.refresh(initialRefreshToken));

    // then
    assertBusinessError(thrown, AuthErrorCode.INVALID_REFRESH_TOKEN);
    assertWithdrawn();
  }

  @Test
  @DisplayName("탈퇴 중 프로필 복원 요청이 경합해도 DELETE 회원의 프로필이 다시 저장되지 않는다")
  void rejectsProfileUpdateDuringWithdrawal() throws Exception {
    // given
    prepareSocialIdentity();
    when(profileImageService.uploadOrDefault(null))
        .thenReturn(new ProfileImageService.StoredImage("https://example.com/default.png", null));

    // when
    Throwable thrown =
        runDuringWithdrawal(() -> userProfileFacade.updateProfile(userId, null, true, null));

    // then
    assertBusinessError(thrown, UserErrorCode.PROFILE_UPDATE_FORBIDDEN);
    assertWithdrawn();
  }

  @Test
  @DisplayName("탈퇴 중 To-do 생성 요청이 경합해도 탈퇴 회원의 To-do가 다시 생성되지 않는다")
  void rejectsTodoCreationDuringWithdrawal() throws Exception {
    // given
    prepareSocialIdentity();
    categoryRepository.saveAndFlush(new Category(userId, "전공"));
    CreateTodoCommand command =
        new CreateTodoCommand(
            userId,
            "새 학습",
            "전공",
            TodoPriority.HIGH,
            LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).toLocalDate().plusDays(1),
            60,
            null);

    // when
    Throwable thrown = runDuringWithdrawal(() -> todoFacade.createTodo(command));

    // then
    assertBusinessError(thrown, AuthErrorCode.INVALID_ACCESS_TOKEN);
    assertWithdrawn();
    assertThat(
            todoRepository.findAll().stream()
                .filter(todo -> userId.equals(todo.getUserId()))
                .toList())
        .isEmpty();
  }

  @Test
  @DisplayName("탈퇴 중 회고 생성 요청이 경합해도 삭제된 집중 세션에 회고를 다시 생성하지 않는다")
  void rejectsReflectionCreationDuringWithdrawal() throws Exception {
    // given
    prepareSocialIdentity();
    String focusId = prepareStoppedFocus(null);
    CreateFocusReflectionCommand command = reflectionCommand(focusId);

    // when
    Throwable thrown = runDuringWithdrawal(() -> retrospectiveFacade.createReflection(command));

    // then
    assertBusinessError(thrown, AuthErrorCode.INVALID_ACCESS_TOKEN);
    assertWithdrawn();
    assertThat(focusSessionRepository.existsById(focusId)).isFalse();
    assertThat(reflectionRepository.existsBySessionId(focusId)).isFalse();
  }

  @Test
  @DisplayName("최초 토큰 발급 도중 탈퇴가 완료되면 토큰을 반환하지 않고 Redis 토큰을 폐기한다")
  void rejectsInitialLoginAfterWithdrawal() throws Exception {
    // given
    prepareSocialIdentity();
    RefreshTokenService pausedTokenService = spy(refreshTokenService);
    CountDownLatch issued = new CountDownLatch(1);
    CountDownLatch resumeLogin = new CountDownLatch(1);
    doAnswer(
            invocation -> {
              additionalSessionId.set(invocation.getArgument(0, Long.class));
              String token = (String) invocation.callRealMethod();
              issued.countDown();
              awaitLatch(resumeLogin);
              return token;
            })
        .when(pausedTokenService)
        .issue(anyLong(), any(LocalDateTime.class));
    LoginSessionFacade pausedLogin =
        new LoginSessionFacade(
            sessionService,
            pausedTokenService,
            new AccessTokenProvider(Jwts.SIG.HS256.key().build(), clock),
            clock,
            transactionManager,
            lockClient,
            Duration.ofHours(1),
            Duration.ofDays(7));
    UserWithdrawalFacade withdrawal = withdrawalFacade(categoryCommandService);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      // when
      Future<Throwable> login =
          executor.submit(() -> catchThrowable(() -> pausedLogin.issueForActiveUser(userId)));
      awaitLatch(issued);
      withdraw(withdrawal);
      resumeLogin.countDown();
      Throwable thrown = login.get(20, TimeUnit.SECONDS);

      // then
      assertBusinessError(thrown, AuthErrorCode.INVALID_ACCESS_TOKEN);
      assertWithdrawn();
      assertThat(additionalSessionId.get()).isPositive();
      assertThat(
              redisTemplate.opsForValue().get("auth:refresh:session:" + additionalSessionId.get()))
          .isEqualTo("__REVOKED__");
    } finally {
      resumeLogin.countDown();
      executor.shutdownNow();
      assertThat(executor.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
    }
  }

  private Throwable runDuringWithdrawal(Runnable competingWrite) throws Exception {
    CountDownLatch deleting = new CountDownLatch(1);
    CountDownLatch allowCommit = new CountDownLatch(1);
    CountDownLatch requestStarted = new CountDownLatch(1);
    CategoryWithdrawalService pausedCategoryDeletion =
        id -> {
          categoryCommandService.deleteAllByUserId(id);
          deleting.countDown();
          awaitLatch(allowCommit);
        };
    UserWithdrawalFacade withdrawal = withdrawalFacade(pausedCategoryDeletion);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> deletion = executor.submit(() -> withdraw(withdrawal));
      awaitLatch(deleting);
      Future<Throwable> write =
          executor.submit(
              () -> {
                requestStarted.countDown();
                return catchThrowable(competingWrite::run);
              });
      awaitLatch(requestStarted);
      assertThatThrownBy(() -> write.get(250, TimeUnit.MILLISECONDS))
          .isInstanceOf(TimeoutException.class);
      allowCommit.countDown();
      deletion.get(20, TimeUnit.SECONDS);
      return write.get(20, TimeUnit.SECONDS);
    } finally {
      allowCommit.countDown();
      executor.shutdownNow();
      assertThat(executor.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
    }
  }

  private static void awaitLatch(CountDownLatch latch) {
    try {
      if (!latch.await(20, TimeUnit.SECONDS)) {
        throw new IllegalStateException("동시성 테스트 대기 시간 초과");
      }
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("동시성 테스트 대기 중단", exception);
    }
  }

  private UserWithdrawalFacade withdrawalFacade(CategoryWithdrawalService categoryDeletion) {
    return new UserWithdrawalFacade(
        userCommandService,
        installationDeletionService,
        socialAccountService,
        socialLoginFacade,
        sessionService,
        facade,
        retrospectiveCommandService,
        focusCommandService,
        notificationWithdrawalService,
        todoCommandService,
        categoryDeletion,
        lockClient,
        transactionManager);
  }

  private void withdraw(UserWithdrawalFacade withdrawal) {
    withdrawal.withdraw(userId, sessionId, "withdrawal-code", "A".repeat(43), null);
  }

  private void prepareSocialIdentity() {
    socialIdentityRepository.saveAndFlush(
        new SocialIdentity(userId, SocialProvider.GOOGLE, "withdrawal-" + userId, null));
    transactionTemplate.executeWithoutResult(
        status -> {
          User user = userRepository.findById(userId).orElseThrow();
          assertThat(
                  userRepository.updateActiveProfile(
                      userId,
                      user.getNickname(),
                      "https://example.com/profile.png",
                      "profile-" + userId,
                      LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)))
              .isEqualTo(1);
        });
  }

  private void prepareAgreement() {
    DocumentVersion document = documentVersionRepository.findAll().getFirst();
    userAgreementRepository.saveAndFlush(
        new UserAgreement(
            userId,
            document.getDocumentType(),
            document.getId(),
            true,
            LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)));
  }

  private LearningData prepareLearningData() {
    LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    Category category = categoryRepository.saveAndFlush(new Category(userId, "전공"));
    Todo todo =
        todoRepository.saveAndFlush(
            new Todo(
                userId, "학습", "전공", TodoPriority.HIGH, now.toLocalDate(), 60, null, null, now));
    String focusId = prepareStoppedFocus(todo.getId());
    long roundId =
        focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc(focusId).getFirst().getId();
    long intervalId =
        focusIntervalRepository
            .findAllByRoundIdInOrderByStartedAtAsc(List.of(roundId))
            .getFirst()
            .getId();
    long reflectionId = retrospectiveFacade.createReflection(reflectionCommand(focusId)).recordId();
    long eventVersion = focusSessionRepository.findById(focusId).orElseThrow().getEventVersion();
    return new LearningData(
        category.getId(), todo.getId(), focusId, roundId, intervalId, reflectionId, eventVersion);
  }

  private String prepareStoppedFocus(Long todoId) {
    createdFocusId =
        focusCommandService
            .startSession(new StartFocusSessionCommand(userId, 25, 5, 1, todoId))
            .sessionId();
    transactionTemplate.executeWithoutResult(
        status ->
            assertThat(
                    focusSessionRepository.updateStatus(
                        createdFocusId,
                        FocusSessionStatus.STOPPED,
                        LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)))
                .isEqualTo(1));
    return createdFocusId;
  }

  private CreateFocusReflectionCommand reflectionCommand(String focusId) {
    return new CreateFocusReflectionCommand(
        userId, focusId, 4, List.of(FocusDistractionCode.FATIGUE), null, "회고");
  }

  private void assertWithdrawn() {
    User user = userRepository.findById(userId).orElseThrow();
    assertThat(user.getAccountStatus()).isEqualTo(AccountStatus.DELETE);
    assertThat(user.getNickname()).isNull();
    assertThat(user.getProfileImage()).isNull();
    assertThat(user.getProfileImagePublicId()).isNull();
    assertThat(loginSessionRepository.findByUserId(userId)).isEmpty();
    assertThat(socialIdentityRepository.findByUserId(userId)).isEmpty();
    assertThat(sessionService.isValidAccessSession(userId, sessionId)).isFalse();
    assertThat(redisTemplate.opsForValue().get("auth:refresh:session:" + sessionId))
        .isEqualTo("__REVOKED__");
  }

  private static void assertBusinessError(Throwable thrown, ErrorCode errorCode) {
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(errorCode));
  }

  private record LearningData(
      long categoryId,
      long todoId,
      String focusId,
      long roundId,
      long intervalId,
      long reflectionId,
      long eventVersion) {}

  @TestConfiguration(proxyBeanMethods = false)
  @EnableTransactionManagement(proxyTargetClass = true)
  static class WithdrawalTestConfig {
    @Bean
    ObjectMapper objectMapper() {
      return new ObjectMapper();
    }
  }

  @Test
  @DisplayName("푸시 등록과 로그아웃이 경합하더라도 삭제된 로그인 세션이나 등록이 되살아나지 않는다")
  void doesNotRestorePushRegistrationAfterLogout() throws Exception {
    // given
    String fid = "c123456789012345678901";
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      Future<String> registration =
          executor.submit(
              () -> {
                start.await();
                try {
                  sessionService.updatePushRegistration(userId, sessionId, fid, null);
                  return "REGISTERED";
                } catch (BusinessException exception) {
                  if (exception.getErrorCode() != AuthErrorCode.INVALID_ACCESS_TOKEN) {
                    throw exception;
                  }
                  return "REJECTED";
                }
              });
      Future<?> logout =
          executor.submit(
              () -> {
                start.await();
                facade.logout(userId, sessionId);
                return null;
              });

      // when
      start.countDown();
      String result = registration.get(20, TimeUnit.SECONDS);
      logout.get(20, TimeUnit.SECONDS);

      // then
      assertThat(result).isIn("REGISTERED", "REJECTED");
      assertThat(loginSessionRepository.findById(sessionId)).isEmpty();
      assertThat(loginSessionRepository.findByPushFid(fid)).isEmpty();
      assertThat(sessionService.findActiveRegistrations(userId)).isEmpty();
    } finally {
      executor.shutdownNow();
    }
  }
}
