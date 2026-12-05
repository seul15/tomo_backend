package com.tomo.focus.repository;

import com.tomo.focus.entity.FocusSession;
import com.tomo.focus.entity.FocusSessionStatus;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 집중 세션 저장과 조회를 제공한다. */
public interface FocusSessionRepository extends JpaRepository<FocusSession, String> {
  /**
   * 집중 세션 행을 배타 잠금으로 조회한다.
   *
   * @param sessionId 집중 세션 ID
   * @return 잠금 조회된 집중 세션
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select s from FocusSession s where s.id = :sessionId")
  Optional<FocusSession> findByIdForUpdate(@Param("sessionId") String sessionId);

  /**
   * 사용자의 활성 집중 세션 행을 배타 잠금으로 조회한다.
   *
   * @param userId 사용자 식별자
   * @param statuses 활성 상태 목록
   * @return 잠금 조회된 활성 집중 세션 목록
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      "select s from FocusSession s where s.userId = :userId and s.status in :statuses "
          + "order by s.startedAt desc")
  List<FocusSession> findAllByUserIdAndStatusInForUpdate(
      @Param("userId") String userId, @Param("statuses") Collection<FocusSessionStatus> statuses);

  /**
   * 사용자의 기간 내 종료된 집중 세션을 최신 시작 시각 순으로 페이지 조회한다.
   *
   * @param userId 사용자 식별자
   * @param statuses 조회 대상 종료 상태 목록
   * @param startUtc 조회 시작 시각(UTC, 포함)
   * @param endUtcExclusive 조회 종료 시각(UTC, 미포함)
   * @param pageable 페이지 요청 정보
   * @return 기간 내 종료된 집중 세션 페이지
   */
  @Query(
      value =
          "select s from FocusSession s "
              + "where s.userId = :userId "
              + "and s.status in :statuses "
              + "and s.startedAt >= :startUtc "
              + "and s.startedAt < :endUtcExclusive "
              + "order by s.startedAt desc, s.id desc",
      countQuery =
          "select count(s) from FocusSession s "
              + "where s.userId = :userId "
              + "and s.status in :statuses "
              + "and s.startedAt >= :startUtc "
              + "and s.startedAt < :endUtcExclusive")
  Page<FocusSession> findTerminalSessionsInPeriod(
      @Param("userId") String userId,
      @Param("statuses") Collection<FocusSessionStatus> statuses,
      @Param("startUtc") LocalDateTime startUtc,
      @Param("endUtcExclusive") LocalDateTime endUtcExclusive,
      Pageable pageable);

  /**
   * 집중 세션 ID 목록에 연결된 집중 회고 ID와 한 줄 회고 내용을 일괄 조회한다.
   *
   * @param sessionIds 집중 세션 ID 목록
   * @return 세션 ID별 회고 ID와 한 줄 회고 내용 프로젝션 목록
   */
  @Query(
      value =
          "select r.focus_reflections_id as recordId, r.session_id as sessionId, r.note as note "
              + "from focus_reflections r "
              + "where r.session_id in (:sessionIds)",
      nativeQuery = true)
  List<FocusReflectionNoteProjection> findReflectionNotesBySessionIds(
      @Param("sessionIds") Collection<String> sessionIds);

