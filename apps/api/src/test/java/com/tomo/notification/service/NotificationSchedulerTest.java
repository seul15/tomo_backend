package com.tomo.notification.service;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.tomo.notification.service.NotificationFacade.PushRequest;
import com.tomo.todo.service.TodoReminderQueryService.ReminderCandidate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class NotificationSchedulerTest {
  private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 5, 10, 30);
  @Mock private NotificationFacade notificationFacade;
  @Mock private NotificationService notificationService;
  @Mock private NotificationPushService notificationPushService;

  @Test
  @DisplayName("첫 예약이 실패해도 다음 후보를 처리하고 다음 페이지로 진행한다")
  void isolatesFailureAndAdvancesCursor() {
    // given
    NotificationScheduler scheduler =
        new NotificationScheduler(notificationFacade, notificationService, notificationPushService);
    List<ReminderCandidate> candidates = new ArrayList<>();
    for (long id = 1; id <= 100; id++) {
      candidates.add(new ReminderCandidate(id, "user-id", "학습", NOW, NOW.minusHours(1)));
    }
    when(notificationFacade.findCandidates(null, null, 100)).thenReturn(candidates);
    when(notificationFacade.findCandidates(NOW, 100L, 100)).thenReturn(List.of());
    doThrow(new IllegalStateException("DB 처리 실패"))
        .when(notificationFacade)
        .createReminder(candidates.getFirst());

    // when
    scheduler.processReminders();
    scheduler.processReminders();

    // then
    InOrder order = inOrder(notificationFacade);
    order.verify(notificationFacade).findCandidates(null, null, 100);
    order.verify(notificationFacade).createReminder(candidates.getFirst());
    order.verify(notificationFacade).createReminder(candidates.getLast());
    order.verify(notificationFacade).findCandidates(NOW, 100L, 100);
  }

  @Test
  @DisplayName("대량 만료 데이터는 독립된 작은 배치로 삭제한다")
  void cleansExpiredInBatches() {
    // given
    NotificationScheduler scheduler =
        new NotificationScheduler(notificationFacade, notificationService, notificationPushService);
    when(notificationService.deleteExpiredBatch(100)).thenReturn(100, 100, 1);

    // when
    scheduler.cleanExpiredNotifications();

    // then
    verify(notificationService, times(3)).deleteExpiredBatch(100);
  }

  @Test
  @DisplayName("만료 삭제 실패는 예약 처리의 다음 실행에서 다시 시도한다")
  void retriesCleanupAfterFailure() {
    // given
    NotificationScheduler scheduler =
        new NotificationScheduler(notificationFacade, notificationService, notificationPushService);
    when(notificationService.deleteExpiredBatch(100))
        .thenThrow(new IllegalStateException("DB 처리 실패"))
        .thenReturn(0);
    when(notificationFacade.findCandidates(null, null, 100)).thenReturn(List.of());

    // when
    scheduler.cleanExpiredNotifications();
    scheduler.processReminders();

    // then
    verify(notificationService, times(2)).deleteExpiredBatch(100);
  }

  @Test
  @DisplayName("트랜잭션에서 정상 반환한 신규 알림의 푸시 작업만 전달한다")
  void submitsOnlyCommittedReminder() {
    // given
    NotificationScheduler scheduler =
        new NotificationScheduler(notificationFacade, notificationService, notificationPushService);
    ReminderCandidate first = new ReminderCandidate(1L, "user-id", "학습", NOW, NOW.minusHours(1));
    ReminderCandidate second = new ReminderCandidate(2L, "user-id", "학습", NOW, NOW.minusHours(1));
    PushRequest request = new PushRequest(50L, second, NOW.plusMinutes(5));
    when(notificationFacade.findCandidates(null, null, 100)).thenReturn(List.of(first, second));
    when(notificationFacade.createReminder(first)).thenThrow(new IllegalStateException("커밋 실패"));
    when(notificationFacade.createReminder(second)).thenReturn(Optional.of(request));

    // when
    scheduler.processReminders();

    // then
    verify(notificationPushService).submit(request);
    verifyNoMoreInteractions(notificationPushService);
  }

  @Test
  @DisplayName("예약 후보 조회가 실패해도 실패했던 만료 정리 작업은 다음 주기에 수행한다")
  void retriesCleanupWhenCandidateLookupFails() {
    // given
    NotificationScheduler scheduler =
        new NotificationScheduler(notificationFacade, notificationService, notificationPushService);
    when(notificationService.deleteExpiredBatch(100))
        .thenThrow(new IllegalStateException("정리 실패"))
        .thenReturn(0);
    when(notificationFacade.findCandidates(null, null, 100))
        .thenThrow(new IllegalStateException("조회 실패"));

    // when
    scheduler.cleanExpiredNotifications();
    scheduler.processReminders();

    // then
    verify(notificationService, times(2)).deleteExpiredBatch(100);
  }
}
