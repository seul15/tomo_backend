package com.tomo.qa.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomo.focus.entity.FocusSession;
import com.tomo.focus.entity.FocusSessionStatus;
import com.tomo.focus.repository.FocusSessionRepository;
import com.tomo.integration.messaging.FcmClient.Outcome;
import com.tomo.integration.messaging.FcmClient.Target;
import com.tomo.notification.entity.Notification;
import com.tomo.notification.service.NotificationScheduler;
import com.tomo.todo.entity.Todo;
import com.tomo.todo.service.TodoReminderQueryService.ReminderCandidate;
import com.tomo.todo.service.command.UpdateTodoCommand;
import com.tomo.todo.service.command.UpdateTodoCompletionCommand;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

class NotificationQaIntegrationTest extends NotificationQaSupport {
  @Autowired private FocusSessionRepository focusSessionRepository;

  @Test
  @DisplayName("BE-29-1: 본인 알림의 유형과 읽음 상태 복합 필터 및 응답 필드를 확인한다")
  void be291ReturnsOwnNotifications() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount other = createAccount();
    LocalDateTime scheduledFor = now().plusMinutes(1);
    Todo todo = createTodo(account, scheduledFor);
    long systemId = seedSystem(account, now(), now().plusDays(10));
    seedSystem(other, now(), now().plusDays(10));
    clock.set(scheduledFor.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();

    // when
    JsonNode all = list(account, get(NOTIFICATIONS));
    JsonNode todoList =
        list(account, get(NOTIFICATIONS).param("type", "TODO").param("read", "false"));
    JsonNode systemList =
        list(
            account,
            get(NOTIFICATIONS)
                .param("type", "SYSTEM")
                .param("read", "false")
                .param("page", "0")
                .param("size", "2"));

    // then
    assertThat(all.path("totalElements").asLong()).isEqualTo(2);
    assertThat(systemList.path("page").asInt()).isZero();
    assertThat(systemList.path("size").asInt()).isEqualTo(2);
    assertThat(systemList.path("totalElements").asLong()).isEqualTo(1);
    assertThat(todoList.path("totalElements").asLong()).isEqualTo(1);
    JsonNode item = todoList.path("notification").get(0);
    Notification stored = notification(item.path("notificationId").asLong());
    assertThat(item.path("todoId").asLong()).isEqualTo(todo.getId());
    assertThat(item.path("type").asText()).isEqualTo("TODO");
    assertThat(item.path("title").asText()).isEqualTo(stored.getTitle());
    assertThat(item.path("body").asText()).isEqualTo(stored.getBody());
    assertThat(OffsetDateTime.parse(item.path("createdAt").asText()).toInstant())
        .isEqualTo(stored.getCreatedAt().toInstant(ZoneOffset.UTC));
    assertThat(item.path("read").asBoolean()).isFalse();
    assertThat(stored.getReadAt()).isNull();
    assertThat(stored.getType().getApiName()).isEqualTo("TODO");
    assertThat(stored.getUserId()).isEqualTo(account.userId());
    assertThat(item.path("notificationId").asLong()).isEqualTo(stored.getId());
    assertThat(systemList.path("notification").get(0).path("todoId").isNull()).isTrue();
    assertThat(systemList.path("notification").get(0).path("notificationId").asLong())
        .isEqualTo(systemId);
  }

