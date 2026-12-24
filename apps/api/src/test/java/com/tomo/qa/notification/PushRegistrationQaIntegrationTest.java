package com.tomo.qa.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomo.common.auth.session.PushRegistrationAccessService.Registration;
import com.tomo.integration.messaging.FcmClient.Target;
import com.tomo.user.client.GoogleSocialProviderClient;
import com.tomo.user.entity.LoginSession;
import com.tomo.user.repository.LoginSessionRepository;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;

class PushRegistrationQaIntegrationTest extends NotificationQaSupport {
  @MockitoSpyBean private LoginSessionRepository registrationRepository;
  @MockitoSpyBean private GoogleSocialProviderClient googleSocialProviderClient;

  @Test
  @DisplayName("BE-35-1: 현재 세션의 등록, 교체, 해제 및 즉시 재등록을 수행한다")
  void be351ChangesRegistration() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount second = createSession(account.userId());
    String secondVersion = registrationVersion(second, testFid('c'), null);

    // when
    String initial = registrationVersion(account, testFid('a'), null);
    assertRegistration(account, testFid('a'), initial);
    String replaced = registrationVersion(account, testFid('b'), initial);
    assertRegistration(account, testFid('b'), replaced);
    String released = registrationVersion(account, null, replaced);
    assertRegistration(account, null, released);
    String renewed = registrationVersion(account, testFid('a'), released);

