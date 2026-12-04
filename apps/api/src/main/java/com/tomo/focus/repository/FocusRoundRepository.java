package com.tomo.focus.repository;

import com.tomo.focus.entity.FocusRound;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 집중 세션 회차 저장과 조회를 제공한다. */
public interface FocusRoundRepository extends JpaRepository<FocusRound, Long> {
  /**
   * 집중 세션의 회차를 순서대로 조회한다.
   *
   * @param sessionId 집중 세션 ID
   * @return 회차 번호 오름차순의 회차 목록
   */
  List<FocusRound> findAllBySessionIdOrderByRoundNoAsc(String sessionId);

  /**
   * 여러 집중 세션의 회차를 회차 번호 오름차순으로 일괄 조회한다.
   *
   * @param sessionIds 집중 세션 ID 목록
   * @return 회차 번호 오름차순의 회차 목록
   */
  List<FocusRound> findAllBySessionIdInOrderByRoundNoAsc(Collection<String> sessionIds);

  /**
   * 집중 완료 시각을 기록한다.
   *
   * @param roundId 회차 ID
   * @param completedAt 집중 완료 시각(UTC)
   * @return 갱신된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update FocusRound r set r.focusCompletedAt = :completedAt "
          + "where r.id = :roundId and r.focusCompletedAt is null")
  int markFocusCompleted(
      @Param("roundId") Long roundId, @Param("completedAt") LocalDateTime completedAt);

  /**
   * 회차 종료 시각을 기록한다.
   *
   * @param roundId 회차 ID
   * @param endedAt 회차 종료 시각(UTC)
   * @return 갱신된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update FocusRound r set r.endedAt = :endedAt where r.id = :roundId and r.endedAt is null")
  int markEnded(@Param("roundId") Long roundId, @Param("endedAt") LocalDateTime endedAt);

  /**
   * 완료된 회차의 계획 집중시간을 연장하고 회차를 다시 연다.
   *
   * @param roundId 회차 ID
   * @param expectedPlannedFocusSeconds 현재 계획 집중시간(초)
   * @param plannedFocusSeconds 연장 후 계획 집중시간(초)
   * @return 갱신된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update FocusRound r "
          + "set r.plannedFocusSeconds = :plannedFocusSeconds, r.endedAt = null "
          + "where r.id = :roundId "
          + "and r.plannedFocusSeconds = :expectedPlannedFocusSeconds "
          + "and r.focusCompletedAt is not null "
          + "and r.endedAt is not null")
  int extendCompletedFocus(
      @Param("roundId") Long roundId,
      @Param("expectedPlannedFocusSeconds") int expectedPlannedFocusSeconds,
      @Param("plannedFocusSeconds") int plannedFocusSeconds);

  /**
   * 탈퇴 대상 집중 세션의 모든 회차를 물리 삭제한다.
   *
   * @param sessionIds 삭제 대상 집중 세션 ID 목록
   * @return 삭제된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("delete from FocusRound r where r.sessionId in :sessionIds")
  int deleteAllBySessionIds(@Param("sessionIds") List<String> sessionIds);
}
