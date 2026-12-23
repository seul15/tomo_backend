package com.tomo.qa.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.tomo.category.service.CategoryWithdrawalService;
import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.focus.service.FocusSessionOutboxClaimService;
import com.tomo.focus.service.FocusSessionOutboxDeliveryService;
import com.tomo.focus.service.FocusSessionOutboxRetryService;
import com.tomo.focus.service.FocusSessionOutboxScheduler;
import com.tomo.focus.service.FocusWithdrawalService;
import com.tomo.integration.redis.FocusSessionRedisClient;
import com.tomo.notification.entity.Notification;
import com.tomo.notification.entity.NotificationType;
import com.tomo.notification.repository.NotificationRepository;
import com.tomo.notification.service.NotificationWithdrawalService;
import com.tomo.retrospective.entity.FocusDistractionCode;
import com.tomo.retrospective.entity.FocusReflection;
import com.tomo.retrospective.entity.ReflectionDistraction;
import com.tomo.retrospective.repository.FocusReflectionRepository;
import com.tomo.retrospective.repository.ReflectionDistractionRepository;
import com.tomo.retrospective.service.RetrospectiveWithdrawalService;
import com.tomo.todo.entity.Todo;
import com.tomo.todo.entity.TodoPriority;
import com.tomo.todo.repository.TodoRepository;
import com.tomo.todo.service.TodoCommandService;
import com.tomo.todo.service.TodoWithdrawalService;
import com.tomo.todo.service.command.CreateTodoCommand;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.entity.User;
import com.tomo.user.exception.UserErrorCode;
import com.tomo.user.service.LoginSessionService;
import com.tomo.user.service.SocialAccountService;
import com.tomo.user.service.UserCommandService;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.stubbing.Answer;
import org.mockito.stubbing.Stubber;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class UserWithdrawalQaIntegrationTest extends UserQaSupport {

  private static final String WITHDRAWAL = PROFILE + "/withdrawal";

  @MockitoSpyBean private UserCommandService commands;
  @MockitoSpyBean private CategoryWithdrawalService categoryWithdrawal;
  @MockitoSpyBean private LoginSessionService sessions;
  @MockitoSpyBean private RetrospectiveWithdrawalService retrospectives;
  @MockitoSpyBean private FocusWithdrawalService focusWithdrawal;
  @MockitoSpyBean private NotificationWithdrawalService notifications;
  @MockitoSpyBean private TodoWithdrawalService todos;
  @MockitoSpyBean private SocialAccountService socialAccounts;
  @Autowired private FocusReflectionRepository reflections;
  @Autowired private ReflectionDistractionRepository distractions;
  @MockitoSpyBean private FocusSessionRedisClient focusRedis;
  @Autowired private FocusSessionOutboxClaimService claims;
  @Autowired private FocusSessionOutboxDeliveryService delivery;
  @Autowired private FocusSessionOutboxRetryService retry;
  @Autowired private NotificationRepository notificationRepository;
  @Autowired private TodoRepository todoRepository;
  @Autowired private TodoCommandService todoCommandService;

  private ResultActions submit(TestAccount account, String body) throws Exception {
    return request(account, post(WITHDRAWAL).contentType(MediaType.APPLICATION_JSON).content(body));
  }

  private ResultActions withdraw(TestAccount account) throws Exception {
    return submit(account, googleBody("withdraw", PKCE));
  }

  private static String googleBody(String code, String verifier) {
    return JsonNodeFactory.instance
        .objectNode()
        .put("authorizationCode", code)
        .put("codeVerifier", verifier)
        .toString();
  }

  private void assertDeleted(TestAccount account) {
    User row = getUser(account.userId());
    assertThat(row.getAccountStatus().name()).isEqualTo("DELETE");
    assertThat(row.getNickname()).isNull();
    assertThat(row.getProfileImage()).isNull();
    assertThat(row.getProfileImagePublicId()).isNull();
    assertThat(countSessions(account.userId())).isZero();
    assertThat(countAgreements(account.userId())).isZero();
    assertThat(countSettings(account.userId())).isZero();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM social_identities WHERE users_id = ?",
                Integer.class,
                account.userId()))
        .isZero();
  }

  private void assertRetained(TestAccount account) throws Exception {
    assertThat(getUser(account.userId()).getAccountStatus().name()).isEqualTo("ACTIVE");
    assertThat(countAgreements(account.userId())).isEqualTo(REQUIRED_AGREEMENTS);
    assertThat(countSessions(account.userId())).isOne();
    getProfile(account);
  }

  private ResultActions focus(TestAccount account) throws Exception {
    ResultActions result =
        request(
            account,
            post("/api/v1/focus-sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"focusMinutes\":25,\"breakMinutes\":5,\"repeatCount\":1}"));
    if (result.andReturn().getResponse().getStatus() == 200) {
      trackFocusSession(success(result).at("/data/sessionId").asText(""));
    }
    return result;
  }

  private void processFocusOutbox() {
    new FocusSessionOutboxScheduler(claims, delivery, retry).processOutbox();
  }

  private void processFocusOutboxAfterRace() {
    // 경합으로 생성된 동기화와 삭제 이벤트가 서로 다른 배치에 포함되는 경우까지 처리한다.
    processFocusOutbox();
    processFocusOutbox();
  }

  private long seedSystem(TestAccount account, LocalDateTime createdAt, LocalDateTime expiresAt) {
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

  private Todo createTodo(TestAccount account, LocalDateTime scheduledFor) {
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

  @Test
  @DisplayName("BE-WD-01: 구글 권한을 철회하고 본인 계정만 탈퇴한다")
  void beWd01WithdrawsGoogleAccount() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    TestAccount otherAccount = createAccount();

    // when
    ResultActions response = withdraw(account);

    // then
    emptySuccess(response);
    assertDeleted(account);
    verify(oauth).postFormWithoutResponseBody(anyString(), any());
    assertRetained(otherAccount);
  }

  @Test
  @DisplayName("BE-WD-02: 카카오 연결을 해제하고 회원 정보를 정리한다")
  void beWd02WithdrawsKakaoAccount() throws Exception {
    // given
    TestAccount account = createActiveAccount(SocialProvider.KAKAO);
    stubSocialIdentity("qa-" + account.userId());

    // when
    ResultActions response = submit(account, "{\"authorizationCode\":\"withdraw\"}");

    // then
    emptySuccess(response);
    verify(oauth).postBearer(anyString(), eq("qa-access"));
    assertDeleted(account);
  }

  @DisplayName("BE-WD-03: 인가 코드나 검증값이 잘못되면 탈퇴를 거부한다")
  @ParameterizedTest(name = "BE-WD-03: {0}")
  @MethodSource("badWithdrawalCases")
  void beWd03RejectsInvalidWithdrawal(String scenario, List<String> bodies) throws Exception {
    for (String body : bodies) {
      // given
      TestAccount account = createAccount();

      // when
      ResultActions response = submit(account, body);

      // then
      error(response, 400, INVALID);
      verifyNoInteractions(oauth);
      assertRetained(account);
    }
  }

  private static Stream<Arguments> badWithdrawalCases() {
    return Stream.of(
        Arguments.of(
            "인가 코드 누락 시 외부 인증을 요청하지 않는다",
            List.of("{\"codeVerifier\":\"%s\"}".formatted(PKCE), "{}")),
        Arguments.of("인가 코드 공백 시 외부 인증을 요청하지 않는다", invalidCodes("\" \"")),
        Arguments.of("인가 코드 타입 오류 시 외부 인증을 요청하지 않는다", invalidCodes("1")),
        Arguments.of("인가 코드 빈 값 시 외부 인증을 요청하지 않는다", invalidCodes("null", "\"\"")),
        Arguments.of("구글 인증 검증값 누락 시 탈퇴를 거부한다", List.of("{\"authorizationCode\":\"code\"}")),
        Arguments.of(
            "구글 인증 검증값 타입 오류 시 탈퇴를 거부한다",
            List.of("{\"authorizationCode\":\"code\",\"codeVerifier\":1}")),
        Arguments.of("구글 인증 검증값 42자 입력 시 탈퇴를 거부한다", List.of(googleBody("code", "A".repeat(42)))),
        Arguments.of("구글 인증 검증값 129자 입력 시 탈퇴를 거부한다", List.of(googleBody("code", "A".repeat(129)))),
        Arguments.of("구글 인증 검증값 허용 문자 위반 시 탈퇴를 거부한다", List.of(googleBody("code", "!".repeat(43)))));
  }

  private static List<String> invalidCodes(String... values) {
    return Stream.of(values)
        .flatMap(
            value ->
                Stream.of(
                    "{\"authorizationCode\":%s,\"codeVerifier\":\"%s\"}".formatted(value, PKCE),
                    "{\"authorizationCode\":%s}".formatted(value)))
        .toList();
  }

  @DisplayName("BE-WD-03: 구글 인증 검증값의 길이 경계에서 본인 확인 후 탈퇴할 수 있다")
  @ParameterizedTest(name = "BE-WD-03: {0}")
  @MethodSource("validVerifierCases")
  void beWd03AcceptsValidVerifier(String scenario, int length) throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());

    // when
    ResultActions response = submit(account, googleBody("code", "A".repeat(length)));

    // then
    emptySuccess(response);
    verify(oauth).postForm(anyString(), any());
    assertDeleted(account);
  }

  private static Stream<Arguments> validVerifierCases() {
    return Stream.of(
        Arguments.of("구글 검증값 43자는 본인 확인 후 탈퇴할 수 있다", 43),
        Arguments.of("구글 검증값 128자는 본인 확인 후 탈퇴할 수 있다", 128));
  }

  @Test
  @DisplayName("BE-WD-03: 카카오 탈퇴에 구글 검증값을 보내면 거부한다")
  void beWd03UnexpectedVerifier() throws Exception {
    // given
    TestAccount account = createActiveAccount(SocialProvider.KAKAO);
    stubSocialIdentity("qa-" + account.userId());

    // when
    ResultActions response = withdraw(account);

    // then
    error(response, 400, INVALID);
    verifyNoInteractions(oauth);
    assertRetained(account);
  }

  @Test
  @DisplayName("BE-WD-04: 세션이 만료되면 외부 연결을 해제하지 않는다")
  void beWd04ExpiredSession() throws Exception {
    // given
    TestAccount account = createAccount();
    jdbcTemplate.update(
        "UPDATE login_sessions SET expires_at = ? WHERE login_session_id = ?",
        now(),
        account.sessionId());

    // when
    ResultActions response = withdraw(account);

    // then
    error(response, 401, INVALID_ACCESS);
    verifyNoInteractions(oauth);
    assertThat(countAgreements(account.userId())).isEqualTo(REQUIRED_AGREEMENTS);
  }

  @Test
  @DisplayName("BE-WD-05: 다른 소셜 계정으로 확인하면 양쪽 계정을 유지한다")
  void beWd05WrongSubject() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount otherAccount = createAccount();
    stubSocialIdentity("qa-" + otherAccount.userId());

    // when
    ResultActions response = withdraw(account);

    // then
    error(response, 403, "ACCOUNT_DELETION_FORBIDDEN");
    verify(oauth, never()).postFormWithoutResponseBody(anyString(), any());
    assertRetained(account);
    assertRetained(otherAccount);
  }

  @Test
  @DisplayName("BE-WD-05: 인가 코드 교환이 거부되면 계정을 유지한다")
  void beWd05FailedExchange() throws Exception {
    // given
    TestAccount account = createAccount();
    when(oauth.postForm(anyString(), any()))
        .thenThrow(new BusinessException(AuthErrorCode.OAUTH_AUTHENTICATION_FAILED));

    // when
    ResultActions response = withdraw(account);

    // then
    error(response, 403, "ACCOUNT_DELETION_FORBIDDEN");
    assertRetained(account);
  }

  @Test
  @DisplayName("BE-WD-06: 일반 텍스트로 보낸 탈퇴 요청은 415로 거부한다")
  void beWd06TextBody() throws Exception {
    // given
    TestAccount account = createAccount();

    // when
    ResultActions response =
        request(account, post(WITHDRAWAL).contentType(MediaType.TEXT_PLAIN).content("{}"));

    // then
    error(response, 415, INVALID);
    verifyNoInteractions(oauth);
    assertRetained(account);
  }

  @Test
  @DisplayName("BE-WD-07: 첫 탈퇴 처리 중에 들어온 두 번째 요청은 충돌로 거부한다")
  void beWd07RejectsConcurrentWithdrawal() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    doAnswer(
            invocation -> {
              entered.countDown();
              await(release);
              return null;
            })
        .when(oauth)
        .postFormWithoutResponseBody(anyString(), any());

    // when
    ResultActions conflict;
    ResultActions completed;
    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      Future<ResultActions> first = executor.submit(() -> withdraw(account));
      try {
        await(entered);
        conflict = withdraw(account);
      } finally {
        release.countDown();
      }
      completed = first.get(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    // then
    error(conflict, 409, "CONCURRENT_REQUEST_CONFLICT");
    emptySuccess(completed);
    assertDeleted(account);
  }

  @Test
  @DisplayName("BE-WD-08: 탈퇴한 회원은 인증 단계와 도메인 단계의 오류가 다르다")
  void beWd08AlreadyDeleted() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    emptySuccess(withdraw(account));
    assertDeleted(account);

    // when
    ResultActions response = withdraw(account);

    // then
    error(response, 401, INVALID_ACCESS);
    assertThatThrownBy(() -> commands.getWithdrawalIdentity(account.userId()))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(UserErrorCode.ACCOUNT_ALREADY_WITHDRAWN));
  }

  @Test
  @DisplayName("BE-WD-09: 탈퇴하면 본인 할 일과 알림만 삭제하고 다른 회원 기록은 보존한다")
  void beWd09DeletesOnlyWithdrawnUserData() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    TestAccount otherAccount = createAccount();
    Todo mine = createTodo(account, null);
    Todo controlTodo = createTodo(otherAccount, null);
    long notice = seedSystem(account, now(), now().plusDays(1));
    long control = seedSystem(otherAccount, now(), now().plusDays(1));

    // when
    ResultActions response = withdraw(account);

    // then
    emptySuccess(response);
    assertDeleted(account);
    assertThat(todoRepository.existsById(mine.getId())).isFalse();
    assertThat(todoRepository.existsById(controlTodo.getId())).isTrue();
    assertThat(notificationRepository.existsById(notice)).isFalse();
    assertThat(notificationRepository.existsById(control)).isTrue();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM category WHERE users_id = ?",
                Integer.class,
                account.userId()))
        .isZero();
    assertRetained(otherAccount);
  }

  @Test
  @DisplayName("BE-WD-10: 탈퇴하면 모든 기기에서 조회와 재발급이 차단된다")
  void beWd10AllDevices() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    TestAccount otherDevice = createSession(account.userId());
    TestAccount otherAccount = createAccount();
    String control = redis.opsForValue().get(redisKey(otherAccount));
    assertThat(control).isNotBlank();

    // when
    ResultActions response = withdraw(account);

    // then
    emptySuccess(response);
    assertDeleted(account);
    assertTokensBlocked(account);
    assertTokensBlocked(otherDevice);
    assertRetained(otherAccount);
    assertRefreshRevoked(account);
    assertRefreshRevoked(otherDevice);
    assertThat(redis.opsForValue().get(redisKey(otherAccount))).isEqualTo(control);
    success(refresh(otherAccount.refreshToken()));
  }

  @Test
  @DisplayName("BE-WD-11: 구글 권한 철회가 실패하면 탈퇴를 중단한다")
  void beWd11GoogleFailure() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    doThrow(new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR))
        .when(oauth)
        .postFormWithoutResponseBody(anyString(), any());

    // when
    ResultActions response = withdraw(account);

    // then
    error(response, 500, INTERNAL);
    assertRetained(account);
    verifyNoInteractions(images);
  }

  @Test
  @DisplayName("BE-WD-11: 카카오 연결 해제가 실패하면 탈퇴를 중단한다")
  void beWd11KakaoFailure() throws Exception {
    // given
    TestAccount account = createActiveAccount(SocialProvider.KAKAO);
    stubSocialIdentity("qa-" + account.userId());
    when(oauth.postBearer(anyString(), anyString()))
        .thenThrow(new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR));

    // when
    ResultActions response = submit(account, "{\"authorizationCode\":\"withdraw\"}");

    // then
    error(response, 500, INTERNAL);
    assertRetained(account);
    verifyNoInteractions(images);
  }

  @Test
  @DisplayName("BE-WD-13: Redis에 토큰이 남아도 탈퇴한 회원의 재발급은 차단된다")
  void beWd13RejectsRemainingRefreshAfterWithdrawal() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    TestAccount secondDevice = createSession(account.userId());
    doThrow(new IllegalStateException("QA Redis"))
        .when(refreshTokens)
        .revokeBeforeSessionDeletion(eq(account.sessionId()), any());
    String before = redis.opsForValue().get(redisKey(account));
    assertThat(before).isNotBlank();

    // when
    ResultActions response = withdraw(account);

    // then
    emptySuccess(response);
    assertDeleted(account);
    assertThat(redis.opsForValue().get(redisKey(account))).isEqualTo(before);
    assertTokensBlocked(account);
    assertTokensBlocked(secondDevice);
    assertRefreshRevoked(secondDevice);
  }

  @Test
  @DisplayName("BE-WD-13: 집중 기록 정리에 실패하면 재시도 후 Redis에서도 삭제된다")
  void beWd13RetryFocus() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    String id = success(focus(account)).at("/data/sessionId").asText();
    processFocusOutbox();
    String key = focusKey(id);
    assertThat(redis.hasKey(key)).isTrue();
    doThrow(new IllegalStateException("QA"))
        .doCallRealMethod()
        .when(focusRedis)
        .deleteSession(eq(id), anyString());

    // when
    ResultActions response = withdraw(account);
    processFocusOutbox();
    boolean pendingCleanup = Boolean.TRUE.equals(redis.hasKey(key));
    clock.set(clock.instant().plusSeconds(600));
    processFocusOutbox();

    // then
    emptySuccess(response);
    assertDeleted(account);
    assertThat(pendingCleanup).isTrue();
    assertFocusCleanup(id);
  }

  @Test
  @DisplayName("BE-WD-14: 다른 회원이 사용하는 프로필 이미지는 삭제하지 않는다")
  void beWd14SharedImage() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    TestAccount otherAccount = createAccount();
    jdbcTemplate.update(
        "UPDATE users SET profile_image_public_id = ?, profile_image = ? WHERE users_id = ?",
        "qa-old",
        "https://example.com/old.png",
        account.userId());
    jdbcTemplate.update(
        "UPDATE users SET profile_image_public_id = ?, profile_image = ? WHERE users_id = ?",
        "qa-old",
        "https://example.com/old.png",
        otherAccount.userId());

    // when
    ResultActions response = withdraw(account);

    // then
    emptySuccess(response);
    assertDeleted(account);
    verify(images, never()).delete("qa-old");
    assertRetained(otherAccount);
  }

  @Test
  @DisplayName("BE-WD-14: 프로필 파일 삭제가 실패해도 탈퇴 결과를 유지한다")
  void beWd14FailedImageCleanup() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    jdbcTemplate.update(
        "UPDATE users SET profile_image_public_id = ?, profile_image = ? WHERE users_id = ?",
        "qa-old",
        "https://example.com/old.png",
        account.userId());
    doThrow(new IOException("QA")).when(images).delete("qa-old");

    // when
    ResultActions response = withdraw(account);

    // then
    emptySuccess(response);
    assertDeleted(account);
    verify(images).delete("qa-old");
    assertTokensBlocked(account);
  }

  @Test
  @DisplayName("BE-WD-15: 같은 소셜 계정으로 재가입하면 새 회원으로 동의를 다시 받는다")
  void beWd15Rejoin() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    String nickname = getUser(account.userId()).getNickname();
    StudyHistory history = createStudyHistory(account);
    long notice = seedSystem(account, now(), now().plusDays(1));
    assertHistory(history, 1);
    emptySuccess(withdraw(account));
    processFocusOutbox();
    assertDeleted(account);

    // when
    JsonNode responseBody = success(login(SocialProvider.GOOGLE, "again")).path("data");
    String id = trackIdentity(SocialProvider.GOOGLE, "qa-" + account.userId());

    // then
    assertThat(id).isNotEqualTo(account.userId());
    assertPendingUnchanged(id);
    success(signup(responseBody.path("signupToken").asText(), nickname));
    assertThat(countAgreements(id)).isEqualTo(REQUIRED_AGREEMENTS);
    assertThat(getUser(id).getNickname()).isEqualTo(nickname);
    assertHistory(history, 0);
    assertFocusCleanup(history.sessionId());
    assertThat(notificationRepository.existsById(notice)).isFalse();
    assertDefaultSettings(id);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT (SELECT COUNT(*) FROM todos WHERE users_id = ?) + "
                    + "(SELECT COUNT(*) FROM focus_sessions WHERE users_id = ?) + "
                    + "(SELECT COUNT(*) FROM notifications WHERE users_id = ?)",
                Integer.class,
                id,
                id,
                id))
        .isZero();
    assertTokensBlocked(account);
  }

  @Test
  @DisplayName("BE-WD-16: 완료 응답을 놓쳐 다시 요청해도 탈퇴를 반복하지 않는다")
  void beWd16LostResponse() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    withdraw(account);
    assertDeleted(account);

    // when
    ResultActions response = withdraw(account);

    // then
    error(response, 401, INVALID_ACCESS);
    verify(oauth).postFormWithoutResponseBody(anyString(), any());
    assertDeleted(account);
  }

  @Test
  @DisplayName("BE-WD-17: 프로필 수정과 탈퇴가 겹쳐도 회원 데이터가 되살아나지 않는다")
  void beWd17PreventsProfileRestoration() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    TestAccount otherAccount = createAccount();

    // when
    List<ResultActions> results =
        runConcurrently(() -> withdraw(account), () -> edit(account, "{\"nickname\":\"경합확인\"}"));
    processFocusOutbox();

    // then
    assertRaceOutcome(
        results.get(1),
        Map.of(
            401, INVALID_ACCESS,
            403, "PROFILE_UPDATE_FORBIDDEN",
            409, "CONCURRENT_REQUEST_CONFLICT"),
        data -> assertThat(data.isMissingNode()).isTrue());
    assertWithdrawalState(results.get(0), account, otherAccount);
  }

  @Test
  @DisplayName("BE-WD-17: 토큰 재발급과 탈퇴가 겹쳐도 회원 데이터가 되살아나지 않는다")
  void beWd17PreventsSessionRestoration() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    TestAccount otherAccount = createAccount();
    TestAccount ordered = createAccount();
    clock.set(clock.instant().plusSeconds(1));

    // when
    List<ResultActions> results =
        runConcurrently(() -> withdraw(account), () -> refresh(account.refreshToken()));
    CommitRequests requests =
        aroundWithdrawalCommit(
            ordered,
            () -> refresh(ordered.refreshToken()),
            data -> {
              String rotated = data.path("refreshToken").asText("");
              assertThat(rotated).isNotBlank().isNotEqualTo(ordered.refreshToken());
              ResultActions result = refresh(rotated);
              error(refresh(ordered.refreshToken()), 401, INVALID_REFRESH);
              return result;
            });
    processFocusOutbox();

    // then
    assertWithdrawalState(results.get(0), account, otherAccount);
    assertRaceOutcome(
        results.get(1),
        Map.of(401, INVALID_REFRESH, 403, "TOKEN_REFRESH_FORBIDDEN", 409, "SESSION_STATE_CONFLICT"),
        data -> assertTokensBlocked(rotatedAccount(account, data)));
    assertRefreshRevoked(account);
    assertWithdrawalState(requests.withdrawal(), ordered, otherAccount);
    assertTokensBlocked(rotatedAccount(ordered, requests.beforeData()));
    error(requests.after(), 401, INVALID_REFRESH);
    assertRefreshRevoked(ordered);
  }

  @Test
  @DisplayName("BE-WD-17: 집중 시작과 탈퇴가 겹쳐도 회원 데이터가 되살아나지 않는다")
  void beWd17PreventsFocusRestoration() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    TestAccount otherAccount = createAccount();
    TestAccount ordered = createAccount();

    // when
    List<ResultActions> results = runConcurrently(() -> withdraw(account), () -> focus(account));
    CommitRequests requests =
        aroundWithdrawalCommit(ordered, () -> focus(ordered), data -> focus(ordered));
    processFocusOutboxAfterRace();

    // then
    assertWithdrawalState(results.get(0), account, otherAccount);
    assertRaceOutcome(
        results.get(1),
        Map.of(401, INVALID_ACCESS, 403, "FOCUS_SESSION_CREATE_FORBIDDEN"),
        data -> assertFocusCleanup(data.path("sessionId").asText("")));
    assertWithdrawalState(requests.withdrawal(), ordered, otherAccount);
    assertFocusCleanup(requests.beforeData().path("sessionId").asText(""));
    error(requests.after(), 401, INVALID_ACCESS);
  }

  @Test
  @DisplayName("BE-WD-18: 탈퇴 성공 응답에는 요청 정보만 남고 실패 응답에는 오류가 담긴다")
  void beWd18ResponseContract() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());

    // 인증을 통과한 뒤 회원 상태 조회 시점에 이미 탈퇴한 경우를 재현한다.
    TestAccount conflictAccount = createAccount();
    doThrow(new BusinessException(UserErrorCode.ACCOUNT_ALREADY_WITHDRAWN))
        .when(target(commands))
        .getWithdrawalIdentity(conflictAccount.userId());

    // when
    ResultActions invalid = submit(account, "{}");
    ResultActions conflict = withdraw(conflictAccount);
    ResultActions completed = withdraw(account);
    ResultActions repeated = withdraw(account);

    // then
    error(invalid, 400, INVALID);
    error(conflict, 409, "ACCOUNT_ALREADY_WITHDRAWN");
    emptySuccess(completed);
    error(repeated, 401, INVALID_ACCESS);
  }

  @Test
  @DisplayName("BE-WD-04: 가입 대기 토큰으로는 탈퇴를 요청할 수 없다")
  void beWd04SignupCannotWithdraw() throws Exception {
    // given
    String id = createPendingUser(SocialProvider.GOOGLE);
    String token = signupTokens.issue(id);

    // when
    ResultActions response =
        mockMvc.perform(
            post(WITHDRAWAL)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(googleBody("test", PKCE)));

    // then
    error(response, 401, INVALID_ACCESS);
    assertPendingUnchanged(id);
    verifyNoInteractions(oauth);
  }

  @Test
  @DisplayName("BE-WD-05: 정지된 회원은 도메인에서도 탈퇴가 거부된다")
  void beWd05InactiveDomain() throws Exception {
    // given
    TestAccount account = createAccount();
    jdbcTemplate.update(
        "UPDATE users SET account_status = 'BAN' WHERE users_id = ?", account.userId());

    // when
    Throwable failure = catchThrowable(() -> commands.getWithdrawalIdentity(account.userId()));

    // then
    assertThat(failure)
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(UserErrorCode.ACCOUNT_DELETION_FORBIDDEN));
    verifyNoInteractions(oauth);
  }

  @Test
  @DisplayName("BE-WD-14: 탈퇴해도 기본 프로필 파일은 삭제하지 않는다")
  void beWd14DefaultImage() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());

    // when
    ResultActions response = withdraw(account);

    // then
    emptySuccess(response);
    assertDeleted(account);
    verifyNoInteractions(images);
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        throw new IllegalStateException("동시성 테스트의 대기 시간이 초과되었습니다.");
      }
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("동시성 테스트가 중단되었습니다.", exception);
    }
  }

  @FunctionalInterface
  private interface AfterCommitRequest {
    ResultActions perform(JsonNode beforeData) throws Exception;
  }

  private record CommitRequests(
      JsonNode beforeData, ResultActions after, ResultActions withdrawal) {}

  private CommitRequests aroundWithdrawalCommit(
      TestAccount account, Callable<ResultActions> beforeRequest, AfterCommitRequest afterRequest)
      throws Exception {
    stubSocialIdentity("qa-" + account.userId());
    CountDownLatch beforeCommit = new CountDownLatch(1);
    CountDownLatch allowCommit = new CountDownLatch(1);
    CountDownLatch afterCommit = new CountDownLatch(1);
    CountDownLatch allowCleanup = new CountDownLatch(1);
    doAnswer(
            call -> {
              beforeCommit.countDown();
              await(allowCommit);
              return null;
            })
        .when(oauth)
        .postFormWithoutResponseBody(anyString(), any());
    doAnswer(
            call -> {
              afterCommit.countDown();
              await(allowCleanup);
              return call.callRealMethod();
            })
        .when(refreshTokens)
        .revokeBeforeSessionDeletion(eq(account.sessionId()), any());

    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      Future<ResultActions> withdrawal = executor.submit(() -> withdraw(account));
      try {
        await(beforeCommit);
        JsonNode beforeData = success(beforeRequest.call()).path("data");
        assertThat(afterCommit.getCount()).isOne();
        allowCommit.countDown();
        await(afterCommit);
        ResultActions after = afterRequest.perform(beforeData);
        assertThat(withdrawal.isDone()).isFalse();
        allowCleanup.countDown();
        return new CommitRequests(
            beforeData, after, withdrawal.get(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS));
      } finally {
        allowCommit.countDown();
        allowCleanup.countDown();
      }
    }
  }

  @FunctionalInterface
  private interface SuccessCheck {
    void verify(JsonNode data) throws Exception;
  }

  private void assertRaceOutcome(
      ResultActions competing, Map<Integer, String> errors, SuccessCheck onSuccess)
      throws Exception {
    int status = competing.andReturn().getResponse().getStatus();
    if (status == 200) {
      onSuccess.verify(success(competing).path("data"));
      return;
    }
    assertThat(errors).containsKey(status);
    error(competing, status, errors.get(status));
  }

  private void assertWithdrawalState(
      ResultActions withdrawal, TestAccount account, TestAccount otherAccount) throws Exception {
    emptySuccess(withdrawal);
    assertDeleted(account);
    assertTokensBlocked(account);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM focus_sessions WHERE users_id = ?",
                Integer.class,
                account.userId()))
        .isZero();
    assertRetained(otherAccount);
  }

  @Test
  @DisplayName("BE-WD-04: 만료된 인증 토큰으로는 탈퇴 요청이 거부된다")
  void beWd04ExpiredAccess() throws Exception {
    // given
    TestAccount account = createAccount();
    User before = getUser(account.userId());
    clock.set(clock.instant().plusSeconds(ACCESS_TTL_SECONDS + 1));

    // when
    ResultActions response =
        mockMvc.perform(
            post(WITHDRAWAL)
                .contentType(MediaType.APPLICATION_JSON)
                .content(googleBody("test", PKCE))
                .header("Authorization", "Bearer " + account.accessToken()));

    // then
    error(response, 401, INVALID_ACCESS);
    assertNoProfileChanges(account, before);
    verifyNoInteractions(oauth, images);
  }

  @Test
  @DisplayName("BE-WD-04: 서명이 잘못된 인증 토큰으로는 탈퇴 요청이 거부된다")
  void beWd04InvalidAccess() throws Exception {
    // given
    TestAccount account = createAccount();
    User before = getUser(account.userId());

    String signed = account.accessToken();
    int start = signed.lastIndexOf('.') + 1;
    String invalid =
        signed.substring(0, start)
            + (signed.charAt(start) == 'A' ? "B" : "A")
            + signed.substring(start + 1);

    // when
    ResultActions response =
        mockMvc.perform(
            post(WITHDRAWAL)
                .contentType(MediaType.APPLICATION_JSON)
                .content(googleBody("test", PKCE))
                .header("Authorization", "Bearer " + invalid));

    // then
    error(response, 401, INVALID_ACCESS);
    assertNoProfileChanges(account, before);
    verifyNoInteractions(oauth, images);
  }

  @Test
  @DisplayName("BE-WD-04: 누락된 인증 토큰으로는 탈퇴 요청이 거부된다")
  void beWd04MissingAccess() throws Exception {
    // given
    TestAccount account = createAccount();
    User before = getUser(account.userId());

    // when
    ResultActions response =
        mockMvc.perform(
            post(WITHDRAWAL)
                .contentType(MediaType.APPLICATION_JSON)
                .content(googleBody("test", PKCE)));

    // then
    error(response, 401, INVALID_ACCESS);
    assertNoProfileChanges(account, before);
    verifyNoInteractions(oauth, images);
  }

  private record StudyHistory(
      String sessionId, long roundId, long reflectionId, long deletedTodoId) {}

  private StudyHistory createStudyHistory(TestAccount owner) throws Exception {
    Todo deletedTodo =
        new Todo(
            owner.userId(),
            "삭제 기록",
            "전공",
            TodoPriority.HIGH,
            now().toLocalDate(),
            60,
            null,
            null,
            now());
    ReflectionTestUtils.setField(deletedTodo, "deletedAt", now());
    todoRepository.saveAndFlush(deletedTodo);
    String sessionId = success(focus(owner)).at("/data/sessionId").asText();
    processFocusOutbox();
    Long roundId =
        jdbcTemplate.queryForObject(
            "SELECT MIN(round_id) FROM focus_rounds WHERE session_id = ?", Long.class, sessionId);
    assertThat(roundId).isNotNull();
    FocusReflection reflection =
        reflections.saveAndFlush(new FocusReflection(sessionId, 4, null, "회고", now()));
    distractions.saveAndFlush(
        new ReflectionDistraction(reflection.getId(), FocusDistractionCode.FATIGUE));
    return new StudyHistory(sessionId, roundId, reflection.getId(), deletedTodo.getId());
  }

  private void assertHistory(StudyHistory history, int expected) {
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM focus_sessions WHERE session_id = ?",
                Integer.class,
                history.sessionId()))
        .isEqualTo(expected);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM focus_rounds WHERE round_id = ?",
                Integer.class,
                history.roundId()))
        .isEqualTo(expected);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM focus_intervals WHERE round_id = ?",
                Integer.class,
                history.roundId()))
        .isEqualTo(expected);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM todos WHERE todo_id = ?",
                Integer.class,
                history.deletedTodoId()))
        .isEqualTo(expected);
    assertThat(reflections.existsById(history.reflectionId())).isEqualTo(expected == 1);
    assertThat(distractions.findAllByFocusReflectionId(history.reflectionId())).hasSize(expected);
    assertThat(redis.hasKey(focusKey(history.sessionId()))).isEqualTo(expected == 1);
  }

  @Test
  @DisplayName("BE-WD-09: 탈퇴한 회원의 학습 이력만 지우고 대조군과 약관 원본을 유지한다")
  void beWd09StudyHistory() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    TestAccount control = createAccount();
    StudyHistory mine = createStudyHistory(account);
    StudyHistory preserved = createStudyHistory(control);
    assertHistory(mine, 1);
    assertHistory(preserved, 1);
    List<Long> versions =
        jdbcTemplate.queryForList(
            "SELECT document_versions_id FROM document_versions ORDER BY document_versions_id",
            Long.class);

    // when
    ResultActions response = withdraw(account);
    processFocusOutbox();

    // then
    emptySuccess(response);
    assertHistory(mine, 0);
    assertHistory(preserved, 1);
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT document_versions_id FROM document_versions ORDER BY document_versions_id",
                Long.class))
        .isEqualTo(versions);
    assertRetained(control);
  }

  private enum FailureStep {
    PREPARE,
    SESSIONS,
    FOCUS_IDS,
    REFLECTIONS,
    FOCUS,
    NOTIFICATIONS,
    TODOS,
    CATEGORIES,
    SOCIAL,
    COMPLETE,
    COMMIT
  }

  private static Stream<Arguments> withdrawalFailures() {
    return Stream.of(
        Arguments.of("회원 잠금 및 본인 재검증", FailureStep.PREPARE),
        Arguments.of("로그인 세션 삭제", FailureStep.SESSIONS),
        Arguments.of("집중 세션 목록 조회", FailureStep.FOCUS_IDS),
        Arguments.of("회고와 방해 요소 삭제", FailureStep.REFLECTIONS),
        Arguments.of("집중 기록 삭제", FailureStep.FOCUS),
        Arguments.of("알림과 수신 설정 삭제", FailureStep.NOTIFICATIONS),
        Arguments.of("할 일 삭제", FailureStep.TODOS),
        Arguments.of("카테고리 삭제", FailureStep.CATEGORIES),
        Arguments.of("소셜 연결 삭제", FailureStep.SOCIAL),
        Arguments.of("동의 삭제 및 회원 상태 변경", FailureStep.COMPLETE),
        Arguments.of("최종 커밋", FailureStep.COMMIT));
  }

  @DisplayName("BE-WD-12: 탈퇴 단계별 DB 실패를 복구하고 새 인가 코드로 재시도한다")
  @ParameterizedTest(name = "BE-WD-12: {0} 실패 시 전체 기록을 복원하고 재인증 후 탈퇴한다")
  @MethodSource("withdrawalFailures")
  void beWd12RollsBackWithdrawalAndRetries(String scenario, FailureStep step) throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount control = createAccount();
    String userId = account.userId();
    stubSocialIdentity("qa-" + userId);
    jdbcTemplate.update(
        "UPDATE users SET profile_image_public_id = ?, profile_image = ? WHERE users_id = ?",
        "qa-rollback",
        "https://example.com/rollback.png",
        userId);
    User original = getUser(userId);
    StudyHistory history = createStudyHistory(account);
    long notice = seedSystem(account, now(), now().plusDays(1));
    String hash = redis.opsForValue().get(redisKey(account));
    assertThat(hash).isNotBlank();
    assertHistory(history, 1);
    int categories = countCategories(userId);
    assertThat(categories).isPositive();
    AtomicBoolean injected = failWithdrawalOnce(step, account, history);

    // when
    ResultActions response = withdraw(account);

    // then
    assertThat(injected.get()).isTrue();
    error(response, 500, INTERNAL);
    verify(oauth).postFormWithoutResponseBody(anyString(), any());
    verify(images, never()).delete("qa-rollback");
    assertRetained(account);
    assertNoProfileChanges(account, original);
    assertDefaultSettings(userId);
    assertThat(countCategories(userId)).isEqualTo(categories);
    assertThat(notificationRepository.existsById(notice)).isTrue();
    assertThat(redis.opsForValue().get(redisKey(account))).isEqualTo(hash);
    assertThat(
            socialIdentityRepository
                .findByProviderAndProviderSubject(SocialProvider.GOOGLE, "qa-" + userId)
                .orElseThrow()
                .getUserId())
        .isEqualTo(userId);
    processFocusOutbox();
    assertHistory(history, 1);
    assertRetained(control);
    emptySuccess(submit(account, googleBody("new-code", PKCE)));
    processFocusOutbox();
    assertDeleted(account);
    assertHistory(history, 0);
    assertFocusCleanup(history.sessionId());
    assertThat(notificationRepository.existsById(notice)).isFalse();
    assertThat(countCategories(userId)).isZero();
    assertRefreshRevoked(account);
    verify(images).delete("qa-rollback");
    assertRetained(control);
  }

  private int countCategories(String userId) {
    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM category WHERE users_id = ?", Integer.class, userId));
  }

  private static <T> T target(T service) {
    return AopTestUtils.getUltimateTargetObject(service);
  }

  private static Answer<Object> failAfterStep(FailureStep step, AtomicBoolean injected) {
    return call -> {
      call.callRealMethod();
      injected.set(true);
      throw new IllegalStateException("QA " + step);
    };
  }

  private static Answer<Object> failBeforeCommit(AtomicBoolean injected) {
    return call -> {
      Object result = call.callRealMethod();
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void beforeCommit(boolean readOnly) {
              injected.set(true);
              throw new IllegalStateException("QA");
            }
          });
      return result;
    };
  }

  private AtomicBoolean failWithdrawalOnce(
      FailureStep step, TestAccount account, StudyHistory history) {
    AtomicBoolean injected = new AtomicBoolean();
    String id = account.userId();
    Answer<Object> failure =
        step == FailureStep.COMMIT ? failBeforeCommit(injected) : failAfterStep(step, injected);
    Stubber once = doAnswer(failure).doCallRealMethod();
    switch (step) {
      case PREPARE -> once.when(target(commands)).prepareWithdrawal(eq(id), any());
      case SESSIONS ->
          once.when(target(sessions)).invalidateAllForWithdrawal(id, account.sessionId());
      case FOCUS_IDS -> once.when(target(focusWithdrawal)).findSessionIdsForWithdrawal(id);
      case REFLECTIONS ->
          once.when(target(retrospectives)).deleteBySessionIds(List.of(history.sessionId()));
      case FOCUS -> once.when(target(focusWithdrawal)).deleteAllByUserId(id);
      case NOTIFICATIONS -> once.when(target(notifications)).deleteAllByUserId(id);
      case TODOS -> once.when(target(todos)).deleteAllByUserId(id);
      case CATEGORIES -> once.when(target(categoryWithdrawal)).deleteAllByUserId(id);
      case SOCIAL -> once.when(target(socialAccounts)).removeForWithdrawal(id);
      case COMPLETE, COMMIT -> once.when(target(commands)).completeWithdrawal(id);
    }
    return injected;
  }

  private void assertFocusCleanup(String sessionId) {
    assertThat(sessionId).isNotBlank();
    assertThat(redis.hasKey(focusKey(sessionId))).isFalse();
    assertThat(redis.opsForZSet().score(RECOVERY_DEADLINES, sessionId)).isNull();
    assertThat(redis.opsForZSet().score(DISCONNECT_DEADLINES, sessionId)).isNull();
    assertThat(redis.opsForValue().get(focusVersionKey(sessionId))).isNotBlank();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM focus_session_outbox WHERE session_id = ?",
                Integer.class,
                sessionId))
        .isZero();
  }

  @Test
  @DisplayName("BE-WD-14: DB 탈퇴가 확정된 뒤에만 미참조 이미지 삭제를 요청한다")
  void beWd14AfterCommit() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    jdbcTemplate.update(
        "UPDATE users SET profile_image_public_id = ?, profile_image = ? WHERE users_id = ?",
        "qa-unshared",
        "https://example.com/old.png",
        account.userId());
    doAnswer(
            call -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              assertDeleted(account);
              return null;
            })
        .when(images)
        .delete("qa-unshared");

    // when
    ResultActions response = withdraw(account);

    // then
    emptySuccess(response);
    verify(images).delete("qa-unshared");
  }

  @Test
  @DisplayName("BE-WD-15: 다른 회원도 탈퇴한 회원의 닉네임을 사용할 수 있다")
  void beWd15ReleasedNickname() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    TestAccount control = createAccount();
    String nickname = getUser(account.userId()).getNickname();
    emptySuccess(withdraw(account));

    // when
    ResultActions response =
        edit(control, objectMapper.createObjectNode().put("nickname", nickname).toString());

    // then
    emptySuccess(response);
    assertThat(getUser(control.userId()).getNickname()).isEqualTo(nickname);
    assertDeleted(account);
  }

  @Test
  @DisplayName("BE-WD-16: 탈퇴 응답을 받지 못해 재로그인하면 새 계정 가입으로 진행한다")
  void beWd16NewLogin() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    withdraw(account);
    error(withdraw(account), 401, INVALID_ACCESS);

    // when
    ResultActions response = login(SocialProvider.GOOGLE, "fresh");

    // then
    JsonNode result = success(response).path("data");
    String id = trackIdentity(SocialProvider.GOOGLE, "qa-" + account.userId());
    assertThat(id).isNotEqualTo(account.userId());
    assertThat(signupTokens.verify(result.path("signupToken").asText())).isEqualTo(id);
    assertPendingUnchanged(id);
    assertDeleted(account);
  }

  @Test
  @DisplayName("BE-WD-17: 집중 일시정지와 탈퇴가 겹쳐도 이전 집중 기록은 복구되지 않는다")
  void beWd17PauseDuringWithdrawal() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    TestAccount control = createAccount();
    String sessionId = success(focus(account)).at("/data/sessionId").asText();
    processFocusOutbox();
    clock.set(clock.instant().plusSeconds(60));

    // when
    List<ResultActions> results =
        runConcurrently(
            () -> withdraw(account),
            () ->
                request(
                    account,
                    patch("/api/v1/focus-sessions/{sessionId}/status", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"PAUSE\"}")));
    processFocusOutboxAfterRace();

    // then
    emptySuccess(results.get(0));
    ResultActions pause = results.get(1);
    switch (pause.andReturn().getResponse().getStatus()) {
      case 200 -> success(pause);
      case 401 -> error(pause, 401, INVALID_ACCESS);
      case 403 -> error(pause, 403, "FOCUS_SESSION_STATUS_UPDATE_FORBIDDEN");
      case 404 -> error(pause, 404, "FOCUS_SESSION_NOT_FOUND");
      default -> throw new AssertionError("예상하지 않은 일시정지 결과");
    }
    assertDeleted(account);
    assertFocusCleanup(sessionId);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM focus_sessions WHERE session_id = ?",
                Integer.class,
                sessionId))
        .isZero();
    assertRetained(control);
  }

  @Test
  @DisplayName("BE-WD-04: 로그아웃한 세션으로 탈퇴하면 소셜 연동을 유지한다")
  void beWd04LoggedOut() throws Exception {
    // given
    TestAccount account = createAccount();
    emptySuccess(request(account, post(AUTH + "logout")));

    // when
    ResultActions response = withdraw(account);

    // then
    error(response, 401, INVALID_ACCESS);
    verifyNoInteractions(oauth);
    assertThat(getUser(account.userId()).getAccountStatus().name()).isEqualTo("ACTIVE");
  }

  @Test
  @DisplayName("BE-WD-17: 탈퇴 후 늦게 도착한 집중 동기화 이벤트로 세션이 복원되지 않는다")
  void beWd17RejectsDelayedFocusEvent() throws Exception {
    // given
    TestAccount account = createAccount();
    stubSocialIdentity("qa-" + account.userId());
    String sessionId = success(focus(account)).at("/data/sessionId").asText();
    processFocusOutbox();
    String versionKey = focusVersionKey(sessionId);
    String previous = Objects.requireNonNull(redis.opsForValue().get(versionKey));
    long lastSeen = clock.millis();
    emptySuccess(withdraw(account));
    processFocusOutbox();
    String deleted = Objects.requireNonNull(redis.opsForValue().get(versionKey));
    assertThat(Long.parseLong(deleted)).isGreaterThan(Long.parseLong(previous));

    // when
    boolean applied = focusRedis.syncSession(sessionId, account.userId(), lastSeen, previous);

    // then
    assertThat(applied).isFalse();
    assertThat(redis.opsForValue().get(versionKey)).isEqualTo(deleted);
    assertFocusCleanup(sessionId);
    assertDeleted(account);
  }
}
