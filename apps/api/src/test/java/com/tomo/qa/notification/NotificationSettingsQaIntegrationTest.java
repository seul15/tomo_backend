package com.tomo.qa.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomo.notification.entity.Notification;
import com.tomo.notification.repository.NotificationSettingsRepository;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

class NotificationSettingsQaIntegrationTest extends NotificationQaSupport {
  @MockitoSpyBean private NotificationSettingsRepository settingsRepository;

  @Test
  @DisplayName("BE-32-1: To-do 수신 OFF 상태에서는 신규 알림만 생성하지 않는다")
  void be321ChangesTodoSettings() throws Exception {
    // given
    TestAccount account = createAccount();
    long existing = seedSystem(account, now(), now().plusDays(1));
    LocalDateTime initialReminder = now().plusSeconds(5);
    createTodo(account, initialReminder);
    clock.set(initialReminder.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();
    long initialTodoId =
        list(account, get(NOTIFICATIONS).param("type", "TODO"))
            .path("notification")
            .get(0)
            .path("notificationId")
            .asLong();
    TestAccount other = createAccount();
    Map<String, Object> foreign = settingsRow(other);
    LocalDateTime scheduledFor = now().plusSeconds(10);
    createTodo(account, scheduledFor);

    // when
    updateSettings(account, "{\"notificationEnabled\":false}");
    clock.set(scheduledFor.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();

    // then
    assertThat(notificationCount(account)).isEqualTo(2);
    assertThat(settingsRow(other)).isEqualTo(foreign);
    assertThat(notification(existing).getReadAt()).isNull();
    assertThat(notification(initialTodoId).getReadAt()).isNull();
    assertThat(
            list(account, get(NOTIFICATIONS).param("type", "TODO")).path("totalElements").asLong())
        .isEqualTo(1);
    assertThat(profile(account).path("notificationEnabled").asBoolean()).isFalse();
    assertThat(profile(account).path("pushEnabled").asBoolean()).isFalse();
    updateSettings(account, "{\"notificationEnabled\":true}");
    LocalDateTime future = now().plusSeconds(10);
    createTodo(account, future);
    clock.set(future.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();
    assertThat(notificationCount(account)).isEqualTo(3);
  }

  @Test
  @DisplayName("BE-32-2: 인증 없는 요청은 거절하고 Boolean false는 정상 처리한다")
  void be322ChecksAuthenticationAndBoolean() throws Exception {
    // given
    TestAccount account = createAccount();
    Map<String, Object> before = settingsRow(account);

    // when
    org.springframework.test.web.servlet.ResultActions unauthenticated =
        mockMvc.perform(
            patch(SETTINGS)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"notificationEnabled\":false}"));

    // then
    error(unauthenticated, 401, "INVALID_ACCESS_TOKEN");
    error(
        jsonPatch(account, SETTINGS, "{\"notificationEnabled\":\"false\"}"),
        400,
        "INVALID_REQUEST");
    error(
        mockMvc.perform(
            patch(SETTINGS)
                .header("Authorization", "Bearer invalid")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"notificationEnabled\":false}")),
        401,
        "INVALID_ACCESS_TOKEN");
    error(jsonPatch(account, SETTINGS, "{}"), 400, "INVALID_REQUEST");
    error(jsonPatch(account, SETTINGS, "{\"notificationEnabled\":null}"), 400, "INVALID_REQUEST");
    assertThat(settingsRow(account)).isEqualTo(before);
    updateSettings(account, "{\"notificationEnabled\":false}");
    assertThat(profile(account).path("notificationEnabled").asBoolean()).isFalse();
    updateSettings(account, "{\"notificationEnabled\":true}");
    assertThat(profile(account).path("notificationEnabled").asBoolean()).isTrue();
    updateSettings(account, "{\"pushEnabled\":true}");
    assertThat(profile(account).path("pushEnabled").asBoolean()).isTrue();
  }

  @Test
  @DisplayName("BE-32-3: 실제 가입 기본값과 독립된 설정 및 계정 단위 조회를 확인한다")
  void be323ChecksDefaultsAndIndependentSettings() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount second = createSession(account.userId());
    TestAccount other = createAccount();
    JsonNode initial = profile(account);
    Map<String, Object> original = settingsRow(account);
    Map<String, Object> foreign = settingsRow(other);

    // when
    clock.set(clock.instant().plusSeconds(1));
    updateSettings(account, "{\"pushEnabled\":true}");
    Map<String, Object> pushChanged = settingsRow(account);
    clock.set(clock.instant().plusSeconds(1));
    updateSettings(second, "{\"notificationEnabled\":false}");

    // then
    assertThat(initial.path("notificationEnabled").asBoolean()).isTrue();
    assertThat(initial.path("pushEnabled").asBoolean()).isFalse();
    assertThat(pushChanged.get("updated_at")).isEqualTo(original.get("updated_at"));
    assertThat(pushChanged.get("push_enabled_at")).isNotNull();
    assertThat(settingsRow(account).get("push_enabled_at"))
        .isEqualTo(pushChanged.get("push_enabled_at"));
    assertThat(profile(account).path("notificationEnabled").asBoolean()).isFalse();
    assertThat(profile(second).path("pushEnabled").asBoolean()).isTrue();
    updateSettings(account, "{\"notificationEnabled\":true,\"pushEnabled\":false}");
    assertThat(profile(second).path("notificationEnabled").asBoolean()).isTrue();
    assertThat(profile(second).path("pushEnabled").asBoolean()).isFalse();
    assertThat(settingsRow(other)).isEqualTo(foreign);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "{}",
        "null",
        "[]",
        "true",
        "{\"notificationEnabled\":null}",
        "{\"notificationEnabled\":1}",
        "{\"pushEnabled\":\"true\"}",
        "{\"pushEnabled\":[]}",
        "{\"pushEnabled\":{}}",
        "{\"pushEnabled\":null}",
        "{\"pushEnabled\":1}",
        "{\"notificationEnabled\":[]}",
        "{\"notificationEnabled\":{}}",
        "{\"notificationEnabled\":true,\"notificationEnabled\":false}",
        "{\"notificationEnabled\":null,\"pushEnabled\":true}",
        "{\"pushEnabled\":true,\"pushEnabled\":false}",
        "{\"notificationEnabled\":false,\"unknown\":true}",
        "{\"notificationEnabled\":false,\"pushEnabled\":null}",
        "{\"pushEnabled\":true}{}",
        "{\"pushEnabled\":true"
      })
  @DisplayName("BE-32-4: 잘못된 JSON은 설정을 일부라도 변경하지 않는다")
  void be324RejectsInvalidJson(String body) throws Exception {
    // given
    TestAccount account = createAccount();
    Map<String, Object> before = settingsRow(account);

    // when
    org.springframework.test.web.servlet.ResultActions result = jsonPatch(account, SETTINGS, body);

    // then
    error(result, 400, "INVALID_REQUEST");
    assertThat(settingsRow(account)).isEqualTo(before);
  }

  @Test
  @DisplayName("BE-32-4: 지원하지 않는 Content-Type은 기존 공통 오류를 반환한다")
  void be324RejectsUnsupportedMediaType() throws Exception {
    // given
    TestAccount account = createAccount();
    Map<String, Object> before = settingsRow(account);

    // when
    org.springframework.test.web.servlet.ResultActions result =
        request(
            account,
            patch(SETTINGS)
                .contentType(MediaType.TEXT_PLAIN)
                .content("{\"notificationEnabled\":false}"));

    // then
    error(result, 415, "INVALID_REQUEST");
    assertThat(settingsRow(account)).isEqualTo(before);
  }

  @Test
  @DisplayName("BE-32-5: 동일 설정 반복 요청은 변경 시각을 유지한다")
  void be325PreservesUnchangedSettings() throws Exception {
    // given
    TestAccount account = createAccount();
    updateSettings(account, "{\"pushEnabled\":true}");
    Map<String, Object> before = settingsRow(account);

    // when
    clock.set(clock.instant().plusSeconds(1));
    updateSettings(account, "{\"notificationEnabled\":true,\"pushEnabled\":true}");

    // then
    assertThat(settingsRow(account)).isEqualTo(before);
  }

  @Test
  @DisplayName("BE-32-5: 동일 계정의 독립된 설정 동시 변경을 모두 반영한다")
  void be325SerializesIndependentUpdates() throws Exception {
    // given
    TestAccount first = createAccount();
    TestAccount second = createSession(first.userId());

    // when
    runConcurrently(
        () -> {
          updateSettings(first, "{\"notificationEnabled\":false}");
          return null;
        },
        () -> {
          updateSettings(second, "{\"pushEnabled\":true}");
          return null;
        });

    // then
    JsonNode result = profile(first);
    assertThat(result.path("notificationEnabled").asBoolean()).isFalse();
    assertThat(result.path("pushEnabled").asBoolean()).isTrue();
  }

  @Test
  @DisplayName("BE-32-5: 두 설정 중 후속 저장 실패 시 먼저 변경한 설정도 롤백한다")
  void be325RollsBackOnStorageFailure() throws Exception {
    // given
    TestAccount account = createAccount();
    Map<String, Object> before = settingsRow(account);
    doReturn(0)
        .when(settingsRepository)
        .updatePushEnabledAt(eq(account.userId()), any(LocalDateTime.class));

    // when
    error(
        jsonPatch(account, SETTINGS, "{\"notificationEnabled\":false,\"pushEnabled\":true}"),
        500,
        "INTERNAL_SERVER_ERROR");

    // then
    assertThat(settingsRow(account)).isEqualTo(before);
    assertThat(profile(account).path("notificationEnabled").asBoolean()).isTrue();
    assertThat(profile(account).path("pushEnabled").asBoolean()).isFalse();
  }

  @Test
  @DisplayName("BE-32-5: 실제 회원 행 잠금 실패 시 409를 반환하고 재조회 후 다시 변경한다")
  void be325RejectsActualLockConflict() throws Exception {
    // given
    TestAccount account = createAccount();
    Map<String, Object> before = settingsRow(account);

    // when
    assertUserLockConflict(
        account, () -> jsonPatch(account, SETTINGS, "{\"notificationEnabled\":false}"));

    // then
    assertThat(settingsRow(account)).isEqualTo(before);
    assertThat(profile(account).path("notificationEnabled").asBoolean()).isTrue();
    updateSettings(account, "{\"notificationEnabled\":false}");
    assertThat(profile(account).path("notificationEnabled").asBoolean()).isFalse();
  }

  @Test
  @DisplayName("BE-32-6: 푸시 ON은 지난 예약을 발송하지 않고 OFF는 기존 읽음 상태를 유지한다")
  void be326PreservesExistingNotificationsAndDoesNotReplayPush() throws Exception {
    // given
    TestAccount account = createAccount();
    registrationVersion(account, testFid('a'), null);
    long systemId = seedSystem(account, now(), now().plusDays(2));
    LocalDateTime scheduledFor = now().plusSeconds(10);
    createTodo(account, scheduledFor);
    clock.set(scheduledFor.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();
    long todoId =
        list(account, get(NOTIFICATIONS).param("type", "TODO"))
            .path("notification")
            .get(0)
            .path("notificationId")
            .asLong();
    success(request(account, patch(NOTIFICATIONS + "/" + systemId + "/read")));
    Notification before = notification(systemId);

    // when
    clock.set(clock.instant().plusSeconds(1));
    updateSettings(account, "{\"pushEnabled\":true}");
    scheduler().processReminders();
    updateSettings(account, "{\"pushEnabled\":false}");

    // then
    verify(fcmClient, never()).sendEach(anyList(), anyLong());
    assertThat(notificationCount(account)).isEqualTo(2);
    assertThat(notification(todoId).getReadAt()).isNull();
    assertThat(notification(systemId).getReadAt()).isEqualTo(before.getReadAt());
    assertThat(
            list(account, get(NOTIFICATIONS).param("type", "SYSTEM"))
                .path("totalElements")
                .asLong())
        .isEqualTo(1);
  }

  @Test
  @DisplayName("BE-32-6: 5분 이내에 수신을 재활성화해도 지난 예약을 소급 생성하지 않는다")
  void be326DoesNotCreatePastReminders() throws Exception {
    // given
    TestAccount account = createAccount();
    updateSettings(account, "{\"notificationEnabled\":false}");
    LocalDateTime scheduledFor = now().plusSeconds(10);
    createTodo(account, scheduledFor);

    // when
    clock.set(scheduledFor.plusSeconds(20).toInstant(ZoneOffset.UTC));
    updateSettings(account, "{\"notificationEnabled\":true}");
    scheduler().processReminders();

    // then
    assertThat(notificationCount(account)).isZero();
    assertThat(list(account, get(NOTIFICATIONS)).path("totalElements").asLong()).isZero();
    LocalDateTime future = now().plusSeconds(10);
    createTodo(account, future);
    clock.set(future.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();
    assertThat(notificationCount(account)).isEqualTo(1);
  }
}
