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
  private LocalDateTime afterAt;
  private Long afterId;
  private boolean cleanupPending;

  /**
   * 예약 처리 Facade와 알림 저장 서비스를 주입받는다.
   *
   * @param notificationFacade 예약 처리 Facade
   * @param notificationService 만료 알림 삭제 서비스
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public NotificationScheduler(
      NotificationFacade notificationFacade, NotificationService notificationService) {
    this.notificationFacade = notificationFacade;
    this.notificationService = notificationService;
  }

  /** 10초 간격으로 후보를 조회하고 각각 재검증한다. */
  @Scheduled(fixedDelay = 10000)
  public synchronized void processReminders() {
    List<ReminderCandidate> candidates =
        notificationFacade.findCandidates(afterAt, afterId, BATCH_SIZE);
    for (ReminderCandidate candidate : candidates) {
      try {
        notificationFacade.createReminder(candidate);
      } catch (RuntimeException exception) {
        LOG.error("To-do 예약 알림 생성 실패. todoId={}", candidate.todoId(), exception);
      }
      // 발송 제외·일시 실패 후보가 계속 첫 페이지를 점유하지 않도록 탐색 위치를 이동한다.
      afterAt = candidate.reminderAt();
      afterId = candidate.todoId();
    }
    if (candidates.size() < BATCH_SIZE) {
      afterAt = null;
      afterId = null;
    }
    // 대량 만료 또는 일시 실패 시 다음 주기에 짧은 단위로 정리를 이어간다.
    if (cleanupPending) {
      cleanExpiredBatch();
    }
  }

  /** 매일 UTC 04시에 만료 정리를 시작한다. */
  @Scheduled(cron = "0 0 4 * * *", zone = "UTC")
  public synchronized void cleanExpiredNotifications() {
    cleanupPending = true;
    for (int batch = 0; batch < MAX_CLEANUP_BATCHES && cleanupPending; batch++) {
      if (!cleanExpiredBatch()) {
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
}