  @Test
  @DisplayName("BE-EDGE-14: 개별 읽음 처리 후 유형별 읽음 필터에 변경 상태를 반영한다")
  void beEdge14ReflectsIndividualReadInTypeFilters() throws Exception {
    // given
    TestAccount account = createAccount();
    long systemId = seedSystem(account, now(), now().plusDays(10));
    LocalDateTime scheduledFor = now().plusMinutes(1);
    createTodo(account, scheduledFor);
    clock.set(scheduledFor.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();
    long todoNotificationId =
        ids(list(account, get(NOTIFICATIONS).param("type", "TODO"))).getFirst();

    // when
    markRead(account, systemId);
    JsonNode readSystem =
        list(account, get(NOTIFICATIONS).param("type", "SYSTEM").param("read", "true"));
    JsonNode unread = list(account, get(NOTIFICATIONS).param("read", "false"));
    markRead(account, todoNotificationId);
    JsonNode readTodo =
        list(account, get(NOTIFICATIONS).param("type", "TODO").param("read", "true"));
    JsonNode unreadTodo =
        list(account, get(NOTIFICATIONS).param("type", "TODO").param("read", "false"));

    // then
    assertThat(readSystem.path("totalElements").asLong()).isEqualTo(1);
    assertThat(ids(readSystem)).containsExactly(systemId);
    assertThat(unread.path("totalElements").asLong()).isEqualTo(1);
    assertThat(ids(unread)).containsExactly(todoNotificationId);
    assertThat(ids(readTodo)).containsExactly(todoNotificationId);
    assertThat(unreadTodo.path("totalElements").asLong()).isZero();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  @DisplayName("BE-29-2: 다른 회원 알림과 만료 알림은 목록 및 필터 개수에서 제외된다")
  void be292ExcludesOtherAndExpiredNotifications(boolean hasExpired) throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount other = createAccount();
    Long expired =
        hasExpired ? seedSystem(account, now().minusDays(2), now().minusSeconds(1)) : null;
    long foreign = seedSystem(other, now(), now().plusDays(1));

    // when
    JsonNode data = list(account, get(NOTIFICATIONS));

    // then
    assertThat(data.path("notification").isArray()).isTrue();
    assertThat(data.path("notification").size()).isZero();
    assertThat(data.path("totalElements").asLong()).isZero();
    assertThat(
            list(account, get(NOTIFICATIONS).param("read", "false")).path("totalElements").asLong())
        .isZero();
    if (expired != null) {
      assertThat(notification(expired).getReadAt()).isNull();
    }
    assertThat(ids(list(other, get(NOTIFICATIONS)))).containsExactly(foreign);
  }

  @Test
  @DisplayName("BE-29-3: 기본 페이징과 필터 개수 및 동일 생성 시각의 ID 정렬을 확인한다")
  void be293PaginatesAndSortsNotifications() throws Exception {
    // given
    TestAccount account = createAccount();
    List<Long> expected = new ArrayList<>();
    for (int i = 0; i < 23; i++) {
      expected.add(seedSystem(account, now().minusSeconds(i < 3 ? 1 : 0), now().plusDays(1)));
    }
    Collections.reverse(expected);

    // when
    JsonNode first = list(account, get(NOTIFICATIONS));
    JsonNode second = list(account, get(NOTIFICATIONS).param("page", "1"));

    // then
    assertThat(first.path("page").asInt()).isZero();
    assertThat(first.path("size").asInt()).isEqualTo(20);
    assertThat(first.path("totalElements").asLong()).isEqualTo(23);
    assertThat(ids(first)).containsExactlyElementsOf(expected.subList(0, 20));
    assertThat(ids(second)).containsExactlyElementsOf(expected.subList(20, 23));
    assertThat(ids(list(account, get(NOTIFICATIONS).param("size", "1"))))
        .containsExactly(expected.getFirst());
    assertThat(ids(list(account, get(NOTIFICATIONS).param("size", "100"))))
        .containsExactlyElementsOf(expected);
    long read = expected.getFirst();
    markRead(account, read);
    JsonNode filtered =
        list(
            account,
            get(NOTIFICATIONS).param("type", "SYSTEM").param("read", "false").param("size", "2"));
    assertThat(filtered.path("totalElements").asLong()).isEqualTo(22);
    assertThat(ids(filtered)).containsExactlyElementsOf(expected.subList(1, 3));
    JsonNode nextFiltered =
        list(
            account,
            get(NOTIFICATIONS)
                .param("type", "SYSTEM")
                .param("read", "false")
                .param("page", "1")
                .param("size", "2"));
    assertThat(nextFiltered.path("page").asInt()).isEqualTo(1);
    assertThat(nextFiltered.path("totalElements").asLong()).isEqualTo(22);
    assertThat(ids(nextFiltered)).containsExactlyElementsOf(expected.subList(3, 5));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "type=UNKNOWN",
        "read=1",
        "read=TRUE",
        "page=-1",
        "page=1.5",
        "page=2147483648",
        "page=2147483647&size=100",
        "size=0",
        "size=101",
        "size=",
        "type=",
        "page=",
        "read=",
        "page=0&page=0",
        "type=TODO&type=SYSTEM",
        "size=1&size=2",
        "read=true&read=false",
        "size=-1",
        "size=1.5",
        "size=2147483648"
      })
  @DisplayName("BE-29-3: 잘못된 필터 및 페이지 요청은 공통 입력 오류를 반환한다")
  void be293RejectsInvalidFilters(String query) throws Exception {
    // given
    TestAccount account = createAccount();

    // when
    org.springframework.test.web.servlet.ResultActions result =
        request(account, get(NOTIFICATIONS + "?" + query));

    // then
    error(result, 400, "INVALID_REQUEST");
  }

