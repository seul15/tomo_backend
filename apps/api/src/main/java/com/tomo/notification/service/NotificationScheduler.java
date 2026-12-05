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
  private static final int MAX_REMINDER_BATCHES = 3;
  private static final int MAX_CLEANUP_BATCHES = 10;
  private final NotificationFacade notificationFacade;
  private final NotificationService notificationService;
  private final NotificationPushService notificationPushService;
  private LocalDateTime afterAt;
  private Long afterId;
  // 서버 시작 시 이전 실행에서 정리하지 못한 만료 데이터도 확인한다.
  private boolean cleanupPending = true;
  private boolean registrationCleanupPending = true;

  /**
   * 예약 처리 Facade와 알림 저장 서비스를 주입받는다.
   *
   * @param notificationFacade 예약 처리 Facade
   * @param notificationService 기존 예약 확인 및 만료 알림 삭제 서비스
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

  /**
   * 10초 간격으로 예약 후보를 제한된 배치만큼 조회하고 각각 재검증한다.
   *
   * <p>배치 한도에 도달하면 다음 실행에서 커서 이후부터 처리한다. 이미 생성된 예약은 회원 잠금 전에 제외하고, 신규 알림의 트랜잭션이 정상적으로 커밋된 이후에만 푸시
   * 작업을 전달한다.
   *
   * <p>서버 시작 직후에는 이전 실행에서 남은 만료 데이터도 정리한다. 정리가 완료되지 않았거나 실패한 경우 다음 실행에서 이어서 처리한다.
   */
  @Scheduled(fixedDelay = 10000, scheduler = "notificationTaskScheduler")
  public synchronized void processReminders() {
    try {
      for (int batch = 0; batch < MAX_REMINDER_BATCHES; batch++) {
        List<ReminderCandidate> candidates =
            notificationFacade.findCandidates(afterAt, afterId, BATCH_SIZE);
        for (ReminderCandidate candidate : candidates) {
          processCandidate(candidate);
          afterAt = candidate.reminderAt();
          afterId = candidate.todoId();
        }
        if (candidates.size() < BATCH_SIZE) {
          afterAt = null;
          afterId = null;
          break;
        }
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

  /**
   * 기생성 예약을 제외하고 신규 알림을 처리한다. 한 후보의 실패가 다음 후보 처리에 전파되지 않도록 격리한다.
   *
   * @param candidate 처리할 예약 후보
   */
  private void processCandidate(ReminderCandidate candidate) {
    try {
      // 이 사전 조회의 트랜잭션은 종료된 뒤 회원 행을 잠근다. 최종 중복 검증은 생성 흐름에서 유지한다.
      if (!notificationService.existsReminder(
          candidate.userId(), candidate.todoId(), candidate.reminderAt())) {
        notificationFacade.createReminder(candidate).ifPresent(notificationPushService::submit);
      }
    } catch (RuntimeException exception) {
      LOG.error("To-do 예약 알림 처리 실패. todoId={}", candidate.todoId(), exception);
    }
  }

  /** 매일 UTC 04시에 만료 알림 및 만료 세션의 푸시 등록 정리를 시작한다. */
  @Scheduled(cron = "0 0 4 * * *", zone = "UTC", scheduler = "notificationTaskScheduler")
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

  /**
   * 만료 알림을 한 배치 삭제한다. 배치가 가득 찼거나 실패한 경우 다음 정리 시도를 유지한다.
   *
   * @return 이번 배치의 삭제 호출이 정상적으로 끝났으면 true
   */
  private boolean cleanExpiredBatch() {
    try {
      cleanupPending = notificationService.deleteExpiredBatch(BATCH_SIZE) == BATCH_SIZE;
      return true;
    } catch (RuntimeException exception) {
      LOG.error("만료 알림 정리 실패", exception);
      return false;
    }
  }

  /**
   * 만료 세션의 푸시 등록을 한 배치 해제한다. 로그인 세션 자체는 삭제하지 않는다.
   *
   * <p>배치가 가득 찼거나 실패한 경우 다음 정리 시도를 유지한다.
   *
   * @return 이번 배치의 해제 호출이 정상적으로 끝났으면 true
   */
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
