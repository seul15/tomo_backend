package com.tomo.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.tomo.notification.config.NotificationPushConfig;
import com.tomo.notification.service.NotificationFacade.PushRequest;
import com.tomo.todo.service.TodoReminderQueryService.ReminderCandidate;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@ExtendWith(MockitoExtension.class)
class NotificationSchedulerTest {
  private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 5, 10, 30);
  @Mock private NotificationFacade notificationFacade;
  @Mock private NotificationService notificationService;
  @Mock private NotificationPushService notificationPushService;

  @Test
  @DisplayName("첫 예약이 실패해도 다음 후보를 처리하고 같은 실행에서 다음 페이지로 진행한다")
  void isolatesFailureAndAdvancesCursor() {
    // given
    NotificationScheduler scheduler =
        new NotificationScheduler(notificationFacade, notificationService, notificationPushService);
    List<ReminderCandidate> candidates = candidates(1L);
    when(notificationFacade.findCandidates(null, null, 100)).thenReturn(candidates);
    when(notificationFacade.findCandidates(NOW, 100L, 100)).thenReturn(List.of());
    doThrow(new IllegalStateException("DB 처리 실패"))
        .when(notificationFacade)
        .createReminder(candidates.getFirst());

    // when
    scheduler.processReminders();

    // then
    InOrder order = inOrder(notificationFacade);
    order.verify(notificationFacade).findCandidates(null, null, 100);
    order.verify(notificationFacade).createReminder(candidates.getFirst());
    order.verify(notificationFacade).createReminder(candidates.getLast());
    order.verify(notificationFacade).findCandidates(NOW, 100L, 100);
  }

  @Test
  @DisplayName("이미 생성된 예약은 다시 회원 잠금과 알림 생성 흐름을 실행하지 않는다")
  void skipsExistingReminder() {
    // given
    NotificationScheduler scheduler =
        new NotificationScheduler(notificationFacade, notificationService, notificationPushService);
    ReminderCandidate candidate =
        new ReminderCandidate(1L, "user-id", "학습", NOW, NOW.minusHours(1));
    when(notificationFacade.findCandidates(null, null, 100)).thenReturn(List.of(candidate));
    when(notificationService.existsReminder(candidate.userId(), candidate.todoId(), NOW))
        .thenReturn(true);

    // when
    scheduler.processReminders();

    // then
    verify(notificationFacade, never()).createReminder(candidate);
    verify(notificationPushService).clearExpiredRegistrations(100);
    verifyNoMoreInteractions(notificationPushService);
  }

  @Test
  @DisplayName("세 배치 처리 후 다음 실행에서 마지막 예약 커서부터 이어서 처리한다")
  void resumesAfterReminderBatchLimit() {
    // given
    NotificationScheduler scheduler =
        new NotificationScheduler(notificationFacade, notificationService, notificationPushService);
    List<ReminderCandidate> first = candidates(1L);
    List<ReminderCandidate> second = candidates(101L);
    List<ReminderCandidate> third = candidates(201L);
    ReminderCandidate last = new ReminderCandidate(301L, "user-id", "학습", NOW, NOW.minusHours(1));
    when(notificationFacade.findCandidates(null, null, 100)).thenReturn(first);
    when(notificationFacade.findCandidates(NOW, 100L, 100)).thenReturn(second);
    when(notificationFacade.findCandidates(NOW, 200L, 100)).thenReturn(third);
    AtomicBoolean nextRunStarted = new AtomicBoolean();
    when(notificationFacade.findCandidates(NOW, 300L, 100))
        .thenAnswer(
            invocation -> {
              assertThat(nextRunStarted.get()).isTrue();
              return List.of(last);
            });

    // when
    scheduler.processReminders();
    nextRunStarted.set(true);
    scheduler.processReminders();

    // then
    InOrder order = inOrder(notificationFacade);
    order.verify(notificationFacade).findCandidates(null, null, 100);
    order.verify(notificationFacade).findCandidates(NOW, 100L, 100);
    order.verify(notificationFacade).findCandidates(NOW, 200L, 100);
    order.verify(notificationFacade).findCandidates(NOW, 300L, 100);
    order.verify(notificationFacade).createReminder(last);
    verify(notificationFacade, times(1)).findCandidates(null, null, 100);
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
    verify(notificationPushService).clearExpiredRegistrations(100);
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

  @Test
  @DisplayName("알림 전용 스케줄러가 작업 중이어도 기존 기본 스케줄러는 독립적으로 실행한다")
  void keepsDefaultScheduler() {
    // given
    ApplicationContextRunner runner =
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
            .withUserConfiguration(NotificationPushConfig.class, SchedulingTestConfig.class);

    CountDownLatch notificationStarted = new CountDownLatch(1);
    CountDownLatch releaseNotification = new CountDownLatch(1);
    CountDownLatch defaultExecuted = new CountDownLatch(1);

    // when
    runner.run(
        context -> {
          assertThat(context).hasNotFailed();

          TaskScheduler defaultScheduler = context.getBean("taskScheduler", TaskScheduler.class);
          ThreadPoolTaskScheduler notificationScheduler =
              context.getBean("notificationTaskScheduler", ThreadPoolTaskScheduler.class);

          try {
            notificationScheduler.schedule(
                () -> {
                  notificationStarted.countDown();
                  try {
                    releaseNotification.await();
                  } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                  }
                },
                Instant.now());

            assertThat(notificationStarted.await(5, TimeUnit.SECONDS)).isTrue();

            defaultScheduler.schedule(defaultExecuted::countDown, Instant.now());

            // then
            assertThat(context.getBean(TaskScheduler.class)).isSameAs(defaultScheduler);
            assertThat(notificationScheduler).isNotSameAs(defaultScheduler);
            assertThat(notificationScheduler.getScheduledThreadPoolExecutor().getCorePoolSize())
                .isEqualTo(1);
            assertThat(defaultExecuted.await(5, TimeUnit.SECONDS)).isTrue();
          } finally {
            // 검증 실패 시에도 대기 중인 작업을 해제하여 테스트 종료를 보장한다.
            releaseNotification.countDown();
          }
        });
  }

  @Test
  @DisplayName("예약 처리와 만료 정리 모두 동일한 알림 전용 스케줄러를 사용한다")
  void routesBothJobsToNotificationScheduler() throws NoSuchMethodException {
    // when
    Scheduled processSchedule =
        NotificationScheduler.class.getMethod("processReminders").getAnnotation(Scheduled.class);
    Scheduled cleanupSchedule =
        NotificationScheduler.class
            .getMethod("cleanExpiredNotifications")
            .getAnnotation(Scheduled.class);

    // then
    assertThat(processSchedule.scheduler()).isEqualTo("notificationTaskScheduler");
    assertThat(cleanupSchedule.scheduler()).isEqualTo("notificationTaskScheduler");
  }

  @TestConfiguration(proxyBeanMethods = false)
  @EnableScheduling
  static class SchedulingTestConfig {}

  private static List<ReminderCandidate> candidates(long firstId) {
    List<ReminderCandidate> candidates = new ArrayList<>();
    for (long id = firstId; id < firstId + 100; id++) {
      candidates.add(new ReminderCandidate(id, "user-id", "학습", NOW, NOW.minusHours(1)));
    }
    return candidates;
  }

  @Test
  @DisplayName("서버 시작 직후 남아 있는 만료 알림과 푸시 등록을 배치 단위로 정리한다")
  void cleansExpiredDataAfterStartup() {
    // given
    NotificationScheduler scheduler =
        new NotificationScheduler(notificationFacade, notificationService, notificationPushService);
    when(notificationFacade.findCandidates(null, null, 100)).thenReturn(List.of());
    when(notificationService.deleteExpiredBatch(100)).thenReturn(100, 0);
    when(notificationPushService.clearExpiredRegistrations(100)).thenReturn(100, 0);

    // when
    scheduler.processReminders();
    scheduler.processReminders();
    scheduler.processReminders();

    // then
    verify(notificationService, times(2)).deleteExpiredBatch(100);
    verify(notificationPushService, times(2)).clearExpiredRegistrations(100);
  }

  @Test
  @DisplayName("서버 시작 후 만료 알림 정리가 실패해도 푸시 등록 정리는 독립적으로 수행한다")
  void retriesStartupCleanupAfterFailure() {
    // given
    NotificationScheduler scheduler =
        new NotificationScheduler(notificationFacade, notificationService, notificationPushService);
    when(notificationFacade.findCandidates(null, null, 100)).thenReturn(List.of());
    when(notificationService.deleteExpiredBatch(100))
        .thenThrow(new IllegalStateException("만료 알림 정리 실패"))
        .thenReturn(0);
    when(notificationPushService.clearExpiredRegistrations(100)).thenReturn(0);

    // when
    scheduler.processReminders();
    scheduler.processReminders();

    // then
    verify(notificationService, times(2)).deleteExpiredBatch(100);
    verify(notificationPushService).clearExpiredRegistrations(100);
  }

  @Test
  @DisplayName("서버 시작 후 푸시 등록 정리가 실패해도 만료 알림 정리는 독립적으로 완료한다")
  void retriesStartupRegistrationCleanupAfterFailure() {
    // given
    NotificationScheduler scheduler =
        new NotificationScheduler(notificationFacade, notificationService, notificationPushService);
    when(notificationFacade.findCandidates(null, null, 100)).thenReturn(List.of());
    when(notificationService.deleteExpiredBatch(100)).thenReturn(0);
    when(notificationPushService.clearExpiredRegistrations(100))
        .thenThrow(new IllegalStateException("만료 푸시 등록 정리 실패"))
        .thenReturn(0);

    // when
    scheduler.processReminders();
    scheduler.processReminders();

    // then
    verify(notificationService).deleteExpiredBatch(100);
    verify(notificationPushService, times(2)).clearExpiredRegistrations(100);
  }
}
