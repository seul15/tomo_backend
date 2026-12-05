package com.tomo.notification.service;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.notification.entity.Notification;
import com.tomo.notification.entity.NotificationType;
import com.tomo.notification.exception.NotificationErrorCode;
import com.tomo.notification.repository.NotificationRepository;
import com.tomo.notification.service.model.NotificationListResult;
import com.tomo.notification.service.model.NotificationListResult.NotificationItemResult;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 알림 조회·읽음·예약 생성·삭제를 수행한다. */
@Service
public class NotificationService {
  /** 기본 페이지 번호. */
  public static final int DEFAULT_PAGE = 0;

  /** 기본 페이지 크기. */
  public static final int DEFAULT_SIZE = 20;

  /** 최대 페이지 크기. */
  public static final int MAX_SIZE = 100;

  private static final int RETENTION_DAYS = 30;
  private final NotificationRepository repository;
  private final ActiveUserWriteLock activeUserWriteLock;
  private final Clock clock;

  /**
   * 저장소, 공통 사용자 잠금과 시계를 주입받는다.
   *
   * @param repository 알림 저장소
   * @param activeUserWriteLock 사용자 행 잠금 계약
   * @param clock UTC 기준 시계
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public NotificationService(
      NotificationRepository repository, ActiveUserWriteLock activeUserWriteLock, Clock clock) {
    this.repository = repository;
    this.activeUserWriteLock = activeUserWriteLock;
    this.clock = clock;
  }

  /**
   * 유효한 알림 목록을 조회하고 집중 노출 제한 정보와 함께 반환한다.
   *
   * @param userId 인증된 사용자 ID
   * @param type 유형 필터
   * @param read 읽음 필터
   * @param page 페이지 번호
   * @param size 페이지 크기
   * @param now UTC 조회 기준 시각
   * @param suppressTodoNotification 집중 상태에 따른 노출 제한
   * @return 알림 페이지
   * @see #validateListQuery(String, int, int)
   */
  @Transactional(readOnly = true)
  public NotificationListResult getNotifications(
      String userId,
      NotificationType type,
      Boolean read,
      int page,
      int size,
      LocalDateTime now,
      boolean suppressTodoNotification) {
    Page<Notification> result =
        repository.findNotifications(userId, type, read, now, PageRequest.of(page, size));
    return new NotificationListResult(
        result.getContent().stream().map(NotificationItemResult::from).toList(),
        page,
        size,
        result.getTotalElements(),
        suppressTodoNotification);
  }

  /**
   * 인증 정보 및 페이지 범위를 검증한다.
   *
   * @param userId 인증된 사용자 ID
   * @param page 페이지 번호
   * @param size 페이지 크기
   * @throws BusinessException 유효하지 않은 인증 또는 페이지 조건
   */
  public static void validateListQuery(String userId, int page, int size) {
    if (userId == null || userId.isBlank()) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
    if (page < 0 || size <= 0 || size > MAX_SIZE || (long) page * size > Integer.MAX_VALUE) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  /**
   * 본인 알림을 읽음 처리한다. 이미 읽었다면 최초 읽음 시각을 유지한다.
   *
   * @param userId 인증된 사용자 ID
   * @param notificationId 알림 ID
   * @throws BusinessException ID, 회원 상태, 소유권, 만료 조건 위반 또는 DB 잠금 경합
   */
  @Transactional
  public void markRead(String userId, Long notificationId) {
    if (notificationId == null || notificationId <= 0) {
      throw new BusinessException(NotificationErrorCode.INVALID_NOTIFICATION_ID);
    }
    try {
      activeUserWriteLock.requireActiveUser(userId);
      Optional<Notification> owned = repository.findOwnedForUpdate(notificationId, userId);
      LocalDateTime now = now();
      if (owned.isEmpty()) {
        if (repository.existsByIdAndExpiresAtAfter(notificationId, now)) {
          throw new BusinessException(NotificationErrorCode.NOTIFICATION_READ_FORBIDDEN);
        }
        throw new BusinessException(NotificationErrorCode.NOTIFICATION_NOT_FOUND);
      }
      Notification notification = owned.orElseThrow();
      if (!notification.getExpiresAt().isAfter(now)) {
        throw new BusinessException(NotificationErrorCode.NOTIFICATION_NOT_FOUND);
      }
      if (notification.getReadAt() == null
          && repository.markRead(notificationId, userId, now) != 1) {
        throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
      }
    } catch (PessimisticLockingFailureException exception) {
      throw new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT);
    }
  }