  /**
   * 집중 세션 상태와 수정 시각을 갱신한다.
   *
   * @param sessionId 집중 세션 ID
   * @param status 변경할 상태
   * @param changedAt 상태 변경 시각(UTC)
   * @return 갱신된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update FocusSession s set s.status = :status, s.updatedAt = :changedAt "
          + "where s.id = :sessionId")
  int updateStatus(
      @Param("sessionId") String sessionId,
      @Param("status") FocusSessionStatus status,
      @Param("changedAt") LocalDateTime changedAt);

  /**
   * 정상 처리된 요청의 접속 시각과 이벤트 버전을 갱신한다.
   *
   * @param sessionId 집중 세션 ID
   * @param seenAt 접속 확인 시각(UTC)
   * @return 갱신된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update FocusSession s set s.lastSeenAt = "
          + "case when s.lastSeenAt < :seenAt then :seenAt else s.lastSeenAt end, "
          + "s.eventVersion = s.eventVersion + 1 where s.id = :sessionId")
  int recordSuccessfulContact(
      @Param("sessionId") String sessionId, @Param("seenAt") LocalDateTime seenAt);

  /**
   * 접속 시각을 바꾸지 않고 동기화 이벤트 버전을 증가시킨다.
   *
   * @param sessionId 집중 세션 ID
   * @return 갱신된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update FocusSession s set s.eventVersion = s.eventVersion + 1 where s.id = :sessionId")
  int incrementEventVersion(@Param("sessionId") String sessionId);

  /**
   * 사용자의 활성 집중 세션이 있는지 확인한다.
   *
   * @param userId 사용자 식별자
   * @param statuses 활성 상태 목록
   * @return 활성 집중 세션 존재 여부
   */
  boolean existsByUserIdAndStatusIn(String userId, Collection<FocusSessionStatus> statuses);

  /**
   * 복구 기한이 도래한 활성 세션을 오래된 접속 시각 순으로 배치 조회한다.
   *
   * @param statuses 활성 세션 상태 목록
   * @param cutoff 복구 기한 비교 기준 시각
   * @param pageable 배치 제한
   * @return 만료 정산 후보 세션
   */
  List<FocusSession> findAllByStatusInAndLastSeenAtLessThanEqualOrderByLastSeenAtAsc(
      Collection<FocusSessionStatus> statuses, LocalDateTime cutoff, Pageable pageable);

  /**
   * 종료되지 않은 집중 세션의 To-do 연결을 변경한다.
   *
   * @param sessionId 집중 세션 ID
   * @param userId 세션 소유 사용자 ID
   * @param todoId 연결할 To-do ID
   * @param updatedAt 변경 시각(UTC)
   * @param terminalStatuses 종료 상태 목록
   * @return 변경된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update FocusSession s set s.todoId = :todoId, s.updatedAt = :updatedAt "
          + "where s.id = :sessionId and s.userId = :userId "
          + "and s.status not in :terminalStatuses")
  int updateTodoId(
      @Param("sessionId") String sessionId,
      @Param("userId") String userId,
      @Param("todoId") Long todoId,
      @Param("updatedAt") LocalDateTime updatedAt,
      @Param("terminalStatuses") Collection<FocusSessionStatus> terminalStatuses);

  /**
   * 탈퇴 회원의 집중 세션 ID 목록을 조회한다.
   *
   * @param userId 탈퇴 사용자 ID
   * @return 집중 세션 ID 목록
   */
  @Query("select s.id from FocusSession s where s.userId = :userId")
  List<String> findSessionIdsByUserId(@Param("userId") String userId);

  /**
   * 탈퇴 회원의 모든 집중 세션을 배타 잠금으로 조회한다.
   *
   * @param userId 탈퇴 사용자 ID
   * @return 집중 세션 목록
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select s from FocusSession s where s.userId = :userId order by s.id")
  List<FocusSession> findAllByUserIdForUpdate(@Param("userId") String userId);

  /**
   * 탈퇴 회원의 모든 집중 세션을 상태와 관계없이 물리 삭제한다.
   *
   * @param userId 탈퇴 사용자 ID
   * @return 삭제된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("delete from FocusSession s where s.userId = :userId")
  int deleteAllByUserId(@Param("userId") String userId);

  /**
   * 종료 상태가 아니고 복구 기한이 남은 집중 세션의 존재를 확인한다. 접속 시각을 갱신하지 않는다.
   *
   * @param userId 사용자 ID
   * @param statuses 제외할 종료 상태
   * @param cutoff UTC 복구 기한 기준 시각
   * @return 활성 집중 세션 존재 여부
   */
  boolean existsByUserIdAndStatusNotInAndLastSeenAtGreaterThan(
      String userId, Collection<FocusSessionStatus> statuses, LocalDateTime cutoff);
}
