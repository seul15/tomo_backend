package com.tomo.qa.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.exception.BusinessException;
import com.tomo.integration.redis.RedisStringClient;
import com.tomo.user.entity.LoginSession;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.service.LoginSessionFacade;
import com.tomo.user.service.LoginSessionService;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.stubbing.Answer;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.ResultActions;

class AuthQaIntegrationTest extends UserQaSupport {

  private static final long LOCK_ORDER_TIMEOUT_SECONDS = 10L;
  private static final long REUSE_GRACE_MILLIS = Duration.ofSeconds(10).toMillis();
  private static final String HISTORY_SUFFIX = ":history";
  private static final String LOGOUT = AUTH + "logout";

  @Autowired private RedissonClient locks;
  @MockitoSpyBean private LoginSessionService sessions;
  @MockitoSpyBean private LoginSessionFacade sessionFacade;
  @MockitoSpyBean private RedisStringClient rotationClient;

  @Test
  @DisplayName("BE-01-1: 재발급하면 세션과 발급 시각을 유지하고 만료를 연장한다")
  void be011ExtendsExistingSession() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount otherDevice = createSession(account.userId());
    LoginSession before = getSession(account);
    LoginSession control = getSession(otherDevice);
    String previousHash = redis.opsForValue().get(redisKey(account));
    String controlHash = redis.opsForValue().get(redisKey(otherDevice));
    Long previousTtl = redis.getExpire(redisKey(account));
    clock.set(clock.instant().plusSeconds(30));

    // when
    JsonNode loginResponse = success(refresh(account.refreshToken())).path("data");

