package com.tomo.focus.repository;

import com.tomo.focus.entity.FocusSessionOutbox;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 집중 세션 Redis 동기화 Outbox 저장소. */
public interface FocusSessionOutboxRepository extends JpaRepository<FocusSessionOutbox, Long> {
  /**
   * 사용자 행 잠금을 먼저 획득하기 위한 잠금 없는 payload 조회.
   *
   * @param id Outbox ID
   * @return payload JSON
   */
  @Query("select o.payload from FocusSessionOutbox o where o.id = :id")
  Optional<String> findPayloadById(@Param("id") Long id);

  /**
   * 선점한 Outbox 행을 배타 잠금으로 조회한다.
   *
   * @param id Outbox ID
   * @return 잠금 조회된 Outbox 작업
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select o from FocusSessionOutbox o where o.id = :id")
  Optional<FocusSessionOutbox> findByIdForUpdate(@Param("id") Long id);

  /**
   * 처리 가능성이 있는 Outbox 식별자를 생성 순으로 가져온다.
   *
   * @param now 현재 시각(UTC)
   * @param pageable 배치 제한
   * @return 처리 후보 Outbox ID
   */
  @Query(
      value =
          "select outbox_id from focus_session_outbox "
              + "where (status = 'PENDING' and next_retry_at <= :now) "
              + "or (status = 'PROCESSING' and lease_until <= :now) "
              + "order by outbox_id",
      nativeQuery = true)
  List<Long> findClaimableIds(@Param("now") LocalDateTime now, Pageable pageable);

  /**
   * 처리 가능 상태인 Outbox를 원자적으로 선점한다.
   *
   * @param id Outbox ID
   * @param claimToken 선점 토큰
   * @param leaseUntil 선점 만료 시각
   * @param now 현재 시각(UTC)
   * @return 선점에 성공하면 1
   */
  @Modifying
  @Query(
      value =
          "update focus_session_outbox set status = 'PROCESSING', claim_token = :claimToken, "
              + "lease_until = :leaseUntil, updated_at = :now "
              + "where outbox_id = :id and ((status = 'PENDING' and next_retry_at <= :now) "
              + "or (status = 'PROCESSING' and lease_until <= :now))",
      nativeQuery = true)
  int claim(
      @Param("id") Long id,
      @Param("claimToken") String claimToken,
      @Param("leaseUntil") LocalDateTime leaseUntil,
      @Param("now") LocalDateTime now);

  /**
   * 현재 선점 토큰을 가진 작업의 실패 및 재시도 시각을 기록한다.
   *
   * @param id Outbox ID
   * @param claimToken 선점 토큰
   * @param retryCount 증가한 재시도 수
   * @param status PENDING 또는 FAILED
   * @param nextRetryAt 다음 시도 시각
   * @param error 오류 정보
   * @param now 갱신 시각
   * @return 처리한 행 수
   */
  @Modifying
  @Query(
      value =
          "update focus_session_outbox set status = :status, retry_count = :retryCount, "
              + "next_retry_at = :nextRetryAt, updated_at = :now, claim_token = null, "
              + "lease_until = null, last_error = :error "
              + "where outbox_id = :id and claim_token = :claimToken",
      nativeQuery = true)
  int recordFailure(
      @Param("id") Long id,
      @Param("claimToken") String claimToken,
      @Param("retryCount") int retryCount,
      @Param("status") String status,
      @Param("nextRetryAt") LocalDateTime nextRetryAt,
      @Param("error") String error,
      @Param("now") LocalDateTime now);

  /**
   * 현재 선점 토큰을 가진 Outbox 작업을 완료 처리한다.
   *
   * @param id Outbox ID
   * @param claimToken 선점 토큰
   * @param now 완료 시각(UTC)
   * @return 처리한 행 수
   */
  @Modifying
  @Query(
      value =
          "update focus_session_outbox set status = 'COMPLETED', processed_at = :now, "
              + "updated_at = :now, claim_token = null, lease_until = null, last_error = null "
              + "where outbox_id = :id and claim_token = :claimToken",
      nativeQuery = true)
  int markCompleted(
      @Param("id") Long id,
      @Param("claimToken") String claimToken,
      @Param("now") LocalDateTime now);

  /**
   * 탈퇴 대상 집중 세션의 기존 Redis 동기화 이벤트를 상태와 관계없이 삭제한다.
   *
   * @param sessionIds 삭제 대상 집중 세션 ID 목록
   * @return 삭제된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("delete from FocusSessionOutbox o where o.sessionId in :sessionIds")
  int deleteAllBySessionIds(@Param("sessionIds") List<String> sessionIds);
}
