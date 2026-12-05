package com.tomo.notification.service;

import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.focus.service.FocusNotificationQueryService;
import com.tomo.notification.entity.NotificationType;
import com.tomo.notification.service.model.NotificationListResult;
import com.tomo.todo.service.TodoReminderQueryService;
import com.tomo.todo.service.TodoReminderQueryService.ReminderCandidate;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 알림과 To-do·집중·수신 설정 간 업무 흐름을 조정한다. */
@Service
public class NotificationFacade implements NotificationWithdrawalService {
  private static final int GRACE_MINUTES = 5;
  private final NotificationService notificationService;
  private final NotificationSettingsService settingsService;
  private final TodoReminderQueryService todoReminderQueryService;
  private final FocusNotificationQueryService focusNotificationQueryService;
  private final ActiveUserWriteLock activeUserWriteLock;
  private final Clock clock;

  /**
   * 알림 관련 서비스와 기존 도메인의 공개 계약을 주입받는다.
   *
   * @param notificationService 알림 서비스
   * @param settingsService 수신 설정 서비스
   * @param todoReminderQueryService To-do 예약 조회 계약
   * @param focusNotificationQueryService 읽기 전용 집중 상태 조회 계약
   * @param activeUserWriteLock 사용자 행 잠금 계약
   * @param clock UTC 기준 시계
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Spring이 관리하는 빈과 공개 서비스 계약을 공유 의존성으로 주입받는다.")
  public NotificationFacade(
      NotificationService notificationService,
      NotificationSettingsService settingsService,
      TodoReminderQueryService todoReminderQueryService,
      FocusNotificationQueryService focusNotificationQueryService,
      ActiveUserWriteLock activeUserWriteLock,
      Clock clock) {
    this.notificationService = notificationService;
    this.settingsService = settingsService;
    this.todoReminderQueryService = todoReminderQueryService;
    this.focusNotificationQueryService = focusNotificationQueryService;
    this.activeUserWriteLock = activeUserWriteLock;
    this.clock = clock;
  }

  /**
   * 본인 알림 목록과 읽기 전용 집중 상태를 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param type 유형 필터
   * @param read 읽음 필터
   * @param page 페이지 번호
   * @param size 페이지 크기
   * @return 알림 목록과 즉시 노출 제한 여부
   */
  @Transactional(readOnly = true)
  public NotificationListResult getNotifications(
      String userId, NotificationType type, Boolean read, int page, int size) {
    NotificationService.validateListQuery(userId, page, size);
    LocalDateTime now = now();
    return notificationService.getNotifications(
        userId,
        type,
        read,
        page,
        size,
        now,
        focusNotificationQueryService.suppressTodoNotification(userId, now));
  }

  /**
   * 최근 5분 이내 후보를 키셋 순서로 조회한다. 쓰기 잠금을 잡지 않는다.
   *
   * @param afterAt 직전 예약 시각. 최초 조회는 null
   * @param afterId 직전 To-do ID. 최초 조회는 null
   * @param limit 조회 최대 건수
   * @return 예약 후보 목록
   */
  public List<ReminderCandidate> findCandidates(LocalDateTime afterAt, Long afterId, int limit) {
    LocalDateTime now = now();
    return todoReminderQueryService.findReminderCandidates(
        now.minusMinutes(GRACE_MINUTES), now, afterAt, afterId, limit);
  }

  /**
   * 한 예약 후보를 독립 트랜잭션으로 재검증하고 알림을 생성한다.
   *
   * <p>회원 잠금 전에 To-do나 설정을 조회하지 않아 이전 스냅샷을 사용하지 않는다.
   *
   * @param candidate 예약 후보
   */
  @Transactional
  public void createReminder(ReminderCandidate candidate) {
    if (!activeUserWriteLock.lockExistingUser(candidate.userId())) {
      return;
    }
    LocalDateTime now = now();
    todoReminderQueryService
        .findEligibleReminder(
            candidate.userId(), candidate.todoId(), now.minusMinutes(GRACE_MINUTES), now)
        .filter(
            current ->
                current.reminderAt().equals(candidate.reminderAt())
                    && current.activatedAt().equals(candidate.activatedAt()))
        .filter(
            current -> settingsService.isEnabledForReminder(current.userId(), current.reminderAt()))
        .ifPresent(
            current ->
                notificationService.createReminder(
                    current.userId(),
                    current.todoId(),
                    current.title(),
                    current.reminderAt(),
                    now));
  }

  /**
   * 탈퇴 트랜잭션에서 To-do FK를 가진 알림과 설정을 삭제한다.
   *
   * @param userId 탈퇴 사용자 ID
   */
  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void deleteAllByUserId(String userId) {
    notificationService.deleteAllByUserId(userId);
    settingsService.deleteAllByUserId(userId);
  }

  private LocalDateTime now() {
    return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
  }
}