    // then
    assertTokens(loginResponse);
    assertThat(loginResponse.at("/user/role").asText()).isEqualTo("USER");
    assertThat(previousTtl).isNotNull().isPositive();
    assertThat(getSession(account).getExpiresAt()).isAfter(before.getExpiresAt());
    assertThat(redis.opsForValue().get(redisKey(account))).isNotEqualTo(previousHash);
    assertThat(redis.opsForValue().get(redisKey(otherDevice))).isEqualTo(controlHash);
    assertThat(getSession(otherDevice).getExpiresAt()).isEqualTo(control.getExpiresAt());
    assertThat(
            accessTokenProvider.verify(loginResponse.path("accessToken").asText()).loginSessionId())
        .isEqualTo(account.sessionId());
    assertThat(getSession(account).getIssuedAt()).isEqualTo(before.getIssuedAt());
    assertThat(getSession(account).getExpiresAt()).isEqualTo(now().plusDays(7));
    String next = loginResponse.path("refreshToken").asText();
    assertThat(next).isNotEqualTo(account.refreshToken());
    assertThat(redis.opsForValue().get(redisKey(account))).isNotBlank().doesNotContain(next);
    assertThat(redis.getExpire(redisKey(account)))
        .isBetween(REFRESH_TTL_SECONDS - 10, REFRESH_TTL_SECONDS);
    assertThat(countSessions(account.userId())).isEqualTo(2);
    getProfile(otherDevice);
    success(refresh(next));
  }

  @Test
  @DisplayName("BE-01-2: 저장 기간이 끝난 토큰은 새 세션을 만들지 않는다")
  void be012RejectsMissingRefreshToken() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount otherDevice = createSession(account.userId());
    redis.delete(redisKey(account));

    // when
    ResultActions response = refresh(account.refreshToken());

    // then
    error(response, 401, INVALID_REFRESH);
    assertThat(countSessions(account.userId())).isEqualTo(2);
    getProfile(otherDevice);
  }

  private static void assertExpiresIn(JsonNode data, String field, long expectedSeconds) {
    JsonNode value = data.path(field);
    assertThat(value.isIntegralNumber()).as(field).isTrue();
    assertThat(value.canConvertToLong()).as(field).isTrue();
    assertThat(value.longValue()).as(field).isEqualTo(expectedSeconds);
  }

  private void assertTokens(JsonNode loginResponse) {
    assertThat(loginResponse.path("accessToken").asText("")).isNotBlank();
    assertThat(loginResponse.path("refreshToken").asText("")).isNotBlank();
    assertExpiresIn(loginResponse, "accessTokenExpiresIn", ACCESS_TTL_SECONDS);
    assertExpiresIn(loginResponse, "refreshTokenExpiresIn", REFRESH_TTL_SECONDS);
    assertThat(loginResponse.hasNonNull("signupToken")).isFalse();
  }

  @Test
  @DisplayName("BE-02-1: 구글 신규 회원은 재로그인해도 가입 대기 계정 하나만 유지한다")
  void be021ReusesPendingGoogleAccount() throws Exception {
    // given
    String subject = UUID.randomUUID().toString();
    stubSocialIdentity(subject);

    // when
    JsonNode loginResponse = success(login(SocialProvider.GOOGLE, "first")).path("data");
    String id = trackIdentity(SocialProvider.GOOGLE, subject);

    // then
    assertPendingLogin(loginResponse, id);
    JsonNode repeated = success(login(SocialProvider.GOOGLE, "second")).path("data");
    assertPendingLogin(repeated, id);
    assertThat(trackIdentity(SocialProvider.GOOGLE, subject)).isEqualTo(id);
    assertPendingUnchanged(id);
  }

  @Test
  @DisplayName("BE-02-1: 구글 기존 회원은 로그인 토큰과 본인 프로필을 받는다")
  void be021LogsInActiveGoogleUser() throws Exception {
    // given
    TestAccount account = createActiveAccount(SocialProvider.GOOGLE);
    stubSocialIdentity("qa-" + account.userId());

    // when
    JsonNode loginResponse = success(login(SocialProvider.GOOGLE, "active")).path("data");

    // then
    assertActiveLogin(loginResponse, account);
    assertThat(countSessions(account.userId())).isEqualTo(2);
  }

  @Test
  @DisplayName("BE-02-2: 구글 인가 코드 재사용이 거부되면 세션을 추가하지 않는다")
  void be022RejectsReusedGoogleCode() throws Exception {
    // given
    TestAccount account = createActiveAccount(SocialProvider.GOOGLE);
    stubSocialIdentity("qa-" + account.userId());
    success(login(SocialProvider.GOOGLE, "once"));
    when(oauth.postForm(anyString(), any()))
        .thenThrow(new BusinessException(AuthErrorCode.OAUTH_AUTHENTICATION_FAILED));

    // when
    ResultActions response = login(SocialProvider.GOOGLE, "once");

    // then
    error(response, 401, "OAUTH_AUTHENTICATION_FAILED");
    assertThat(countSessions(account.userId())).isEqualTo(2);
  }

  @Test
  @DisplayName("BE-02-2: 구글 인가 코드가 비어 있으면 외부 인증 전에 거부한다")
  void be022RejectsBlankGoogleCode() throws Exception {
    // when
    ResultActions response = login(SocialProvider.GOOGLE, " ");

    // then
    error(response, 400, INVALID);
    verifyNoInteractions(oauth);
  }

  @Test
  @DisplayName("BE-03-1: 카카오 신규 회원은 재로그인해도 가입 대기 계정 하나만 유지한다")
  void be031ReusesPendingKakaoAccount() throws Exception {
    // given
    String subject = UUID.randomUUID().toString();
    stubSocialIdentity(subject);

    // when
    JsonNode loginResponse = success(login(SocialProvider.KAKAO, "first")).path("data");
    String id = trackIdentity(SocialProvider.KAKAO, subject);

    // then
    assertPendingLogin(loginResponse, id);
    JsonNode repeated = success(login(SocialProvider.KAKAO, "second")).path("data");
    assertPendingLogin(repeated, id);
    assertThat(trackIdentity(SocialProvider.KAKAO, subject)).isEqualTo(id);
    assertPendingUnchanged(id);
  }

  @Test
  @DisplayName("BE-03-1: 카카오 기존 회원은 로그인 토큰과 본인 프로필을 받는다")
  void be031LogsInActiveKakaoUser() throws Exception {
    // given
    TestAccount account = createActiveAccount(SocialProvider.KAKAO);
    stubSocialIdentity("qa-" + account.userId());

    // when
    JsonNode loginResponse = success(login(SocialProvider.KAKAO, "active")).path("data");

    // then
    assertActiveLogin(loginResponse, account);
    assertThat(countSessions(account.userId())).isEqualTo(2);
  }

  @Test
  @DisplayName("BE-03-2: 카카오 인가 코드 재사용이 거부되면 세션을 추가하지 않는다")
  void be032RejectsReusedKakaoCode() throws Exception {
    // given
    TestAccount account = createActiveAccount(SocialProvider.KAKAO);
    stubSocialIdentity("qa-" + account.userId());
    success(login(SocialProvider.KAKAO, "once"));
    when(oauth.postForm(anyString(), any()))
        .thenThrow(new BusinessException(AuthErrorCode.OAUTH_AUTHENTICATION_FAILED));

    // when
    ResultActions response = login(SocialProvider.KAKAO, "once");

    // then
    error(response, 401, "OAUTH_AUTHENTICATION_FAILED");
    assertThat(countSessions(account.userId())).isEqualTo(2);
  }

  @Test
  @DisplayName("BE-03-2: 카카오 인가 코드가 비어 있으면 외부 인증 전에 거부한다")
  void be032RejectsBlankKakaoCode() throws Exception {
    // when
    ResultActions response = login(SocialProvider.KAKAO, " ");

    // then
    error(response, 400, INVALID);
    verifyNoInteractions(oauth);
  }

  @Test
  @DisplayName("BE-03-1: 이메일이 같아도 구글과 카카오 계정을 분리한다")
  void be031SeparateProviders() throws Exception {
    // given
    String subject = UUID.randomUUID().toString();
    stubSocialIdentity(subject);

    // when
    success(login(SocialProvider.GOOGLE, "first"));
    String first = trackIdentity(SocialProvider.GOOGLE, subject);
    success(login(SocialProvider.KAKAO, "second"));
    String second = trackIdentity(SocialProvider.KAKAO, subject);

    // then
    assertThat(first).isNotEqualTo(second);
  }

  @Test
  @DisplayName("BE-05-1: 로그아웃하면 다른 기기의 로그인은 유지된다")
  void be051LogoutOneDevice() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount otherDevice = createSession(account.userId());

    // when
    ResultActions response = request(account, post(LOGOUT));

    // then
    emptySuccess(response);
    assertThat(loginSessionRepository.existsById(account.sessionId())).isFalse();
    assertRefreshRevoked(account);
    assertTokensBlocked(account);
    getProfile(otherDevice);
    success(refresh(otherDevice.refreshToken()));
  }

  @Test
  @DisplayName("BE-05-2: 로그아웃한 토큰으로 세션을 복구할 수 없다")
  void be052NoRecovery() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount otherDevice = createSession(account.userId());

    // when
    ResultActions response = request(account, post(LOGOUT));

    // then
    emptySuccess(response);
    assertTokensBlocked(account);
    assertThat(countSessions(account.userId())).isOne();
    getProfile(otherDevice);
  }

  @Test
  @DisplayName("BE-EDGE-13: 동시에 두 번 재발급해도 한 요청만 성공한다")
  void beEdge13ParallelRefresh() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount otherDevice = createSession(account.userId());

    String oldHash = redis.opsForValue().get(redisKey(account));
    String otherHash = redis.opsForValue().get(redisKey(otherDevice));
    clock.set(clock.instant().plusSeconds(30));

    // when
    List<ResultActions> results =
        runConcurrently(
            () -> refresh(account.refreshToken()), () -> refresh(account.refreshToken()));

    // then
    assertThat(results)
        .extracting(r -> r.andReturn().getResponse().getStatus())
        .containsExactlyInAnyOrder(200, 401);
    for (ResultActions result : results) {
      if (result.andReturn().getResponse().getStatus() == 200) {
        JsonNode issued = success(result).path("data");
        assertTokens(issued);
        TestAccount rotated = rotatedAccount(account, issued);
        String currentHash = redis.opsForValue().get(redisKey(account));
        assertThat(currentHash).isNotBlank().isNotEqualTo(oldHash);
        assertThat(redis.opsForValue().get(redisKey(account) + HISTORY_SUFFIX))
            .startsWith(currentHash + ":" + oldHash + ":");
        assertThat(getSession(account).getExpiresAt()).isEqualTo(now().plusDays(7));
        assertThat(redis.opsForValue().get(redisKey(otherDevice))).isEqualTo(otherHash);
        getProfile(rotated);
        success(refresh(rotated.refreshToken()));
      } else {
        error(result, 401, INVALID_REFRESH);
      }
    }
    assertThat(countSessions(account.userId())).isEqualTo(2);
    getProfile(account);
    getProfile(otherDevice);
    success(refresh(otherDevice.refreshToken()));
  }

  @Test
  @DisplayName("BE-EDGE-15: 교체 직후 이전 토큰은 거부하고 새 토큰은 유지한다")
  void beEdge15WithinGrace() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount otherDevice = createSession(account.userId());
    String next = success(refresh(account.refreshToken())).at("/data/refreshToken").asText();

    // when
    ResultActions response = refresh(account.refreshToken());

    // then
    error(response, 401, INVALID_REFRESH);
    success(refresh(next));
    getProfile(otherDevice);
  }

  @Test
  @DisplayName("BE-EDGE-16: 10초가 지난 직전 토큰은 해당 기기 세션만 폐기한다")
  void beEdge16LatePrevious() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount otherDevice = createSession(account.userId());
    success(refresh(account.refreshToken()));
    String history = redisKey(account) + HISTORY_SUFFIX;
    String stored = redis.opsForValue().get(history);
    assertThat(stored).isNotNull();
    String[] fields = stored.split(":");
    assertThat(fields).hasSize(3);
    redis
        .opsForValue()
        .set(
            history,
            fields[0]
                + ":"
                + fields[1]
                + ":"
                + (Long.parseLong(fields[2]) - REUSE_GRACE_MILLIS - 1),
            Duration.ofDays(7));

    // when
    ResultActions response = refresh(account.refreshToken());

    // then
    error(response, 401, INVALID_REFRESH);
    assertThat(loginSessionRepository.existsById(account.sessionId())).isFalse();
    error(request(account, get(PROFILE)), 401, INVALID_ACCESS);
    getProfile(otherDevice);
  }

  @Test
  @DisplayName("BE-EDGE-16: 두 번 전 토큰은 거부하되 현재 세션을 유지한다")
  void beEdge16OlderToken() throws Exception {
    // given
    TestAccount account = createAccount();
    String second = success(refresh(account.refreshToken())).at("/data/refreshToken").asText();
    String third = success(refresh(second)).at("/data/refreshToken").asText();

    // when
    ResultActions response = refresh(account.refreshToken());

    // then
    error(response, 401, INVALID_REFRESH);
    success(refresh(third));
  }

  @Test
  @DisplayName("BE-EDGE-17: 재발급과 로그아웃이 겹쳐도 로그아웃한 세션은 사라진다")
  void beEdge17LogoutRace() throws Exception {
    // given
    TestAccount account = createAccount();
    clock.set(clock.instant().plusSeconds(1));
    TestAccount otherDevice = createSession(account.userId());

    // when
    List<ResultActions> results =
        runConcurrently(
            () -> refresh(account.refreshToken()), () -> request(account, post(LOGOUT)));

    // then
    emptySuccess(results.get(1));
    ResultActions rotation = results.get(0);
    if (rotation.andReturn().getResponse().getStatus() == 200) {
      assertTokensBlocked(rotatedAccount(account, success(rotation).path("data")));
    } else {
      error(rotation, 401, INVALID_REFRESH);
    }
    assertTokensBlocked(account);
    getProfile(otherDevice);
  }

  @Test
  @DisplayName("BE-EDGE-17: Redis 정리에 실패해도 로그아웃한 세션은 차단된다")
  void beEdge17LogoutRedisFailure() throws Exception {
    // given
    TestAccount account = createAccount();
    doThrow(new IllegalStateException("QA Redis"))
        .when(refreshTokens)
        .revokeBeforeSessionDeletion(eq(account.sessionId()), any());

    // when
    ResultActions response = request(account, post(LOGOUT));

    // then
    emptySuccess(response);
    assertTokensBlocked(account);
  }

  @Test
  @DisplayName("BE-EDGE-18: 세션 만료 직전에는 인증과 재발급이 가능하다")
  void beEdge18SessionBeforeExpiry() throws Exception {
    // given
    TestAccount account = createAccount();
    jdbcTemplate.update(
        "UPDATE login_sessions SET expires_at = ? WHERE login_session_id = ?",
        now().plusSeconds(1),
        account.sessionId());

    // when
    ResultActions lookup = request(account, get(PROFILE));
    ResultActions renewal = refresh(account.refreshToken());

    // then
    success(lookup);
    success(renewal);
  }

  @Test
  @DisplayName("BE-EDGE-18: 세션 만료 정각에는 인증과 재발급을 거부한다")
  void beEdge18SessionAtExpiry() throws Exception {
    // given
    TestAccount account = createAccount();
    jdbcTemplate.update(
        "UPDATE login_sessions SET expires_at = ? WHERE login_session_id = ?",
        now().plusSeconds(0),
        account.sessionId());

    // when
    ResultActions lookup = request(account, get(PROFILE));
    ResultActions renewal = refresh(account.refreshToken());

    // then
    error(lookup, 401, INVALID_ACCESS);
    error(renewal, 401, INVALID_REFRESH);
  }

  @Test
  @DisplayName("BE-EDGE-18: 세션 만료 직후에는 인증과 재발급을 거부한다")
  void beEdge18SessionAfterExpiry() throws Exception {
    // given
    TestAccount account = createAccount();
    clock.set(clock.instant().plusSeconds(2));
    jdbcTemplate.update(
        "UPDATE login_sessions SET expires_at = ? WHERE login_session_id = ?",
        now().plusSeconds(-1),
        account.sessionId());

    // when
    ResultActions lookup = request(account, get(PROFILE));
    ResultActions renewal = refresh(account.refreshToken());

    // then
    error(lookup, 401, INVALID_ACCESS);
    error(renewal, 401, INVALID_REFRESH);
  }

  @Test
  @DisplayName("BE-EDGE-18: 유효한 세션이라도 정지된 회원은 재발급이 제한된다")
  void beEdge18InactiveMember() throws Exception {
    // given
    TestAccount account = createAccount();
    jdbcTemplate.update(
        "UPDATE users SET account_status = 'BAN' WHERE users_id = ?", account.userId());

    // when
    ResultActions response = refresh(account.refreshToken());

    // then
    error(response, 403, "TOKEN_REFRESH_FORBIDDEN");
    error(request(account, get(PROFILE)), 401, INVALID_ACCESS);
    assertThat(countSessions(account.userId())).isOne();
  }

  @Test
  @DisplayName("BE-02-2: 구글 검증값이 42자이면 인가 코드를 교환하지 않는다")
  void be022InvalidVerifier() throws Exception {
    // given
    ObjectNode body =
        objectMapper
            .createObjectNode()
            .put("authorizationCode", "qa")
            .put("codeVerifier", "A".repeat(42));

    // when
    ResultActions response =
        mockMvc.perform(
            post(AUTH + "google").contentType(MediaType.APPLICATION_JSON).content(body.toString()));

    // then
    error(response, 400, INVALID);
    verifyNoInteractions(oauth);
  }

  @DisplayName("BE-EDGE-17: 세션 잠금 대기 시간을 초과하면 충돌을 반환한다")
  @ParameterizedTest(name = "BE-EDGE-17: {0} 시 세션 잠금을 얻지 못하면 기존 세션을 유지한다")
  @CsvSource({"재발급,false", "로그아웃,true"})
  void beEdge17LockTimeout(String scenario, boolean logout) throws Exception {
    // given
    TestAccount account = createAccount();
    RLock lock = locks.getLock("auth:login-session:lock:" + account.sessionId());

    // when
    ResultActions response;
    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      lock.lock();
      try {
        Future<ResultActions> result =
            executor.submit(
                () -> logout ? request(account, post(LOGOUT)) : refresh(account.refreshToken()));
        response = result.get(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      } finally {
        lock.unlock();
      }
    }

    // then
    error(response, 409, "SESSION_STATE_CONFLICT");
    success(refresh(account.refreshToken()));
  }

  @Test
  @DisplayName("BE-01-2: 재발급 토큰이 누락되면 세션을 만들지 않는다")
  void be012MissingHeader() throws Exception {
    // given
    TestAccount account = createAccount();

    // when
    ResultActions response = mockMvc.perform(post(AUTH + "refresh"));

    // then
    error(response, 401, INVALID_REFRESH);
    assertOneActiveSession(account);
  }

  @Test
  @DisplayName("BE-01-2: 형식이 잘못된 재발급 토큰은 기존 세션에 영향을 주지 않는다")
  void be012InvalidFormat() throws Exception {
    // given
    TestAccount account = createAccount();

    // when
    ResultActions response = refresh("invalid");

    // then
    error(response, 401, INVALID_REFRESH);
    assertOneActiveSession(account);
  }

  @Test
  @DisplayName("BE-01-2: 폐기된 재발급 토큰은 다시 사용할 수 없다")
  void be012Revoked() throws Exception {
    // given
    TestAccount account = createAccount();
    emptySuccess(request(account, post(LOGOUT)));

    // when
    ResultActions response = refresh(account.refreshToken());

    // then
    error(response, 401, INVALID_REFRESH);
    assertThat(countSessions(account.userId())).isZero();
  }

  @Test
  @DisplayName("BE-EDGE-16: 발급 이력이 없는 토큰을 거부하고 현재 세션은 유지한다")
  void beEdge16UnknownRefresh() throws Exception {
    // given
    TestAccount account = createAccount();
    String unknown = account.sessionId() + "." + "A".repeat(43);

    // when
    ResultActions response = refresh(unknown);

    // then
    error(response, 401, INVALID_REFRESH);
    assertOneActiveSession(account);
    success(refresh(account.refreshToken()));
  }

  @Test
  @DisplayName("BE-02-2: 구글의 만료된 인가 코드로는 로그인할 수 없다")
  void be022ExpiredGoogle() throws Exception {
    // given
    TestAccount account = createActiveAccount(SocialProvider.GOOGLE);
    String before = redis.opsForValue().get(redisKey(account));
    when(oauth.postForm(anyString(), any()))
        .thenThrow(new BusinessException(AuthErrorCode.OAUTH_AUTHENTICATION_FAILED));

    // when
    ResultActions response = login(SocialProvider.GOOGLE, "expired");

    // then
    error(response, 401, "OAUTH_AUTHENTICATION_FAILED");
    assertOneActiveSession(account);
    assertThat(redis.opsForValue().get(redisKey(account))).isEqualTo(before);
  }

  @Test
  @DisplayName("BE-02-2: 구글의 유효하지 않은 인가 코드로는 로그인할 수 없다")
  void be022InvalidGoogle() throws Exception {
    // given
    TestAccount account = createActiveAccount(SocialProvider.GOOGLE);
    String before = redis.opsForValue().get(redisKey(account));
    when(oauth.postForm(anyString(), any()))
        .thenThrow(new BusinessException(AuthErrorCode.OAUTH_AUTHENTICATION_FAILED));

    // when
    ResultActions response = login(SocialProvider.GOOGLE, "invalid");

    // then
    error(response, 401, "OAUTH_AUTHENTICATION_FAILED");
    assertOneActiveSession(account);
    assertThat(redis.opsForValue().get(redisKey(account))).isEqualTo(before);
  }

  @Test
  @DisplayName("BE-02-2: 구글 인가 코드가 누락되면 외부 요청 전에 거부한다")
  void be022NoCodeGoogle() throws Exception {
    // given
    TestAccount account = createAccount();
    List<ObjectNode> requests =
        List.of(
            objectMapper.createObjectNode().put("codeVerifier", PKCE),
            objectMapper.createObjectNode().put("authorizationCode", "qa"),
            objectMapper.createObjectNode());

    for (ObjectNode body : requests) {
      // when
      ResultActions response =
          mockMvc.perform(
              post(AUTH + "google")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body.toString()));

      // then
      error(response, 400, INVALID);
      verifyNoInteractions(oauth);
      assertOneActiveSession(account);
    }
  }

  @Test
  @DisplayName("BE-03-2: 카카오의 만료된 인가 코드로는 로그인할 수 없다")
  void be032ExpiredKakao() throws Exception {
    // given
    TestAccount account = createActiveAccount(SocialProvider.KAKAO);
    String before = redis.opsForValue().get(redisKey(account));
    when(oauth.postForm(anyString(), any()))
        .thenThrow(new BusinessException(AuthErrorCode.OAUTH_AUTHENTICATION_FAILED));

    // when
    ResultActions response = login(SocialProvider.KAKAO, "expired");

    // then
    error(response, 401, "OAUTH_AUTHENTICATION_FAILED");
    assertOneActiveSession(account);
    assertThat(redis.opsForValue().get(redisKey(account))).isEqualTo(before);
  }

  @Test
  @DisplayName("BE-03-2: 카카오의 유효하지 않은 인가 코드로는 로그인할 수 없다")
  void be032InvalidKakao() throws Exception {
    // given
    TestAccount account = createActiveAccount(SocialProvider.KAKAO);
    String before = redis.opsForValue().get(redisKey(account));
    when(oauth.postForm(anyString(), any()))
        .thenThrow(new BusinessException(AuthErrorCode.OAUTH_AUTHENTICATION_FAILED));

    // when
    ResultActions response = login(SocialProvider.KAKAO, "invalid");

    // then
    error(response, 401, "OAUTH_AUTHENTICATION_FAILED");
    assertOneActiveSession(account);
    assertThat(redis.opsForValue().get(redisKey(account))).isEqualTo(before);
  }

  @Test
  @DisplayName("BE-03-2: 카카오 인가 코드가 누락되면 외부 요청 전에 거부한다")
  void be032NoCodeKakao() throws Exception {
    // given
    TestAccount account = createAccount();

    // when
    ResultActions response =
        mockMvc.perform(post(AUTH + "kakao").contentType(MediaType.APPLICATION_JSON).content("{}"));

    // then
    error(response, 400, INVALID);
    verifyNoInteractions(oauth);
    assertOneActiveSession(account);
  }

  @Test
  @DisplayName("BE-EDGE-18: 가입 대기 회원의 일반 인증과 재발급을 각각 제한한다")
  void beEdge18PendingRefresh() throws Exception {
    // given
    TestAccount account = createAccount();
    jdbcTemplate.update(
        "UPDATE users SET account_status = 'PENDING' WHERE users_id = ?", account.userId());

    // when
    ResultActions lookup = request(account, get(PROFILE));
    ResultActions renewal = refresh(account.refreshToken());

    // then
    error(lookup, 401, INVALID_ACCESS);
    error(renewal, 403, "TOKEN_REFRESH_FORBIDDEN");
    assertThat(countSessions(account.userId())).isOne();
  }

  private void useRotationTime(TestAccount account, long elapsedMillis) {
    String key = redisKey(account);
    String history = redis.opsForValue().get(key + HISTORY_SUFFIX);
    assertThat(history).isNotNull();
    long changedAt = Long.parseLong(history.split(":")[2]);
    RedisScript<?> script =
        (RedisScript<?>)
            ReflectionTestUtils.getField(RedisStringClient.class, "ROTATE_WITH_HISTORY_SCRIPT");
    assertThat(script).isNotNull();
    doAnswer(
            call -> {
              String expected = call.getArgument(1);
              String next = call.getArgument(2);
              Duration ttl = call.getArgument(3);
              Duration grace = call.getArgument(4);
              boolean active = call.getArgument(5);
              assertThat(grace.toMillis()).isEqualTo(REUSE_GRACE_MILLIS);
              return redis.execute(
                  script,
                  List.of(key, key + HISTORY_SUFFIX),
                  expected,
                  next,
                  Long.toString(ttl.toMillis()),
                  Long.toString(grace.toMillis()),
                  active ? "1" : "0",
                  Long.toString(changedAt + elapsedMillis));
            })
        .when(rotationClient)
        .rotateWithHistory(eq(key), anyString(), anyString(), any(), any(), anyBoolean());
  }

  @Test
  @DisplayName("BE-EDGE-15: 교체 후 9.999초에 직전 토큰을 거부하고 세션을 유지한다")
  void beEdge15At9999Millis() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount otherDevice = createSession(account.userId());
    String next = success(refresh(account.refreshToken())).at("/data/refreshToken").asText();
    useRotationTime(account, 9999L);

    // when
    ResultActions response = refresh(account.refreshToken());

    // then
    error(response, 401, INVALID_REFRESH);
    getProfile(otherDevice);
    getProfile(account);
    success(refresh(next));
    assertThat(countSessions(account.userId())).isEqualTo(2);
  }

  @Test
  @DisplayName("BE-EDGE-15: 교체 후 10.000초에 직전 토큰을 거부하고 세션을 유지한다")
  void beEdge15At10000Millis() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount otherDevice = createSession(account.userId());
    String next = success(refresh(account.refreshToken())).at("/data/refreshToken").asText();
    useRotationTime(account, 10000L);

    // when
    ResultActions response = refresh(account.refreshToken());

    // then
    error(response, 401, INVALID_REFRESH);
    getProfile(otherDevice);
    getProfile(account);
    success(refresh(next));
    assertThat(countSessions(account.userId())).isEqualTo(2);
  }

  @Test
  @DisplayName("BE-EDGE-16: 교체 후 10.001초에 직전 토큰을 거부하고 해당 세션만 폐기한다")
  void beEdge16At10001Millis() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount otherDevice = createSession(account.userId());
    String next = success(refresh(account.refreshToken())).at("/data/refreshToken").asText();
    useRotationTime(account, 10001L);

    // when
    ResultActions response = refresh(account.refreshToken());

    // then
    error(response, 401, INVALID_REFRESH);
    getProfile(otherDevice);
    assertRefreshRevoked(account);
    error(refresh(next), 401, INVALID_REFRESH);
    error(request(account, get(PROFILE)), 401, INVALID_ACCESS);
    assertThat(countSessions(account.userId())).isOne();
  }

  private void assertPendingLogin(JsonNode data, String userId) {
    assertThat(signupTokens.verify(data.path("signupToken").asText())).isEqualTo(userId);
    assertExpiresIn(data, "signupTokenExpiresIn", SIGNUP_TTL_SECONDS);
    assertThat(data.hasNonNull("accessToken")).isFalse();
    assertThat(data.hasNonNull("refreshToken")).isFalse();
    assertThat(data.has("accessTokenExpiresIn")).isFalse();
    assertThat(data.has("refreshTokenExpiresIn")).isFalse();
    assertThat(data.has("user")).isFalse();
  }

  private void assertActiveLogin(JsonNode data, TestAccount account) throws Exception {
    assertTokens(data);
    assertThat(data.at("/user/role").asText()).isEqualTo("USER");
    assertThat(data.at("/user/nickname").asText())
        .isEqualTo(getUser(account.userId()).getNickname());
    assertThat(data.at("/user/profileImageUrl").asText()).isEqualTo(DEFAULT_IMAGE);
    String access = data.path("accessToken").asText();
    String token = data.path("refreshToken").asText();
    long id = assertTokenOwner(account, access, token);
    assertThat(id).isNotEqualTo(account.sessionId());
    TestAccount loggedIn = new TestAccount(account.userId(), id, access, token);
    assertThat(redis.opsForValue().get(redisKey(loggedIn))).isNotBlank();
    assertThat(getProfile(loggedIn).path("nickname").asText())
        .isEqualTo(data.at("/user/nickname").asText());
    success(refresh(token));
  }

  @DisplayName("BE-EDGE-16: 요청 처리 지연 시간에 따라 직전 토큰 재사용 시 세션 폐기를 결정한다")
  @ParameterizedTest(name = "BE-EDGE-16: 요청 처리가 {0}초 지연되면 해당 세션을 {1}한다")
  @CsvSource({"9.999,폐기,9999,true", "10.000,유지,10000,false", "10.001,유지,10001,false"})
  void beEdge16DelayedReuse(String seconds, String outcome, long delay, boolean revoke)
      throws Exception {
    // given
    TestAccount account = createAccount();
    clock.set(clock.instant().plusSeconds(1));
    TestAccount control = createAccount();
    TestAccount rotated =
        rotatedAccount(account, success(refresh(account.refreshToken())).path("data"));
    useRotationTime(account, REUSE_GRACE_MILLIS + 1);
    doAnswer(
            call -> {
              clock.set(clock.instant().plusMillis(delay));
              return call.callRealMethod();
            })
        .doCallRealMethod()
        .when(refreshTokens)
        .extractSessionId(account.refreshToken());

    // when
    ResultActions response = refresh(account.refreshToken());

    // then
    error(response, 401, INVALID_REFRESH);
    if (revoke) {
      assertRefreshRevoked(account);
      assertTokensBlocked(rotated);
      assertThat(countSessions(account.userId())).isZero();
    } else {
      assertOneActiveSession(rotated);
      success(refresh(rotated.refreshToken()));
    }
    getProfile(control);
  }

  @Test
  @DisplayName("BE-EDGE-17: 로그아웃 세션 삭제가 실패하면 DB와 재발급 토큰을 유지한다")
  void beEdge17RollbackLogout() throws Exception {
    // given
    TestAccount account = createAccount();
    String before = redis.opsForValue().get(redisKey(account));
    doAnswer(
            call -> {
              call.callRealMethod();
              throw new IllegalStateException("QA");
            })
        .when(AopTestUtils.<LoginSessionService>getUltimateTargetObject(sessions))
        .invalidateOwnedSession(account.userId(), account.sessionId());

    // when
    ResultActions response = request(account, post(LOGOUT));

    // then
    error(response, 500, INTERNAL);
    assertOneActiveSession(account);
    assertThat(redis.opsForValue().get(redisKey(account))).isEqualTo(before);
    success(refresh(account.refreshToken()));
  }

  @DisplayName("BE-EDGE-17: 세션 잠금 획득 순서에 따라 재발급 결과가 결정된다")
  @ParameterizedTest(name = "BE-EDGE-17: {0}")
  @CsvSource({"재발급이 먼저 잠금을 얻으면 로그아웃 후 새 토큰도 차단된다,true", "로그아웃이 먼저 잠금을 얻으면 대기 중인 재발급이 거부된다,false"})
  void beEdge17OrderedLogout(String scenario, boolean refreshFirst) throws Exception {
    // given
    TestAccount account = createAccount();
    clock.set(clock.instant().plusSeconds(1));
    TestAccount otherDevice = createSession(account.userId());
    TestAccount control = createAccount();
    CountDownLatch firstLocked = new CountDownLatch(1);
    CountDownLatch secondEntered = new CountDownLatch(1);
    arrangeLockOrder(account, refreshFirst, firstLocked, secondEntered);

    // when
    LogoutRace result = runOrderedLogout(account, refreshFirst, firstLocked, secondEntered);

    // then
    emptySuccess(result.logout());
    if (refreshFirst) {
      assertTokensBlocked(rotatedAccount(account, success(result.rotation()).path("data")));
    } else {
      error(result.rotation(), 401, INVALID_REFRESH);
    }
    assertRefreshRevoked(account);
    assertTokensBlocked(account);
    assertOneActiveSession(otherDevice);
    getProfile(control);
  }

  private void arrangeLockOrder(
      TestAccount account,
      boolean refreshFirst,
      CountDownLatch firstLocked,
      CountDownLatch secondEntered) {
    Answer<Object> holdLock =
        call -> {
          firstLocked.countDown();
          assertThat(secondEntered.await(LOCK_ORDER_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
          return call.callRealMethod();
        };
    Answer<Object> notifyFirst =
        call -> {
          secondEntered.countDown();
          return call.callRealMethod();
        };
    if (refreshFirst) {
      doAnswer(holdLock)
          .when(refreshTokens)
          .rotate(eq(account.refreshToken()), eq(account.sessionId()), any(), anyBoolean());
      doAnswer(notifyFirst).when(sessionFacade).logout(account.userId(), account.sessionId());
    } else {
      doAnswer(holdLock)
          .when(AopTestUtils.<LoginSessionService>getUltimateTargetObject(sessions))
          .invalidateOwnedSession(account.userId(), account.sessionId());
      doAnswer(notifyFirst).when(sessionFacade).refresh(account.refreshToken());
    }
  }

  private record LogoutRace(ResultActions rotation, ResultActions logout) {}

  private LogoutRace runOrderedLogout(
      TestAccount account,
      boolean refreshFirst,
      CountDownLatch firstLocked,
      CountDownLatch secondEntered)
      throws Exception {
    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      Future<ResultActions> first =
          executor.submit(
              () ->
                  refreshFirst ? refresh(account.refreshToken()) : request(account, post(LOGOUT)));
      try {
        assertThat(firstLocked.await(LOCK_ORDER_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
        ResultActions second =
            refreshFirst ? request(account, post(LOGOUT)) : refresh(account.refreshToken());
        ResultActions completed = first.get(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        return refreshFirst ? new LogoutRace(completed, second) : new LogoutRace(second, completed);
      } finally {
        secondEntered.countDown();
      }
    }
  }
}