    // then
    assertThat(OffsetDateTime.parse(replaced)).isAfter(OffsetDateTime.parse(initial));
    assertThat(OffsetDateTime.parse(released)).isAfter(OffsetDateTime.parse(replaced));
    assertThat(OffsetDateTime.parse(renewed)).isAfter(OffsetDateTime.parse(released));
    assertRegistration(account, testFid('a'), renewed);
    assertRegistration(second, testFid('c'), secondVersion);
  }

  @Test
  @DisplayName("BE-35-2: 등록 변경 이력이 없는 세션의 반복 해제는 null 버전을 유지한다")
  void be352AllowsUnregisteredRelease() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount second = createSession(account.userId());
    String secondVersion = registrationVersion(second, testFid('b'), null);
    assertRegistration(account, null, null);

    // when
    String firstRelease = registrationVersion(account, null, null);
    String secondRelease = registrationVersion(account, null, null);

    // then
    assertThat(firstRelease).isNull();
    assertThat(secondRelease).isNull();
    assertRegistration(account, null, null);
    assertRegistration(second, testFid('b'), secondVersion);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "{}",
        "null",
        "[]",
        "\"value\"",
        "{\"fid\":null}",
        "{\"expectedVersion\":null}",
        "{\"fid\":1,\"expectedVersion\":null}",
        "{\"fid\":true,\"expectedVersion\":null}",
        "{\"fid\":{},\"expectedVersion\":null}",
        "{\"fid\":[],\"expectedVersion\":null}",
        "{\"fid\":\"aaaaaaaaaaaaaaaaaaaaa\",\"expectedVersion\":null}",
        "{\"fid\":\"aaaaaaaaaaaaaaaaaaaaaaa\",\"expectedVersion\":null}",
        "{\"fid\":\"\",\"expectedVersion\":null}",
        "{\"fid\":\" \",\"expectedVersion\":null}",
        "{\"fid\":\"aaaaaaaaaaaaaaaaaaaaa!\",\"expectedVersion\":null}",
        "{\"fid\":null,\"expectedVersion\":1}",
        "{\"fid\":null,\"expectedVersion\":true}",
        "{\"fid\":null,\"expectedVersion\":{}}",
        "{\"fid\":null,\"expectedVersion\":[]}",
        "{\"fid\":null,\"expectedVersion\":\"invalid\"}",
        "{\"fid\":null,\"expectedVersion\":\"2026-02-30T00:00:00Z\"}",
        "{\"fid\":null,\"expectedVersion\":\"2026-12-05T10:00:00+09:00\"}",
        "{\"fid\":null,\"expectedVersion\":\"2026-12-05T10:00:00.000000001Z\"}",
        "{\"fid\":null,\"fid\":null,\"expectedVersion\":null}",
        "{\"fid\":null,\"expectedVersion\":null,\"expectedVersion\":null}",
        "{\"fid\":null,\"expectedVersion\":null,\"unknown\":null}",
        "{\"fid\":null,\"expectedVersion\":null,\"userId\":\"test\"}",
        "{\"fid\":null,\"expectedVersion\":null,\"sessionId\":1}",
        "{\"fid\":null,\"expectedVersion\":null}{}",
        "{\"fid\":null,\"expectedVersion\":null"
      })
  @DisplayName("BE-35-3: 잘못된 푸시 등록 요청은 등록 정보 및 버전을 유지한다")
  void be353RejectsMalformedRegistration(String body) throws Exception {
    // given
    TestAccount account = createAccount();
    String version = registrationVersion(account, testFid('a'), null);

    // when
    org.springframework.test.web.servlet.ResultActions result =
        jsonPatch(account, REGISTRATION, body);

    // then
    error(result, 400, "INVALID_REQUEST");
    assertRegistration(account, testFid('a'), version);
  }

  @Test
  @DisplayName("BE-35-3: 허용 문자를 포함하는 22자리 FID와 명시적 null은 정상 처리한다")
  void be353AcceptsValidRegistration() throws Exception {
    // given
    TestAccount account = createAccount();
    String fid = "Aa012345678901234567-_";

    // when
    String version = registrationVersion(account, fid, null);

    // then
    assertRegistration(account, fid, version);
    String released = registrationVersion(account, null, version);
    assertRegistration(account, null, released);
  }

  @Test
  @DisplayName("BE-35-4: 인증 및 세션 검증 실패는 등록 상태를 변경하지 않는다")
  void be354RejectsInvalidSessions() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount other = createAccount();
    String version = registrationVersion(other, testFid('b'), null);
    TestAccount second = createSession(account.userId());
    String secondVersion = registrationVersion(second, testFid('c'), null);
    String ownVersion = registrationVersion(account, testFid('a'), null);
    assertRegistration(account, testFid('a'), ownVersion);
    String body = "{\"fid\":null,\"expectedVersion\":null}";

    // when
    org.springframework.test.web.servlet.ResultActions unauthenticated =
        mockMvc.perform(patch(REGISTRATION).contentType(MediaType.APPLICATION_JSON).content(body));

    // then
    error(unauthenticated, 401, "INVALID_ACCESS_TOKEN");
    error(
        mockMvc.perform(
            patch(REGISTRATION)
                .header(HttpHeaders.AUTHORIZATION, "Bearer invalid")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)),
        401,
        "INVALID_ACCESS_TOKEN");

    String expiredAccessToken =
        accessTokenProvider.issue(
            account.userId(), account.sessionId(), clock.instant().plusSeconds(1));
    clock.set(clock.instant().plusSeconds(2));
    error(
        mockMvc.perform(
            patch(REGISTRATION)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredAccessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)),
        401,
        "INVALID_ACCESS_TOKEN");
    assertRegistration(account, testFid('a'), ownVersion);
    success(request(account, post("/api/v1/auth/logout")));
    error(jsonPatch(account, REGISTRATION, body), 401, "INVALID_ACCESS_TOKEN");
    TestAccount expired = createAccount();
    jdbcTemplate.update(
        "UPDATE login_sessions SET expires_at = ? WHERE login_session_id = ?",
        now(),
        expired.sessionId());
    error(jsonPatch(expired, REGISTRATION, body), 401, "INVALID_ACCESS_TOKEN");
    assertRegistration(other, testFid('b'), version);
    assertRegistration(second, testFid('c'), secondVersion);
  }

  @Test
  @DisplayName("BE-35-5: 미지원 요청 형식은 등록 정보를 변경하지 않는다")
  void be355RejectsUnsupportedMediaType() throws Exception {
    // given
    TestAccount account = createAccount();
    String version = registrationVersion(account, testFid('a'), null);

    // when
    org.springframework.test.web.servlet.ResultActions result =
        request(
            account,
            patch(REGISTRATION)
                .contentType(MediaType.TEXT_PLAIN)
                .content("{\"fid\":null,\"expectedVersion\":null}"));

    // then
    error(result, 415, "INVALID_REQUEST");
    assertRegistration(account, testFid('a'), version);
  }

  @Test
  @DisplayName("BE-35-5: 등록 저장 실패 시 기존 버전과 FID를 유지한다")
  void be355RejectsStorageFailure() throws Exception {
    // given
    TestAccount account = createAccount();
    String version = registrationVersion(account, testFid('a'), null);
    doReturn(0)
        .when(registrationRepository)
        .updatePushRegistration(
            eq(account.sessionId()), eq(testFid('b')), any(LocalDateTime.class));

    // when
    error(register(account, testFid('b'), version), 500, "INTERNAL_SERVER_ERROR");

    // then
    assertRegistration(account, testFid('a'), version);
  }

  @Test
  @DisplayName("BE-35-5: FID 이전 중 새 세션 저장 실패 시 이전 연결도 롤백된다")
  void be355RollsBackRegistrationTransfer() throws Exception {
    // given
    TestAccount old = createAccount();
    TestAccount latest = createSession(old.userId());
    String fid = testFid('a');
    String initial = registrationVersion(old, fid, null);
    doReturn(0)
        .when(registrationRepository)
        .updatePushRegistration(eq(latest.sessionId()), eq(fid), any(LocalDateTime.class));

    // when
    error(register(latest, fid, null), 500, "INTERNAL_SERVER_ERROR");

    // then
    assertRegistration(old, fid, initial);
    assertRegistration(latest, null, null);
  }

  @Test
  @DisplayName("BE-35-6: 이전 버전으로 동일 상태를 재요청해도 현재 버전과 변경 시각을 유지한다")
  void be356ReplaysSameState() throws Exception {
    // given
    TestAccount account = createAccount();
    String registered = registrationVersion(account, testFid('a'), null);
    LocalDateTime registeredAt = session(account).getPushRegistrationUpdatedAt();
    clock.set(clock.instant().plusSeconds(2));

    // when
    String replayed = registrationVersion(account, testFid('a'), null);

    // then
    assertThat(replayed).isEqualTo(registered);
    assertThat(session(account).getPushRegistrationUpdatedAt()).isEqualTo(registeredAt);
    String released = registrationVersion(account, null, registered);
    LocalDateTime releasedAt = session(account).getPushRegistrationUpdatedAt();
    clock.set(clock.instant().plusSeconds(2));
    assertThat(registrationVersion(account, null, registered)).isEqualTo(released);
    assertThat(session(account).getPushRegistrationUpdatedAt()).isEqualTo(releasedAt);
  }

  @Test
  @DisplayName("BE-35-7: 이전 버전의 다른 상태 변경을 거절하고 현재 버전 요청은 허용한다")
  void be357RejectsStaleChanges() throws Exception {
    // given
    TestAccount account = createAccount();
    String initial = registrationVersion(account, testFid('a'), null);
    String current = registrationVersion(account, testFid('b'), initial);

    // when
    org.springframework.test.web.servlet.ResultActions staleRelease =
        register(account, null, initial);
    org.springframework.test.web.servlet.ResultActions staleReplace =
        register(account, testFid('a'), initial);

    // then
    error(staleRelease, 409, "CONCURRENT_REQUEST_CONFLICT");
    error(staleReplace, 409, "CONCURRENT_REQUEST_CONFLICT");
    assertRegistration(account, testFid('b'), current);
    String refreshed = profile(account).path("pushRegistrationVersion").asText();
    String next = registrationVersion(account, null, refreshed);
    assertRegistration(account, null, next);
  }

  @ParameterizedTest
  @ValueSource(longs = {999999000L, 1000000000L, 1000001000L})
  @DisplayName("BE-35-8: 동일 FID 갱신 제한은 정확히 1초 경계를 적용한다")
  void be358ChecksRefreshInterval(long elapsedNanos) throws Exception {
    // given
    TestAccount account = createAccount();
    String initial = registrationVersion(account, testFid('a'), null);
    LocalDateTime initialTime = session(account).getPushRegistrationUpdatedAt();

    // when
    clock.set(clock.instant().plusNanos(elapsedNanos));
    String current = registrationVersion(account, testFid('a'), initial);

    // then
    if (elapsedNanos < 1000000000L) {
      assertThat(current).isEqualTo(initial);
      assertThat(session(account).getPushRegistrationUpdatedAt()).isEqualTo(initialTime);
    } else {
      assertThat(current).isNotEqualTo(initial);
      assertThat(session(account).getPushRegistrationUpdatedAt()).isAfter(initialTime);
    }
    assertRegistration(account, testFid('a'), current);
  }

  @Test
  @DisplayName("BE-35-9: 동일 계정의 최신 세션은 이전 등록을 이전받고 최신 연결을 보호한다")
  void be359ChecksSameAccountRegistration() throws Exception {
    // given
    TestAccount old = createAccount();
    TestAccount latest = createSession(old.userId());
    String oldVersion = registrationVersion(old, testFid('a'), null);

    // when
    String latestVersion = registrationVersion(latest, testFid('a'), null);

    // then
    assertThat(session(old).getPushFid()).isNull();
    String clearedVersion = profile(old).path("pushRegistrationVersion").asText();
    assertThat(clearedVersion).isNotEqualTo(oldVersion);
    error(register(old, testFid('a'), clearedVersion), 409, "RESOURCE_CONFLICT");
    assertRegistration(latest, testFid('a'), latestVersion);
    assertThat(session(old).getPushFid()).isNull();
    updateSettings(latest, "{\"pushEnabled\":true}");
    assertNextPushTargets(latest, latest);
  }

  @Test
  @DisplayName("BE-35-9: 동일 계정의 만료 세션 연결을 유효한 새 세션에 등록한다")
  void be359ReleasesExpiredSession() throws Exception {
    // given
    TestAccount old = createAccount();
    registrationVersion(old, testFid('a'), null);
    LocalDateTime before = session(old).getPushRegistrationUpdatedAt();
    clock.set(clock.instant().plusSeconds(1));
    jdbcTemplate.update(
        "UPDATE login_sessions SET expires_at = ? WHERE login_session_id = ?",
        now(),
        old.sessionId());
    TestAccount latest = createSession(old.userId());

    // when
    String version = registrationVersion(latest, testFid('a'), null);

    // then
    assertRegistration(latest, testFid('a'), version);
    assertThat(session(old).getPushFid()).isNull();
    assertThat(session(old).getPushRegistrationUpdatedAt()).isAfter(before);
    updateSettings(latest, "{\"pushEnabled\":true}");
    assertNextPushTargets(latest, latest);
  }

  @Test
  @DisplayName("BE-35-10: 다른 회원의 유효한 연결과 충돌하는 등록을 거절한다")
  void be3510ProtectsOtherAccountRegistration() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount other = createAccount();
    String existing = registrationVersion(account, testFid('a'), null);

    // when
    org.springframework.test.web.servlet.ResultActions conflict =
        register(other, testFid('a'), null);

    // then
    error(conflict, 409, "RESOURCE_CONFLICT");
    assertRegistration(account, testFid('a'), existing);
    assertRegistration(other, null, null);
    String independent = registrationVersion(other, testFid('b'), null);
    assertRegistration(other, testFid('b'), independent);
    updateSettings(account, "{\"pushEnabled\":true}");
    assertNextPushTargets(account, account);
    success(request(account, post("/api/v1/auth/logout")));
    String recovered = registrationVersion(other, testFid('a'), independent);
    assertRegistration(other, testFid('a'), recovered);
    updateSettings(other, "{\"pushEnabled\":true}");
    assertNextPushTargets(other, other);
  }

  @ParameterizedTest
  @ValueSource(strings = {"initial", "replace", "release"})
  @DisplayName("BE-35-11: 동일 버전에서 다른 상태를 동시에 요청하면 하나의 상태만 반영된다")
  void be3511SerializesDifferentChanges(String scenario) throws Exception {
    // given
    TestAccount account = createAccount();
    String version =
        "initial".equals(scenario) ? null : registrationVersion(account, testFid('a'), null);
    String firstFid = "release".equals(scenario) ? null : testFid('b');
    String secondFid = testFid('c');

    // when
    List<MvcResult> results =
        runConcurrently(
            () -> register(account, firstFid, version).andReturn(),
            () -> register(account, secondFid, version).andReturn());
    MvcResult first = results.getFirst();
    MvcResult second = results.getLast();

    // then
    assertThat(List.of(first.getResponse().getStatus(), second.getResponse().getStatus()))
        .containsExactlyInAnyOrder(200, 409);
    boolean firstWon = first.getResponse().getStatus() == 200;
    MvcResult winner = firstWon ? first : second;
    MvcResult loser = firstWon ? second : first;
    String winningVersion =
        objectMapper
            .readTree(winner.getResponse().getContentAsString())
            .path("data")
            .path("version")
            .asText();
    assertThat(
            objectMapper
                .readTree(loser.getResponse().getContentAsString())
                .path("error")
                .path("code")
                .asText())
        .isEqualTo("CONCURRENT_REQUEST_CONFLICT");
    assertRegistration(account, firstWon ? firstFid : secondFid, winningVersion);
  }

  @Test
  @DisplayName("BE-35-11: 실제 회원 행 잠금 실패 후 현재 버전으로 다시 등록한다")
  void be3511RejectsActualLockConflict() throws Exception {
    // given
    TestAccount account = createAccount();
    String version = registrationVersion(account, testFid('a'), null);

    // when
    assertUserLockConflict(account, () -> register(account, testFid('b'), version));

    // then
    assertRegistration(account, testFid('a'), version);
    String current = profile(account).path("pushRegistrationVersion").asText();
    String next = registrationVersion(account, testFid('b'), current);
    assertRegistration(account, testFid('b'), next);
  }

  @Test
  @DisplayName("BE-35-12: 토큰 재발급 및 로그아웃은 세션의 등록 생명주기를 유지한다")
  void be3512IntegratesAuthLifecycle() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount second = createSession(account.userId());
    String version = registrationVersion(account, testFid('a'), null);
    String secondVersion = registrationVersion(second, testFid('b'), null);

    // when
    JsonNode refreshed =
        success(
                mockMvc.perform(
                    post("/api/v1/auth/refresh")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + account.refreshToken())))
            .path("data");
    TestAccount renewed =
        new TestAccount(
            account.userId(),
            account.sessionId(),
            refreshed.path("accessToken").asText(),
            refreshed.path("refreshToken").asText());

    // then
    assertRegistration(renewed, testFid('a'), version);
    updateSettings(renewed, "{\"pushEnabled\":true}");
    assertNextPushTargets(renewed, renewed, second);
    success(request(renewed, post("/api/v1/auth/logout")));
    assertThat(loginSessionRepository.findById(account.sessionId())).isEmpty();
    assertRegistration(second, testFid('b'), secondVersion);
    assertNextPushTargets(second, second);
  }

  @Test
  @DisplayName("BE-35-12: 만료 세션은 등록 정리 후에도 세션 자체를 유지한다")
  void be3512ClearsExpiredRegistration() throws Exception {
    // given
    TestAccount account = createAccount();
    registrationVersion(account, testFid('a'), null);
    TestAccount second = createSession(account.userId());
    registrationVersion(second, testFid('b'), null);
    updateSettings(second, "{\"pushEnabled\":true}");
    jdbcTemplate.update(
        "UPDATE login_sessions SET expires_at = ? WHERE login_session_id = ?",
        now(),
        account.sessionId());

    // when
    assertNextPushTargets(second, second);
    scheduler().cleanExpiredNotifications();

    // then
    assertThat(session(account).getPushFid()).isNull();
    assertThat(loginSessionRepository.findById(account.sessionId())).isPresent();
    error(request(account, get(PROFILE)), 401, "INVALID_ACCESS_TOKEN");
  }

  @Test
  @DisplayName("BE-35-12: 탈퇴 시 회원의 등록과 알림 및 알림 설정을 정리한다")
  void be3512ClearsWithdrawalData() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount second = createSession(account.userId());
    TestAccount other = createAccount();
    registrationVersion(account, testFid('a'), null);
    registrationVersion(second, testFid('b'), null);
    String foreignVersion = registrationVersion(other, testFid('c'), null);
    seedSystem(account, now(), now().plusDays(1));
    updateSettings(account, "{\"pushEnabled\":true}");
    updateSettings(other, "{\"pushEnabled\":true}");
    createTodo(account, now().plusSeconds(10));

    doNothing()
        .when(googleSocialProviderClient)
        .verifyAndDisconnect("qa-withdrawal", "A".repeat(43), "qa-" + account.userId(), null);

    // when
    success(
        request(
            account,
            post("/api/v1/users/me/withdrawal")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    objectMapper.writeValueAsString(
                        Map.of(
                            "authorizationCode",
                            "qa-withdrawal",
                            "codeVerifier",
                            "A".repeat(43))))));

    // then
    verify(googleSocialProviderClient)
        .verifyAndDisconnect("qa-withdrawal", "A".repeat(43), "qa-" + account.userId(), null);
    assertThat(loginSessionRepository.findById(account.sessionId())).isEmpty();
    assertThat(loginSessionRepository.findById(second.sessionId())).isEmpty();
    assertThat(notificationCount(account)).isZero();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification_settings WHERE users_id = ?",
                Integer.class,
                account.userId()))
        .isZero();
    assertRegistration(other, testFid('c'), foreignVersion);
    assertNextPushTargets(other, other);
    assertThat(notificationCount(account)).isZero();
  }

  @Test
  @DisplayName("BE-35-13: 푸시 수신 OFF는 설치 등록과 DB 알림을 유지하며 과거 발송을 소급하지 않는다")
  void be3513SeparatesSettingsFromRegistration() throws Exception {
    // given
    TestAccount account = createAccount();
    String version = registrationVersion(account, testFid('a'), null);
    TestAccount second = createSession(account.userId());
    String secondVersion = registrationVersion(second, testFid('b'), null);
    assertThat(profile(account).path("pushEnabled").asBoolean()).isFalse();
    assertThat(profile(second).path("pushEnabled").asBoolean()).isFalse();
    LocalDateTime original = now().plusSeconds(10);
    createTodo(account, original);

    // when
    clock.set(original.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();

    // then
    assertThat(notificationCount(account)).isEqualTo(1);
    verify(fcmClient, never()).sendEach(anyList(), anyLong());
    assertRegistration(account, testFid('a'), version);
    clock.set(clock.instant().plusSeconds(1));
    updateSettings(account, "{\"pushEnabled\":true}");
    scheduler().processReminders();
    verify(fcmClient, never()).sendEach(anyList(), anyLong());
    assertNextPushTargets(account, account, second);
    assertThat(notificationCount(account)).isEqualTo(2);
    assertThat(profile(second).path("pushEnabled").asBoolean()).isTrue();
    updateSettings(second, "{\"pushEnabled\":false}");
    clearInvocations(fcmClient);
    LocalDateTime future = now().plusSeconds(10);
    createTodo(account, future);
    clock.set(future.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();
    verify(fcmClient, never()).sendEach(anyList(), anyLong());
    assertThat(notificationCount(account)).isEqualTo(3);
    assertThat(profile(account).path("pushEnabled").asBoolean()).isFalse();
    assertRegistration(account, testFid('a'), version);
    assertRegistration(second, testFid('b'), secondVersion);
  }

  private void assertNextPushTargets(TestAccount owner, TestAccount... targets) {
    LocalDateTime reminderAt = now().plusSeconds(10);
    createTodo(owner, reminderAt);
    clearInvocations(fcmClient);
    clock.set(reminderAt.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();
    ArgumentCaptor<List<Target>> captor = ArgumentCaptor.captor();
    verify(fcmClient).sendEach(captor.capture(), anyLong());
    Tuple[] expected =
        Arrays.stream(targets)
            .map(this::session)
            .map(
                stored ->
                    tuple(
                        stored.getPushFid(),
                        Long.toString(stored.getId()),
                        Registration.formatVersion(stored.getPushRegistrationUpdatedAt())))
            .toArray(Tuple[]::new);
    assertThat(captor.getValue())
        .extracting(
            Target::fid,
            target -> target.data().get("sessionId"),
            target -> target.data().get("revision"))
        .containsExactlyInAnyOrder(expected);
  }

  private void assertRegistration(TestAccount account, String fid, String version)
      throws Exception {
    LoginSession stored = session(account);
    assertThat(stored.getPushFid()).isEqualTo(fid);
    JsonNode profileVersion = profile(account).path("pushRegistrationVersion");
    if (version == null) {
      assertThat(profileVersion.isNull()).isTrue();
      assertThat(stored.getPushRegistrationUpdatedAt()).isNull();
    } else {
      assertThat(profileVersion.asText()).isEqualTo(version);
      assertThat(version).endsWith("Z");
      assertThat(stored.getPushRegistrationUpdatedAt())
          .isEqualTo(OffsetDateTime.parse(version).toLocalDateTime());
    }
  }
}
