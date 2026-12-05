package com.tomo.notification.service;

import com.tomo.todo.service.TodoReminderQueryService.ReminderCandidate;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 예약 알림 생성과 만료 알림 정리 작업을 실행한다. */
@Component
public class NotificationScheduler {
  private static final Logger LOG = LoggerFactory.getLogger(NotificationScheduler.class);
  private static final int BATCH_SIZE = 100;
  private static final int MAX_CLEANUP_BATCHES = 10;
  private final NotificationFacade notificationFacade;
  private final NotificationService notificationService;
  private final NotificationPushService notificationPushService;
  private LocalDateTime afterAt;
  private Long afterId;
  private boolean cleanupPending;
  private boolean registrationCleanupPending;

  /**
   * 예약 처리 Facade와 알림 저장 서비스를 주입받는다.
   *
   * @param notificationFacade 예약 처리 Facade
   * @param notificationService 만료 알림 삭제 서비스
   * @param notificationPushService 커밋 이후 푸시 전달 및 등록 정보 정리 서비스
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public NotificationScheduler(
      NotificationFacade notificationFacade,
      NotificationService notificationService,
      NotificationPushService notificationPushService) {
    this.notificationFacade = notificationFacade;
    this.notificationService = notificationService;
    this.notificationPushService = notificationPushService;
  }

  /** 10초 간격으로 후보를 조회하고 각각 재검증한다. */
  @Scheduled(fixedDelay = 10000)
  public synchronized void processReminders() {
    try {
      List<ReminderCandidate> candidates =
          notificationFacade.findCandidates(afterAt, afterId, BATCH_SIZE);
      for (ReminderCandidate candidate : candidates) {
        try {
          // Facade 트랜잭션이 정상 커밋되고 반환된 작업만 외부 발송 실행 풀에 전달한다.
          notificationFacade.createReminder(candidate).ifPresent(notificationPushService::submit);
        } catch (RuntimeException exception) {
          LOG.error("To-do 예약 알림 처리 실패. todoId={}", candidate.todoId(), exception);
        }
        afterAt = candidate.reminderAt();
        afterId = candidate.todoId();
      }
      if (candidates.size() < BATCH_SIZE) {
        afterAt = null;
        afterId = null;
      }
    } catch (RuntimeException exception) {
      LOG.error("예약 알림 후보 조회 실패", exception);
    } finally {
      // 후보 조회 실패와 만료 정리 실패는 서로 영향을 주지 않는다.
      if (cleanupPending) {
        cleanExpiredBatch();
      }
      if (registrationCleanupPending) {
        cleanExpiredRegistrationBatch();
      }
    }
  }

  /** 매일 UTC 04시에 만료 알림 및 만료 세션의 푸시 등록 정리를 시작한다. */
  @Scheduled(cron = "0 0 4 * * *", zone = "UTC")
  public synchronized void cleanExpiredNotifications() {
    cleanupPending = true;
    registrationCleanupPending = true;
    for (int batch = 0; batch < MAX_CLEANUP_BATCHES && cleanupPending; batch++) {
      if (!cleanExpiredBatch()) {
        break;
      }
    }
    for (int batch = 0; batch < MAX_CLEANUP_BATCHES && registrationCleanupPending; batch++) {
      if (!cleanExpiredRegistrationBatch()) {
        break;
      }
    }
  }

  private boolean cleanExpiredBatch() {
    try {
      cleanupPending = notificationService.deleteExpiredBatch(BATCH_SIZE) == BATCH_SIZE;
      return true;
    } catch (RuntimeException exception) {
      LOG.error("만료 알림 정리 실패", exception);
      return false;
    }
  }

  private boolean cleanExpiredRegistrationBatch() {
    try {
      registrationCleanupPending =
          notificationPushService.clearExpiredRegistrations(BATCH_SIZE) == BATCH_SIZE;
      return true;
    } catch (RuntimeException exception) {
      LOG.error("만료 푸시 등록 정리 실패. type={}", exception.getClass().getSimpleName());
      return false;
    }
  }
}
