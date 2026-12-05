package com.tomo.notification.service;

import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.focus.service.FocusNotificationQueryService;
import com.tomo.notification.entity.NotificationType;
import com.tomo.notification.service.NotificationSettingsAccessService.Settings;
import com.tomo.notification.service.model.NotificationListResult;
import com.tomo.todo.service.TodoReminderQueryService;
import com.tomo.todo.service.TodoReminderQueryService.ReminderCandidate;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 알림과 To-do·집중·수신 설정 간 업무 흐름을 조정한다. */
@Service
public class NotificationFacade implements NotificationWithdrawalService {
  static final int GRACE_MINUTES = 5;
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
   * @return 새로 생성한 푸시 작업. DB에만 저장되거나 생성되지 않은 경우 빈 Optional
   */
  @Transactional
  public Optional<PushRequest> createReminder(ReminderCandidate candidate) {
    if (!activeUserWriteLock.lockExistingUser(candidate.userId())) {
      return Optional.empty();
    }
    LocalDateTime now = now();
    return findCurrentReminder(candidate, now).flatMap(current -> createReminder(current, now));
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

  /**
   * 커밋된 예약 알림의 발송 조건을 최신 DB 상태로 다시 확인한다. 조회만 수행하며 집중 세션의 접속 시각이나 예약 상태를 변경하지 않는다.
   *
   * @param request 생성 당시 예약 스냅샷
   * @return 아직 미확인·미만료 상태이며 예약과 수신 조건이 유효하면 true
   */
  @Transactional(readOnly = true)
  public boolean isPushEligible(PushRequest request) {
    LocalDateTime now = now();
    ReminderCandidate candidate = request.candidate();
    if (!request.validUntil().isAfter(now)
        || !notificationService.isUnreadReminder(
            candidate.userId(),
            request.notificationId(),
            candidate.todoId(),
            candidate.reminderAt(),
            now)) {
      return false;
    }
    return findCurrentReminder(candidate, now)
        .filter(
            current -> {
              Settings settings =
                  settingsService.getReminderSettings(current.userId(), current.reminderAt());
              return settings.notificationEnabled() && canPush(current, settings, now);
            })
        .isPresent();
  }

  private Optional<PushRequest> createReminder(ReminderCandidate current, LocalDateTime now) {
    Settings settings = settingsService.getReminderSettings(current.userId(), current.reminderAt());
    if (!settings.notificationEnabled()) {
      return Optional.empty();
    }
    return notificationService
        .createReminder(
            current.userId(), current.todoId(), current.title(), current.reminderAt(), now)
        // 집중 중 생성한 알림은 목록에만 남기고 나중에 푸시하지 않는다.
        .filter(id -> canPush(current, settings, now))
        .map(id -> new PushRequest(id, current, current.reminderAt().plusMinutes(GRACE_MINUTES)));
  }

  private Optional<ReminderCandidate> findCurrentReminder(
      ReminderCandidate candidate, LocalDateTime now) {
    return todoReminderQueryService
        .findEligibleReminder(
            candidate.userId(), candidate.todoId(), now.minusMinutes(GRACE_MINUTES), now)
        .filter(current -> current.reminderAt().equals(candidate.reminderAt()))
        .filter(current -> current.activatedAt().equals(candidate.activatedAt()));
  }

  private boolean canPush(ReminderCandidate candidate, Settings settings, LocalDateTime now) {
    return settings.pushEnabled()
        && candidate.reminderAt().plusMinutes(GRACE_MINUTES).isAfter(now)
        && !focusNotificationQueryService.suppressTodoNotification(candidate.userId(), now);
  }

  private LocalDateTime now() {
    return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
  }

  /**
   * 커밋 이후 발송할 예약 알림의 불변 정보.
   *
   * @param notificationId 생성된 알림 ID
   * @param candidate 생성 당시 예약 스냅샷
   * @param validUntil 푸시의 UTC 유효기간 상한
   */
  public record PushRequest(
      Long notificationId, ReminderCandidate candidate, LocalDateTime validUntil) {}
}