  @ParameterizedTest
  @EnumSource(
      value = FocusSessionStatus.class,
      names = {"FOCUSING", "RESTING", "PAUSED", "AWAITING_EXTENSION"})
  @DisplayName("BE-29-4: 유효한 집중 세션 동안 DB 알림은 유지하고 푸시를 제한한다")
  void be294SuppressesPushDuringFocus(FocusSessionStatus status) throws Exception {
    // given
    TestAccount account = createAccount();
    updateSettings(account, "{\"pushEnabled\":true}");
    registrationVersion(account, testFid('a'), null);
    LocalDateTime scheduledFor = now().plusMinutes(1);
    createTodo(account, scheduledFor);
    seedSystem(account, now(), now().plusDays(1));
    String sessionId = UUID.randomUUID().toString();
    FocusSession focus = new FocusSession(sessionId, account.userId(), null, 2, 600, 120, now());
    ReflectionTestUtils.setField(focus, "status", status);
    focusSessionRepository.saveAndFlush(focus);
    LocalDateTime lastSeen = now();

    // when
    clock.set(scheduledFor.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();
    JsonNode data =
        list(
            account,
            get(NOTIFICATIONS).param("read", "false").param("page", "0").param("size", "1"));

    // then
    assertThat(data.path("suppressTodoNotification").asBoolean()).isTrue();
    assertThat(data.path("totalElements").asLong()).isEqualTo(2);
    assertThat(notificationCount(account)).isEqualTo(2);
    assertThat(focusSessionRepository.findById(sessionId).orElseThrow().getLastSeenAt())
        .isEqualTo(lastSeen);
    verify(fcmClient, never()).sendEach(anyList(), anyLong());
    assertThat(
            list(account, get(NOTIFICATIONS).param("type", "SYSTEM"))
                .path("totalElements")
                .asLong())
        .isEqualTo(1);
    List<Long> before = ids(list(account, get(NOTIFICATIONS)));

    FocusSession ended = focusSessionRepository.findById(sessionId).orElseThrow();
    ReflectionTestUtils.setField(ended, "status", FocusSessionStatus.COMPLETED);
    focusSessionRepository.saveAndFlush(ended);
    JsonNode after = list(account, get(NOTIFICATIONS));
    assertThat(after.path("suppressTodoNotification").asBoolean()).isFalse();
    assertThat(ids(after)).containsExactlyElementsOf(before);
    scheduler().processReminders();
    verify(fcmClient, never()).sendEach(anyList(), anyLong());
    assertThat(focusSessionRepository.findById(sessionId).orElseThrow().getLastSeenAt())
        .isEqualTo(lastSeen);
    ReflectionTestUtils.setField(ended, "status", status);
    focusSessionRepository.saveAndFlush(ended);
    clock.set(lastSeen.plusSeconds(300).minusNanos(1000000L).toInstant(ZoneOffset.UTC));
    assertThat(list(account, get(NOTIFICATIONS)).path("suppressTodoNotification").asBoolean())
        .isTrue();
    clock.set(lastSeen.plusSeconds(300).toInstant(ZoneOffset.UTC));
    assertThat(list(account, get(NOTIFICATIONS)).path("suppressTodoNotification").asBoolean())
        .isFalse();
    scheduler().processReminders();
    verify(fcmClient, never()).sendEach(anyList(), anyLong());
  }

  @ParameterizedTest
  @ValueSource(longs = {0, 60, 299, 300, 301})
  @DisplayName("BE-29-5: 예약 유예 시각에 따른 발송 데이터와 남은 TTL을 확인한다")
  void be295ChecksPushPayloadAndTtl(long elapsedSeconds) throws Exception {
    // given
    TestAccount account = createAccount();
    String fid = testFid('a');
    updateSettings(account, "{\"pushEnabled\":true}");
    String version = registrationVersion(account, fid, null);
    LocalDateTime scheduledFor = now().plusMinutes(1);
    Todo todo = createTodo(account, scheduledFor);

    // when
    clock.set(scheduledFor.plusSeconds(elapsedSeconds).toInstant(ZoneOffset.UTC));
    scheduler().processReminders();

    // then
    assertThat(notificationCount(account)).isEqualTo(elapsedSeconds <= 300 ? 1 : 0);
    assertThat(
            list(account, get(NOTIFICATIONS).param("read", "false")).path("totalElements").asLong())
        .isEqualTo(elapsedSeconds <= 300 ? 1 : 0);
    if (elapsedSeconds >= 300) {
      verify(fcmClient, never()).sendEach(anyList(), anyLong());
      return;
    }
    ArgumentCaptor<List<Target>> captor = ArgumentCaptor.captor();
    verify(fcmClient).sendEach(captor.capture(), eq(300 - elapsedSeconds));
    assertThat(captor.getValue()).hasSize(1);
    Target target = captor.getValue().getFirst();
    assertThat(target.fid()).isEqualTo(fid);
    assertThat(target.data())
        .containsOnlyKeys(
            "notificationId", "type", "todoId", "sessionId", "revision", "validUntil");
    assertThat(target.data())
        .containsEntry("type", "TODO")
        .containsEntry("todoId", todo.getId().toString())
        .containsEntry("sessionId", Long.toString(account.sessionId()))
        .containsEntry("revision", version);
    assertThat(OffsetDateTime.parse(target.data().get("validUntil")).toInstant())
        .isEqualTo(scheduledFor.plusMinutes(5).toInstant(ZoneOffset.UTC));
    Notification stored = notification(Long.parseLong(target.data().get("notificationId")));
    assertThat(stored.getUserId()).isEqualTo(account.userId());
    assertThat(stored.getTodoId()).isEqualTo(todo.getId());
    assertThat(stored.getReadAt()).isNull();
  }

  @ParameterizedTest
  @ValueSource(longs = {299999999000L, 300000001000L})
  @DisplayName("BE-29-5: 5분 직전의 1초 미만 TTL 및 직후에는 발송하지 않는다")
  void be295SkipsSubsecondPush(long elapsedNanos) throws Exception {
    // given
    TestAccount account = createAccount();
    updateSettings(account, "{\"pushEnabled\":true}");
    registrationVersion(account, testFid('a'), null);
    LocalDateTime scheduledFor = now().plusMinutes(1);
    createTodo(account, scheduledFor);

    // when
    clock.set(scheduledFor.plusNanos(elapsedNanos).toInstant(ZoneOffset.UTC));
    scheduler().processReminders();

    // then
    int expectedCount = elapsedNanos < 300000000000L ? 1 : 0;
    assertThat(notificationCount(account)).isEqualTo(expectedCount);
    assertThat(
            list(account, get(NOTIFICATIONS).param("read", "false")).path("totalElements").asLong())
        .isEqualTo(expectedCount);
    verify(fcmClient, never()).sendEach(anyList(), anyLong());
  }

  @ParameterizedTest
  @EnumSource(Outcome.class)
  @DisplayName("BE-29-5: FCM 접수와 실패 여부는 DB 알림의 읽음 상태를 변경하지 않는다")
  void be295KeepsDatabaseNotification(Outcome outcome) throws Exception {
    // given
    TestAccount account = createAccount();
    updateSettings(account, "{\"pushEnabled\":true}");
    registrationVersion(account, testFid('a'), null);
    LocalDateTime scheduledFor = now().plusMinutes(1);
    createTodo(account, scheduledFor);
    when(fcmClient.sendEach(anyList(), anyLong())).thenReturn(List.of(outcome));

    // when
    clock.set(scheduledFor.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();

    // then
    assertThat(notificationCount(account)).isEqualTo(1);
    assertThat(
            list(account, get(NOTIFICATIONS).param("read", "false")).path("totalElements").asLong())
        .isEqualTo(1);
    verify(fcmClient).sendEach(anyList(), anyLong());
    if (outcome == Outcome.UNREGISTERED) {
      assertThat(session(account).getPushFid()).isNull();
    } else {
      assertThat(session(account).getPushFid()).isEqualTo(testFid('a'));
    }
    clearInvocations(fcmClient);
    scheduler().processReminders();
    verify(fcmClient, never()).sendEach(anyList(), anyLong());
  }

  @Test
  @DisplayName("BE-29-5: 발송 응답 유실 시 DB 알림과 등록을 유지하고 재발송하지 않는다")
  void be295KeepsNotificationWhenPushResponseIsLost() throws Exception {
    // given
    TestAccount account = createAccount();
    updateSettings(account, "{\"pushEnabled\":true}");
    String fid = testFid('a');
    String version = registrationVersion(account, fid, null);
    LocalDateTime scheduledFor = now().plusSeconds(10);
    createTodo(account, scheduledFor);
    when(fcmClient.sendEach(anyList(), anyLong()))
        .thenThrow(new IllegalStateException("FCM response unavailable"));

    // when
    clock.set(scheduledFor.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();
    scheduler().processReminders();

    // then
    verify(fcmClient).sendEach(anyList(), eq(300L));
    assertThat(notificationCount(account)).isEqualTo(1);
    JsonNode unread = list(account, get(NOTIFICATIONS).param("read", "false"));
    assertThat(unread.path("totalElements").asLong()).isEqualTo(1);
    assertThat(notification(ids(unread).getFirst()).getReadAt()).isNull();
    assertThat(session(account).getPushFid()).isEqualTo(fid);
    assertThat(profile(account).path("pushRegistrationVersion").asText()).isEqualTo(version);
  }

  @Test
  @DisplayName("BE-30-1: 개별 읽음 처리의 최초 시각을 반복 요청에도 유지한다")
  void be301PreservesFirstReadTime() throws Exception {
    // given
    TestAccount account = createAccount();
    long id = seedSystem(account, now(), now().plusDays(1));
    long untouched = seedSystem(account, now(), now().plusDays(1));
    TestAccount other = createAccount();
    long foreignId = seedSystem(other, now(), now().plusDays(1));

    // when
    markRead(account, id);
    LocalDateTime firstRead = notification(id).getReadAt();
    clock.set(clock.instant().plusSeconds(10));
    markRead(account, id);

    // then
    assertThat(firstRead).isNotNull();
    assertThat(notification(id).getReadAt()).isEqualTo(firstRead);
    assertThat(notification(untouched).getReadAt()).isNull();
    assertThat(notification(foreignId).getReadAt()).isNull();
    assertThat(ids(list(account, get(NOTIFICATIONS).param("read", "false"))))
        .containsExactly(untouched);
    assertThat(ids(list(account, get(NOTIFICATIONS).param("read", "true")))).containsExactly(id);
  }

  @Test
  @DisplayName("BE-30-1: 삭제된 To-do에 연결된 기존 알림도 읽음 처리한다")
  void be301ReadsNotificationAfterTodoDeletion() throws Exception {
    // given
    TestAccount account = createAccount();
    LocalDateTime scheduledFor = now().plusSeconds(10);
    Todo todo = createTodo(account, scheduledFor);
    clock.set(scheduledFor.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();
    long id = ids(list(account, get(NOTIFICATIONS))).getFirst();
    todoCommandService.deleteTodo(account.userId(), todo.getId());

    // when
    markRead(account, id);

    // then
    assertThat(notification(id).getTodoId()).isEqualTo(todo.getId());
    assertThat(notification(id).getReadAt()).isEqualTo(now());
    assertThat(ids(list(account, get(NOTIFICATIONS).param("read", "true")))).containsExactly(id);
  }

  @Test
  @DisplayName("BE-30-2: 소유권, 존재 및 만료 조건에 따라 기존 오류 코드를 반환한다")
  void be302RejectsInvalidReadRequests() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount other = createAccount();
    long foreignId = seedSystem(other, now(), now().plusDays(1));
    long expired = seedSystem(account, now().minusDays(2), now().minusDays(1));

    // when
    org.springframework.test.web.servlet.ResultActions foreignResult =
        request(account, patch(NOTIFICATIONS + "/" + foreignId + "/read"));

    // then
    error(foreignResult, 403, "NOTIFICATION_READ_FORBIDDEN");
    error(
        request(account, patch(NOTIFICATIONS + "/" + expired + "/read")),
        404,
        "NOTIFICATION_NOT_FOUND");
    error(
        request(account, patch(NOTIFICATIONS + "/" + Long.MAX_VALUE + "/read")),
        404,
        "NOTIFICATION_NOT_FOUND");
    for (String id : List.of("0", "-1", "abc", "9223372036854775808")) {
      error(
          request(account, patch(NOTIFICATIONS + "/" + id + "/read")),
          400,
          "INVALID_NOTIFICATION_ID");
    }
    error(
        mockMvc.perform(patch(NOTIFICATIONS + "/" + expired + "/read")),
        401,
        "INVALID_ACCESS_TOKEN");
    assertThat(notification(foreignId).getReadAt()).isNull();
    assertThat(notification(expired).getReadAt()).isNull();
    assertThat(ids(list(account, get(NOTIFICATIONS)))).isEmpty();
    assertThat(ids(list(other, get(NOTIFICATIONS)))).containsExactly(foreignId);
  }

  @Test
  @DisplayName("BE-31-1: 전체 읽음 처리는 표시 페이지와 무관하게 본인의 유효 알림만 변경한다")
  void be311ReadsAllOwnNotifications() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount other = createAccount();
    long read = seedSystem(account, now(), now().plusDays(1));
    markRead(account, read);
    LocalDateTime readAt = notification(read).getReadAt();
    List<Long> unread = new ArrayList<>();
    for (int i = 0; i < 21; i++) {
      unread.add(seedSystem(account, now(), now().plusDays(1)));
    }
    long foreignId = seedSystem(other, now(), now().plusDays(1));
    LocalDateTime reminderAt = now().plusSeconds(10);
    createTodo(account, reminderAt);
    clock.set(reminderAt.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();
    unread.add(ids(list(account, get(NOTIFICATIONS).param("type", "TODO"))).getFirst());
    long expired = seedSystem(account, now().minusDays(2), now().minusDays(1));

    // when
    markAllRead(account);

    // then
    for (Long id : unread) {
      assertThat(notification(id).getReadAt()).isEqualTo(now());
    }
    assertThat(notification(read).getReadAt()).isEqualTo(readAt);
    assertThat(notification(expired).getReadAt()).isNull();
    assertThat(notification(foreignId).getReadAt()).isNull();
    assertThat(
            list(account, get(NOTIFICATIONS).param("read", "false")).path("totalElements").asLong())
        .isZero();
    assertThat(
            list(account, get(NOTIFICATIONS).param("read", "true")).path("totalElements").asLong())
        .isEqualTo(unread.size() + 1L);
  }

  @Test
  @DisplayName("BE-31-2: 전체 읽음 대상이 없거나 이미 읽은 경우에도 성공한다")
  void be312AllowsEmptyReadAll() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount other = createAccount();
    long foreignId = seedSystem(other, now(), now().plusDays(1));

    // when
    markAllRead(account);
    int emptyCount = notificationCount(account);

    // then
    assertThat(emptyCount).isZero();
    long id = seedSystem(account, now(), now().plusDays(1));
    markAllRead(account);
    LocalDateTime first = notification(id).getReadAt();
    clock.set(clock.instant().plusSeconds(1));
    markAllRead(account);
    assertThat(notification(id).getReadAt()).isEqualTo(first);
    assertThat(notificationCount(account)).isEqualTo(1);
    assertThat(notification(foreignId).getReadAt()).isNull();
    assertThat(ids(list(other, get(NOTIFICATIONS)))).containsExactly(foreignId);
  }

  @Test
  @DisplayName("BE-EDGE-14: 조회와 개별 및 전체 읽음 처리 이후 상태가 일치한다")
  void beEdge14KeepsReadStateConsistent() throws Exception {
    // given
    TestAccount account = createAccount();
    long first = seedSystem(account, now(), now().plusDays(1));
    long second = seedSystem(account, now(), now().plusDays(1));
    TestAccount other = createAccount();
    long foreignId = seedSystem(other, now(), now().plusDays(1));

    // when
    markRead(account, first);
    LocalDateTime firstRead = notification(first).getReadAt();
    assertThat(ids(list(account, get(NOTIFICATIONS).param("read", "false"))))
        .containsExactly(second);
    clock.set(clock.instant().plusSeconds(1));
    markAllRead(account);
    markRead(account, first);

    // then
    assertThat(ids(list(account, get(NOTIFICATIONS).param("read", "false")))).isEmpty();
    assertThat(ids(list(account, get(NOTIFICATIONS).param("read", "true"))))
        .containsExactlyInAnyOrder(first, second);
    assertThat(notification(first).getReadAt()).isEqualTo(firstRead);
    assertThat(notification(second).getReadAt()).isEqualTo(now());
    assertThat(notification(foreignId).getReadAt()).isNull();
    assertThat(
            list(account, get(NOTIFICATIONS).param("read", "true")).path("totalElements").asLong())
        .isEqualTo(2);
  }

  @Test
  @DisplayName("BE-EDGE-39: 예약 도래와 삭제 및 스케줄러 재생성에도 중복 없이 처리한다")
  void beEdge39CreatesOnlyEligibleReminders() throws Exception {
    // given
    TestAccount account = createAccount();
    LocalDateTime scheduledFor = now().plusMinutes(1);
    Todo valid = createTodo(account, scheduledFor);
    Todo deleted = createTodo(account, scheduledFor);
    TestAccount disabled = createAccount();
    long systemId = seedSystem(disabled, now(), now().plusDays(1));
    updateSettings(disabled, "{\"notificationEnabled\":false}");
    createTodo(disabled, scheduledFor);
    createTodo(account, null);
    todoCommandService.deleteTodo(account.userId(), deleted.getId());
    NotificationScheduler reminderScheduler = scheduler();

    // when
    reminderScheduler.processReminders();
    assertThat(notificationCount(account)).isZero();
    clock.set(scheduledFor.toInstant(ZoneOffset.UTC));
    reminderScheduler.processReminders();
    reminderScheduler.processReminders();
    scheduler().processReminders();

    // then
    assertThat(notificationCount(account)).isEqualTo(1);
    assertThat(notificationCount(disabled)).isEqualTo(1);
    assertThat(ids(list(disabled, get(NOTIFICATIONS)))).containsExactly(systemId);
    assertThat(
            list(account, get(NOTIFICATIONS).param("read", "false")).path("totalElements").asLong())
        .isEqualTo(1);
    assertThat(notificationService.existsReminder(account.userId(), valid.getId(), scheduledFor))
        .isTrue();
    assertThat(notificationService.existsReminder(account.userId(), deleted.getId(), scheduledFor))
        .isFalse();
    todoCommandService.deleteTodo(account.userId(), valid.getId());
    assertThat(notificationCount(account)).isEqualTo(1);
  }

  @Test
  @DisplayName("BE-EDGE-39: 취소, 변경, 완료 및 과거 예약은 생성하지 않는다")
  void beEdge39RevalidatesTodoLifecycle() {
    // given
    TestAccount account = createAccount();
    LocalDateTime scheduledFor = now().plusMinutes(1);
    Todo cancelled = createTodo(account, scheduledFor);
    Todo changed = createTodo(account, scheduledFor);
    Todo completed = createTodo(account, scheduledFor);
    Todo reverted = createTodo(account, scheduledFor);
    createTodo(account, now().minusSeconds(1));
    todoCommandService.updateTodo(
        new UpdateTodoCommand(
            account.userId(),
            cancelled.getId(),
            null,
            null,
            null,
            null,
            null,
            null,
            Set.of(UpdateTodoCommand.Field.REMINDER_AT)));
    LocalDateTime later = scheduledFor.plusMinutes(1);
    todoCommandService.updateTodo(
        new UpdateTodoCommand(
            account.userId(),
            changed.getId(),
            null,
            null,
            null,
            null,
            null,
            later.atOffset(ZoneOffset.UTC)));
    todoCommandService.updateTodoCompletion(
        new UpdateTodoCompletionCommand(account.userId(), completed.getId(), true));
    todoCommandService.updateTodoCompletion(
        new UpdateTodoCompletionCommand(account.userId(), reverted.getId(), true));
    todoCommandService.updateTodoCompletion(
        new UpdateTodoCompletionCommand(account.userId(), reverted.getId(), false));

    // when
    clock.set(scheduledFor.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();

    // then
    assertThat(notificationCount(account)).isEqualTo(1);
    assertThat(notificationService.existsReminder(account.userId(), reverted.getId(), scheduledFor))
        .isTrue();
    todoCommandService.updateTodoCompletion(
        new UpdateTodoCompletionCommand(account.userId(), completed.getId(), false));
    scheduler().processReminders();
    assertThat(notificationCount(account)).isEqualTo(1);
    clock.set(later.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();
    assertThat(notificationCount(account)).isEqualTo(2);
    assertThat(notificationService.existsReminder(account.userId(), changed.getId(), later))
        .isTrue();
  }

  @Test
  @DisplayName("BE-EDGE-39: 동일 예약의 독립 트랜잭션 동시 생성은 최대 한 건만 저장한다")
  void beEdge39PreventsConcurrentDuplicates() throws Exception {
    // given
    TestAccount account = createAccount();
    LocalDateTime scheduledFor = now().plusSeconds(10);
    Todo todo = createTodo(account, scheduledFor);
    clock.set(scheduledFor.toInstant(ZoneOffset.UTC));
    NotificationScheduler firstScheduler = scheduler();
    NotificationScheduler secondScheduler = scheduler();

    // when
    runConcurrently(
        () -> {
          firstScheduler.processReminders();
          return null;
        },
        () -> {
          secondScheduler.processReminders();
          return null;
        });

    // then
    assertThat(notificationCount(account)).isEqualTo(1);
    assertThat(notificationService.existsReminder(account.userId(), todo.getId(), scheduledFor))
        .isTrue();
  }

  @Test
  @DisplayName("BE-EDGE-40: TODO 알림 유효기간은 생성 시각부터 30일이며 읽음과 독립적이다")
  void beEdge40ChecksTodoRetention() throws Exception {
    // given
    TestAccount account = createAccount();
    LocalDateTime scheduledFor = now().plusSeconds(10);
    createTodo(account, scheduledFor);
    createTodo(account, scheduledFor);
    clock.set(scheduledFor.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();
    long longerSystem = seedSystem(account, now(), now().plusDays(31));
    long shorterSystem = seedSystem(account, now(), now().plusDays(1));
    List<Long> notificationIds = ids(list(account, get(NOTIFICATIONS).param("type", "TODO")));
    assertThat(notificationIds).hasSize(2);
    long read = notificationIds.getFirst();
    long unread = notificationIds.getLast();
    markRead(account, read);
    LocalDateTime expiry = notification(read).getCreatedAt().plusDays(30);
    assertThat(notification(read).getExpiresAt()).isEqualTo(expiry);
    assertThat(notification(unread).getExpiresAt()).isEqualTo(expiry);

    // when

    clock.set(expiry.minusNanos(1000).toInstant(ZoneOffset.UTC));
    TestAccount current = createSession(account.userId());
    assertThat(ids(list(current, get(NOTIFICATIONS).param("type", "TODO"))))
        .containsExactlyInAnyOrder(read, unread);
    assertThat(ids(list(current, get(NOTIFICATIONS).param("type", "SYSTEM"))))
        .containsExactly(longerSystem);
    clock.set(expiry.toInstant(ZoneOffset.UTC));
    assertThat(ids(list(current, get(NOTIFICATIONS).param("type", "TODO")))).isEmpty();
    error(
        request(current, patch(NOTIFICATIONS + "/" + unread + "/read")),
        404,
        "NOTIFICATION_NOT_FOUND");
    error(
        request(current, patch(NOTIFICATIONS + "/" + read + "/read")),
        404,
        "NOTIFICATION_NOT_FOUND");
    assertThat(notificationRepository.findById(read)).isPresent();
    assertThat(notificationRepository.findById(unread)).isPresent();
    clock.set(expiry.plusNanos(1000).toInstant(ZoneOffset.UTC));
    assertThat(ids(list(current, get(NOTIFICATIONS).param("type", "TODO")))).isEmpty();
    scheduler().cleanExpiredNotifications();

    // then
    assertThat(notificationRepository.findById(read)).isEmpty();
    assertThat(notificationRepository.findById(unread)).isEmpty();
    assertThat(notificationRepository.findById(shorterSystem)).isEmpty();
    assertThat(notificationRepository.findById(longerSystem)).isPresent();
  }

  @Test
  @DisplayName("BE-EDGE-40: 만료 시점부터 조회 및 읽음을 제한하고 정리 작업으로 삭제한다")
  void beEdge40ExpiresAndDeletesNotifications() throws Exception {
    // given
    TestAccount account = createAccount();
    LocalDateTime expiry = now().plusSeconds(1);
    long expired = seedSystem(account, now(), expiry);
    long valid = seedSystem(account, now(), now().plusDays(31));
    assertThat(ids(list(account, get(NOTIFICATIONS)))).containsExactlyInAnyOrder(expired, valid);

    // when
    clock.set(expiry.toInstant(ZoneOffset.UTC));
    assertThat(ids(list(account, get(NOTIFICATIONS)))).containsExactly(valid);
    error(
        request(account, patch(NOTIFICATIONS + "/" + expired + "/read")),
        404,
        "NOTIFICATION_NOT_FOUND");
    scheduler().cleanExpiredNotifications();

    // then
    assertThat(notificationRepository.findById(expired)).isEmpty();
    assertThat(notificationRepository.findById(valid)).isPresent();
  }

  @Test
  @DisplayName("BE-EDGE-41: 전체 읽음 처리 뒤 생성한 예약은 미읽음 상태로 남는다")
  void beEdge41DoesNotConsumeLaterReminder() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount other = createAccount();
    long first = seedSystem(account, now(), now().plusDays(1));
    long foreignId = seedSystem(other, now(), now().plusDays(1));
    LocalDateTime scheduledFor = now().plusSeconds(10);
    createTodo(account, scheduledFor);

    // when
    markAllRead(account);
    LocalDateTime firstRead = notification(first).getReadAt();
    clock.set(scheduledFor.toInstant(ZoneOffset.UTC));
    scheduler().processReminders();

    // then
    assertThat(
            list(account, get(NOTIFICATIONS).param("read", "false")).path("totalElements").asLong())
        .isEqualTo(1);
    assertThat(notification(first).getReadAt()).isEqualTo(firstRead);
    assertThat(notification(foreignId).getReadAt()).isNull();
    markAllRead(account);
    assertThat(
            list(account, get(NOTIFICATIONS).param("read", "false")).path("totalElements").asLong())
        .isZero();
    assertThat(notification(first).getReadAt()).isEqualTo(firstRead);
  }

  @Test
  @DisplayName("BE-EDGE-41: 개별 및 전체 읽음 동시 요청은 최초 읽음 상태를 보존한다")
  void beEdge41SerializesReadRequests() throws Exception {
    // given
    TestAccount account = createAccount();
    long first = seedSystem(account, now(), now().plusDays(1));
    long second = seedSystem(account, now(), now().plusDays(1));
    TestAccount other = createAccount();
    long foreignId = seedSystem(other, now(), now().plusDays(1));

    // when
    runConcurrently(
        () -> {
          markRead(account, first);
          return null;
        },
        () -> {
          markAllRead(account);
          return null;
        });

    // then
    assertThat(notification(first).getReadAt()).isEqualTo(now());
    assertThat(notification(second).getReadAt()).isEqualTo(now());
    assertThat(notification(foreignId).getReadAt()).isNull();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  @DisplayName("BE-EDGE-41: 알림 생성과 전체 읽음의 커밋 순서 및 다른 회원 읽음의 독립성을 검증한다")
  void beEdge41OrdersCreationAndReadAll(boolean createFirst) throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount other = createAccount();
    long existing = seedSystem(account, now(), now().plusDays(1));
    long foreign = seedSystem(other, now(), now().plusDays(1));
    LocalDateTime scheduledFor = now().plusSeconds(10);
    Todo todo = createTodo(account, scheduledFor);
    clock.set(scheduledFor.toInstant(ZoneOffset.UTC));
    ReminderCandidate candidate =
        notificationFacade.findCandidates(null, null, 100).stream()
            .filter(item -> item.todoId().equals(todo.getId()))
            .findFirst()
            .orElseThrow();
    TransactionTemplate transaction = new TransactionTemplate(transactionManager);
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      // when
      Future<?> first =
          executor.submit(
              () ->
                  transaction.executeWithoutResult(
                      status -> {
                        activeUserWriteLock.requireActiveUser(account.userId());
                        if (createFirst) {
                          notificationFacade.createReminder(candidate);
                        } else {
                          notificationService.markAllRead(account.userId());
                        }
                        locked.countDown();
                        await(release);
                      }));
      await(locked);
      Future<?> second =
          executor.submit(
              () -> {
                started.countDown();
                if (createFirst) {
                  markAllRead(account);
                } else {
                  notificationFacade.createReminder(candidate);
                }
                return null;
              });
      await(started);
      markRead(other, foreign);
      release.countDown();
      first.get(15, TimeUnit.SECONDS);
      second.get(15, TimeUnit.SECONDS);
    } finally {
      release.countDown();
      executor.shutdownNow();
    }

    // then
    assertThat(notificationCount(account)).isEqualTo(2);
    LocalDateTime existingReadAt = notification(existing).getReadAt();
    assertThat(existingReadAt).isNotNull();
    clock.set(clock.instant().plusSeconds(1));
    markRead(account, existing);
    assertThat(notification(existing).getReadAt()).isEqualTo(existingReadAt);
    assertThat(notification(foreign).getReadAt()).isNotNull();
    JsonNode todos = list(account, get(NOTIFICATIONS).param("type", "TODO"));
    assertThat(todos.path("notification").get(0).path("read").asBoolean()).isEqualTo(createFirst);
    long id = ids(todos).getFirst();
    if (createFirst) {
      assertThat(notification(id).getReadAt()).isNotNull();
    } else {
      assertThat(notification(id).getReadAt()).isNull();
    }
  }

  private void markRead(TestAccount account, long id) throws Exception {
    assertThat(success(request(account, patch(NOTIFICATIONS + "/" + id + "/read"))).has("data"))
        .isFalse();
  }

  private void markAllRead(TestAccount account) throws Exception {
    assertThat(success(request(account, patch(NOTIFICATIONS + "/read-all"))).has("data")).isFalse();
  }

  private static List<Long> ids(JsonNode data) {
    List<Long> result = new ArrayList<>();
    for (JsonNode item : data.path("notification")) {
      result.add(item.path("notificationId").asLong());
    }
    return result;
  }
}
