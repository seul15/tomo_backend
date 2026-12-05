package com.tomo.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.focus.service.FocusNotificationQueryService;
import com.tomo.notification.service.NotificationSettingsAccessService.Settings;
import com.tomo.todo.service.TodoReminderQueryService;
import com.tomo.todo.service.TodoReminderQueryService.ReminderCandidate;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class NotificationFacadeTest {
  private static final String USER_ID = "user-id";
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-05T10:30:00Z"), ZoneOffset.UTC);
  private static final LocalDateTime NOW = LocalDateTime.now(CLOCK);
  private static final ReminderCandidate CANDIDATE =
      new ReminderCandidate(1L, USER_ID, "이전 제목", NOW.minusMinutes(1), NOW.minusHours(1));

  @Mock private NotificationService notificationService;
  @Mock private NotificationSettingsService settingsService;
  @Mock private TodoReminderQueryService todoReminderQueryService;
  @Mock private FocusNotificationQueryService focusNotificationQueryService;
  @Mock private ActiveUserWriteLock activeUserWriteLock;
  private NotificationFacade facade;

  @BeforeEach
  void setUp() {
    facade =
        new NotificationFacade(
            notificationService,
            settingsService,
            todoReminderQueryService,
            focusNotificationQueryService,
            activeUserWriteLock,
            CLOCK);
  }

  @Test
  @DisplayName("회원 잠금 이후 최신 예약·설정을 확인하고 최신 제목으로 알림을 생성한다")
  void createsReminderUsingLatestState() {
    // given
    ReminderCandidate current =
        new ReminderCandidate(
            1L, USER_ID, "변경 제목", CANDIDATE.reminderAt(), CANDIDATE.activatedAt());
    when(activeUserWriteLock.lockExistingUser(USER_ID)).thenReturn(true);
    when(todoReminderQueryService.findEligibleReminder(USER_ID, 1L, NOW.minusMinutes(5), NOW))
        .thenReturn(Optional.of(current));
    when(settingsService.getReminderSettings(USER_ID, current.reminderAt()))
        .thenReturn(new Settings(true, false));

    // when
    facade.createReminder(CANDIDATE);

    // then
    InOrder order =
        inOrder(
            activeUserWriteLock, todoReminderQueryService, settingsService, notificationService);
    order.verify(activeUserWriteLock).lockExistingUser(USER_ID);
    order
        .verify(todoReminderQueryService)
        .findEligibleReminder(USER_ID, 1L, NOW.minusMinutes(5), NOW);
    order.verify(settingsService).getReminderSettings(USER_ID, current.reminderAt());
    order
        .verify(notificationService)
        .createReminder(USER_ID, 1L, "변경 제목", current.reminderAt(), NOW);
  }

  @Test
  @DisplayName("탈퇴·제재 회원의 예약은 To-do 및 설정 조회 전에 제외한다")
  void skipsInactiveUser() {
    // when
    facade.createReminder(CANDIDATE);

    // then
    verifyNoInteractions(todoReminderQueryService, settingsService, notificationService);
  }

  @Test
  @DisplayName("예약 취소·완료·삭제·지연 초과로 최신 후보가 없으면 발송하지 않는다")
  void skipsInvalidatedReminder() {
    // given
    when(activeUserWriteLock.lockExistingUser(USER_ID)).thenReturn(true);
    when(todoReminderQueryService.findEligibleReminder(USER_ID, 1L, NOW.minusMinutes(5), NOW))
        .thenReturn(Optional.empty());

    // when
    facade.createReminder(CANDIDATE);

    // then
    verifyNoInteractions(settingsService, notificationService);
  }

  @Test
  @DisplayName("예약 시각이 같더라도 활성화 시각이 변경된 이전 후보는 사용하지 않는다")
  void skipsStaleCandidate() {
    // given
    when(activeUserWriteLock.lockExistingUser(USER_ID)).thenReturn(true);
    ReminderCandidate current =
        new ReminderCandidate(1L, USER_ID, "학습", CANDIDATE.reminderAt(), NOW.minusMinutes(2));
    when(todoReminderQueryService.findEligibleReminder(USER_ID, 1L, NOW.minusMinutes(5), NOW))
        .thenReturn(Optional.of(current));

    // when
    facade.createReminder(CANDIDATE);

    // then
    verifyNoInteractions(settingsService, notificationService);
  }

  @Test
  @DisplayName("수신 OFF 또는 예약 이후 다시 활성화된 설정에는 알림을 생성하지 않는다")
  void skipsDisabledReminder() {
    // given
    when(activeUserWriteLock.lockExistingUser(USER_ID)).thenReturn(true);
    when(todoReminderQueryService.findEligibleReminder(USER_ID, 1L, NOW.minusMinutes(5), NOW))
        .thenReturn(Optional.of(CANDIDATE));
    when(settingsService.getReminderSettings(USER_ID, CANDIDATE.reminderAt()))
        .thenReturn(new Settings(false, true));

    // when
    facade.createReminder(CANDIDATE);

    // then
    verifyNoInteractions(notificationService);
  }

  @Test
  @DisplayName("집중 중 생성된 DB 알림은 푸시 작업을 반환하지 않는다")
  void keepsReminderInListDuringFocus() {
    // given
    when(activeUserWriteLock.lockExistingUser(USER_ID)).thenReturn(true);
    when(todoReminderQueryService.findEligibleReminder(USER_ID, 1L, NOW.minusMinutes(5), NOW))
        .thenReturn(Optional.of(CANDIDATE));
    when(settingsService.getReminderSettings(USER_ID, CANDIDATE.reminderAt()))
        .thenReturn(new Settings(true, true));
    when(notificationService.createReminder(
            USER_ID, 1L, CANDIDATE.title(), CANDIDATE.reminderAt(), NOW))
        .thenReturn(Optional.of(50L));
    when(focusNotificationQueryService.suppressTodoNotification(USER_ID, NOW)).thenReturn(true);

    // when
    Optional<NotificationFacade.PushRequest> result = facade.createReminder(CANDIDATE);

    // then
    assertThat(result).isEmpty();
  }

  @Test
  @DisplayName("유효한 신규 알림만 원래 예약 시각 기준의 푸시 작업을 생성한다")
  void returnsPushRequestOnlyForNewReminder() {
    // given
    when(activeUserWriteLock.lockExistingUser(USER_ID)).thenReturn(true);
    when(todoReminderQueryService.findEligibleReminder(USER_ID, 1L, NOW.minusMinutes(5), NOW))
        .thenReturn(Optional.of(CANDIDATE));
    when(settingsService.getReminderSettings(USER_ID, CANDIDATE.reminderAt()))
        .thenReturn(new Settings(true, true));
    when(notificationService.createReminder(
            USER_ID, 1L, CANDIDATE.title(), CANDIDATE.reminderAt(), NOW))
        .thenReturn(Optional.of(50L), Optional.empty());

    // when
    Optional<NotificationFacade.PushRequest> first = facade.createReminder(CANDIDATE);
    Optional<NotificationFacade.PushRequest> duplicate = facade.createReminder(CANDIDATE);

    // then
    assertThat(first)
        .contains(
            new NotificationFacade.PushRequest(
                50L, CANDIDATE, CANDIDATE.reminderAt().plusMinutes(5)));
    assertThat(duplicate).isEmpty();
  }

  @Test
  @DisplayName("발송 직전에 읽음·만료 상태가 확인되면 예약과 집중 조회 전에 제외한다")
  void excludesReadReminderBeforeSend() {
    // given
    NotificationFacade.PushRequest request =
        new NotificationFacade.PushRequest(50L, CANDIDATE, CANDIDATE.reminderAt().plusMinutes(5));

    // when
    boolean eligible = facade.isPushEligible(request);

    // then
    assertThat(eligible).isFalse();
    verifyNoInteractions(todoReminderQueryService, settingsService, focusNotificationQueryService);
  }

  @Test
  @DisplayName("계정 푸시가 꺼져 있어도 DB 예약 알림은 생성하고 집중 조회는 생략한다")
  void createsListOnlyWhenPushDisabled() {
    // given
    when(activeUserWriteLock.lockExistingUser(USER_ID)).thenReturn(true);
    when(todoReminderQueryService.findEligibleReminder(USER_ID, 1L, NOW.minusMinutes(5), NOW))
        .thenReturn(Optional.of(CANDIDATE));
    when(settingsService.getReminderSettings(USER_ID, CANDIDATE.reminderAt()))
        .thenReturn(new Settings(true, false));
    when(notificationService.createReminder(
            USER_ID, 1L, CANDIDATE.title(), CANDIDATE.reminderAt(), NOW))
        .thenReturn(Optional.of(50L));

    // when
    Optional<NotificationFacade.PushRequest> result = facade.createReminder(CANDIDATE);

    // then
    assertThat(result).isEmpty();
    verify(notificationService)
        .createReminder(USER_ID, 1L, CANDIDATE.title(), CANDIDATE.reminderAt(), NOW);
    verifyNoInteractions(focusNotificationQueryService);
  }

  @Test
  @DisplayName("예약 후 정확히 5분이 지난 시점에는 DB 알림만 저장한다")
  void keepsListAtPushExpiryBoundary() {
    // given
    ReminderCandidate boundary =
        new ReminderCandidate(1L, USER_ID, "학습", NOW.minusMinutes(5), NOW.minusHours(1));
    when(activeUserWriteLock.lockExistingUser(USER_ID)).thenReturn(true);
    when(todoReminderQueryService.findEligibleReminder(USER_ID, 1L, NOW.minusMinutes(5), NOW))
        .thenReturn(Optional.of(boundary));
    when(settingsService.getReminderSettings(USER_ID, boundary.reminderAt()))
        .thenReturn(new Settings(true, true));
    when(notificationService.createReminder(
            USER_ID, 1L, boundary.title(), boundary.reminderAt(), NOW))
        .thenReturn(Optional.of(50L));

    // when
    Optional<NotificationFacade.PushRequest> result = facade.createReminder(boundary);

    // then
    assertThat(result).isEmpty();
    verify(notificationService)
        .createReminder(USER_ID, 1L, boundary.title(), boundary.reminderAt(), NOW);
    verifyNoInteractions(focusNotificationQueryService);
  }

  @Test
  @DisplayName("대기 중 푸시 수신을 끈 경우 다시 발송하지 않는다")
  void excludesDisabledPushBeforeSend() {
    // given
    NotificationFacade.PushRequest request =
        new NotificationFacade.PushRequest(50L, CANDIDATE, CANDIDATE.reminderAt().plusMinutes(5));
    when(notificationService.isUnreadReminder(USER_ID, 50L, 1L, CANDIDATE.reminderAt(), NOW))
        .thenReturn(true);
    when(todoReminderQueryService.findEligibleReminder(USER_ID, 1L, NOW.minusMinutes(5), NOW))
        .thenReturn(Optional.of(CANDIDATE));
    when(settingsService.getReminderSettings(USER_ID, CANDIDATE.reminderAt()))
        .thenReturn(new Settings(true, false));

    // when
    boolean eligible = facade.isPushEligible(request);

    // then
    assertThat(eligible).isFalse();
    verifyNoInteractions(focusNotificationQueryService);
  }

  @Test
  @DisplayName("대기 중 집중을 시작하면 푸시를 발송하지 않는다")
  void excludesFocusStartedBeforeSend() {
    // given
    NotificationFacade.PushRequest request =
        new NotificationFacade.PushRequest(50L, CANDIDATE, CANDIDATE.reminderAt().plusMinutes(5));
    when(notificationService.isUnreadReminder(USER_ID, 50L, 1L, CANDIDATE.reminderAt(), NOW))
        .thenReturn(true);
    when(todoReminderQueryService.findEligibleReminder(USER_ID, 1L, NOW.minusMinutes(5), NOW))
        .thenReturn(Optional.of(CANDIDATE));
    when(settingsService.getReminderSettings(USER_ID, CANDIDATE.reminderAt()))
        .thenReturn(new Settings(true, true));
    when(focusNotificationQueryService.suppressTodoNotification(USER_ID, NOW)).thenReturn(true);

    // when
    boolean eligible = facade.isPushEligible(request);

    // then
    assertThat(eligible).isFalse();
  }
}
