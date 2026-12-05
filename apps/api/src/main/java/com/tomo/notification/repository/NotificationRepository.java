package com.tomo.notification.repository;

import com.tomo.notification.entity.Notification;
import com.tomo.notification.entity.NotificationType;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 사용자별 알림의 조회·읽음·만료 삭제를 수행한다. */
public interface NotificationRepository extends JpaRepository<Notification, Long> {
  /**
   * 본인의 유효한 알림을 유형·읽음 조건으로 조회한다.
   *
   * @param userId 사용자 ID
   * @param type 알림 유형. null이면 전체
   * @param read 읽음 여부. null이면 전체
   * @param now UTC 조회 기준 시각
   * @param pageable 페이지 조건
   * @return 알림 페이지
   */
  @Query(
      "select n from Notification n where n.userId = :userId and n.expiresAt > :now "
          + "and (:type is null or n.type = :type) "
          + "and (:read is null or (:read = true and n.readAt is not null) "
          + "or (:read = false and n.readAt is null)) "
          + "order by n.createdAt desc, n.id desc")
  Page<Notification> findNotifications(
      @Param("userId") String userId,
      @Param("type") NotificationType type,
      @Param("read") Boolean read,
      @Param("now") LocalDateTime now,
      Pageable pageable);

  /**
   * 본인의 알림을 쓰기 잠금으로 조회한다. 사용자 행 잠금이 선행되어야 한다.
   *
   * @param id 알림 ID
   * @param userId 사용자 ID
   * @return 잠금 조회된 알림
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select n from Notification n where n.id = :id and n.userId = :userId")
  Optional<Notification> findOwnedForUpdate(@Param("id") Long id, @Param("userId") String userId);

  /**
   * 해당 ID의 유효한 알림이 존재하는지 확인한다. 접근 권한 오류 구분에만 사용한다.
   *
   * @param id 알림 ID
   * @param now UTC 조회 기준 시각
   * @return 유효한 알림 존재 여부
   */
  boolean existsByIdAndExpiresAtAfter(Long id, LocalDateTime now);

  /**
   * 동일 예약 알림 존재 여부를 확인한다.
   *
   * @param userId 사용자 ID
   * @param todoId To-do ID
   * @param scheduledFor UTC 예약 시각
   * @return 기존 알림 존재 여부
   */
  boolean existsByUserIdAndTodoIdAndScheduledFor(
      String userId, Long todoId, LocalDateTime scheduledFor);

  /**
   * 유효한 미확인 알림의 최초 읽음 시각을 기록한다.
   *
   * @param id 알림 ID
   * @param userId 사용자 ID
   * @param now UTC 처리 기준 시각
   * @return 변경 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update Notification n set n.readAt = case when n.createdAt > :now then n.createdAt else :now end "
          + "where n.id = :id and n.userId = :userId and n.readAt is null and n.expiresAt > :now")
  int markRead(
      @Param("id") Long id, @Param("userId") String userId, @Param("now") LocalDateTime now);

  /**
   * 본인의 모든 유효한 미확인 알림에 최초 읽음 시각을 기록한다.
   *
   * @param userId 사용자 ID
   * @param now UTC 처리 기준 시각
   * @return 변경 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update Notification n set n.readAt = case when n.createdAt > :now then n.createdAt else :now end "
          + "where n.userId = :userId and n.readAt is null and n.expiresAt > :now")
  int markAllRead(@Param("userId") String userId, @Param("now") LocalDateTime now);

  /**
   * 회원 탈퇴에서 해당 회원의 모든 알림을 삭제한다.
   *
   * @param userId 사용자 ID
   * @return 삭제 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("delete from Notification n where n.userId = :userId")
  int deleteAllByUserId(@Param("userId") String userId);

  /**
   * 만료 알림을 작은 단위로 물리 삭제한다. MySQL 단일 테이블 DELETE를 사용한다.
   *
   * @param now UTC 만료 기준
   * @param limit 최대 삭제 건수
   * @return 삭제 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      value =
          "delete from notifications where expires_at <= :now "
              + "order by expires_at, notification_id limit :limit",
      nativeQuery = true)
  int deleteExpiredBatch(@Param("now") LocalDateTime now, @Param("limit") int limit);
}