  /**
   * 사용자 행 잠금 아래 본인의 모든 유효한 미확인 알림을 읽음 처리한다.
   *
   * @param userId 인증된 사용자 ID
   * @throws BusinessException 회원 상태가 유효하지 않거나 DB 잠금 경합이 발생한 경우
   */
  @Transactional
  public void markAllRead(String userId) {
    try {
      activeUserWriteLock.requireActiveUser(userId);
      repository.markAllRead(userId, now());
    } catch (PessimisticLockingFailureException exception) {
      throw new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT);
    }
  }

  /**
   * 동일한 사용자와 To-do 및 예약 시각의 알림이 이미 생성되었는지 확인한다.
   *
   * <p>예약 후보의 사전 제외에 사용하며, 생성 트랜잭션의 잠금과 중복 검증을 대체하지 않는다.
   *
   * @param userId 사용자 ID
   * @param todoId To-do ID
   * @param scheduledFor UTC 예약 시각
   * @return 동일 예약의 기존 알림이 존재하면 true
   */
  @Transactional(readOnly = true)
  public boolean existsReminder(String userId, Long todoId, LocalDateTime scheduledFor) {
    return repository.existsByUserIdAndTodoIdAndScheduledFor(userId, todoId, scheduledFor);
  }

  /**
   * 사용자 행 잠금 아래 동일 예약의 알림을 한 번만 저장한다.
   *
   * @param userId 사용자 ID
   * @param todoId To-do ID
   * @param todoTitle 현재 To-do 제목
   * @param scheduledFor UTC 예약 시각
   * @param now UTC 생성 시각
   * @return 새로 생성한 알림 ID. 기존 예약이면 빈 Optional
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<Long> createReminder(
      String userId, Long todoId, String todoTitle, LocalDateTime scheduledFor, LocalDateTime now) {
    if (existsReminder(userId, todoId, scheduledFor)) {
      return Optional.empty();
    }
    Notification notification =
        repository.saveAndFlush(
            new Notification(
                userId,
                NotificationType.TODO_REMINDER,
                "To-do 알림",
                todoTitle + " 예정 시간입니다.",
                todoId,
                scheduledFor,
                now,
                now.plusDays(RETENTION_DAYS)));
    return Optional.of(notification.getId());
  }

  /**
   * 탈퇴 트랜잭션에서 관련 알림을 물리 삭제한다.
   *
   * @param userId 탈퇴 회원 ID
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void deleteAllByUserId(String userId) {
    repository.deleteAllByUserId(userId);
  }

  /**
   * 만료 알림을 짧은 트랜잭션 단위로 삭제한다.
   *
   * @param limit 최대 건수
   * @return 삭제 행 수
   */
  @Transactional
  public int deleteExpiredBatch(int limit) {
    return repository.deleteExpiredBatch(now(), limit);
  }

  /**
   * DB의 마이크로초 정밀도와 일치하도록 현재 시각을 절삭한다.
   *
   * @return 마이크로초 단위의 UTC 기준 시각
   */
  private LocalDateTime now() {
    return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
  }

  /**
   * 발송 직전 본인의 미확인·미만료 예약 알림이 여전히 존재하는지 확인한다.
   *
   * @param userId 사용자 ID
   * @param notificationId 알림 ID
   * @param todoId 예약 To-do ID
   * @param scheduledFor 예약 시각(UTC)
   * @param now 조회 시각(UTC)
   * @return 발송할 수 있는 동일 예약 알림이 존재하면 true
   */
  @Transactional(readOnly = true)
  public boolean isUnreadReminder(
      String userId,
      Long notificationId,
      Long todoId,
      LocalDateTime scheduledFor,
      LocalDateTime now) {
    return repository
        .findById(notificationId)
        .filter(notification -> userId.equals(notification.getUserId()))
        .filter(notification -> notification.getType() == NotificationType.TODO_REMINDER)
        .filter(
            notification ->
                todoId.equals(notification.getTodoId())
                    && scheduledFor.equals(notification.getScheduledFor()))
        .filter(
            notification ->
                notification.getReadAt() == null && notification.getExpiresAt().isAfter(now))
        .isPresent();
  }
}
