package com.tomo.focus.repository;

import com.tomo.focus.entity.FocusInterval;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 집중 세션 시간 구간 저장과 조회를 제공한다. */
public interface FocusIntervalRepository extends JpaRepository<FocusInterval, Long> {
  /**
   * 회차들의 시간 구간을 시작 시각 순서로 조회한다.
   *
   * @param roundIds 조회할 회차 ID
   * @return 시작 시각 오름차순의 시간 구간 목록
   */
  List<FocusInterval> findAllByRoundIdInOrderByStartedAtAsc(Collection<Long> roundIds);

  /**
   * 열린 시간 구간을 종료한다.
   *
   * @param intervalId 구간 ID
   * @param endedAt 구간 종료 시각(UTC)
   * @return 갱신된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update FocusInterval i set i.endedAt = :endedAt "
          + "where i.id = :intervalId and i.endedAt is null")
  int closeOpenInterval(
      @Param("intervalId") Long intervalId, @Param("endedAt") LocalDateTime endedAt);

  /**
   * 탈퇴 대상 집중 세션에 속하는 모든 회차의 시간 구간을 물리 삭제한다.
   *
   * @param sessionIds 삭제 대상 집중 세션 ID 목록
   * @return 삭제된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "delete from FocusInterval i where i.roundId in (select r.id from FocusRound r where r.sessionId in :sessionIds)")
  int deleteAllBySessionIds(@Param("sessionIds") List<String> sessionIds);
}
