package com.tomo.focus.repository;

import com.tomo.focus.entity.FocusInterval;
import com.tomo.focus.entity.FocusIntervalKind;
import com.tomo.focus.entity.FocusSessionStatus;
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
   * 본인의 종료된 세션에서 선택 기간과 겹치는 확정 집중 구간의 시각만 조회한다.
   *
   * <p>세션의 시작 날짜가 아니라 실제 구간의 겹침으로 판단하여 기간 경계를 가로지르는 기록도 포함한다. 열린 구간과 길이가 0인 구간은 제외하며, 차트 구성에 불필요한
   * 엔티티 적재와 정렬을 수행하지 않는다.
   *
   * @param userId 인증된 사용자 ID
   * @param statuses 집계 대상 종료 상태 목록
   * @param kind 집계할 구간 종류. 순공시간 조회에는 FOCUS를 전달한다
   * @param startUtc 조회 시작 시각(UTC, 포함)
   * @param endUtcExclusive 조회 종료 시각(UTC, 미포함)
   * @return 기간과 겹치는 구간의 원본 시작·종료 시각 목록. 정렬 순서를 보장하지 않는다
   */
  @Query(
      "select i.startedAt as startedAt, i.endedAt as endedAt "
          + "from FocusInterval i "
          + "join FocusRound r on r.id = i.roundId "
          + "join FocusSession s on s.id = r.sessionId "
          + "where s.userId = :userId and s.status in :statuses "
          + "and i.kind = :kind and i.endedAt is not null "
          + "and i.endedAt > i.startedAt "
          + "and i.startedAt < :endUtcExclusive and i.endedAt > :startUtc")
  List<FocusIntervalStatisticsProjection> findStatisticsIntervals(
      @Param("userId") String userId,
      @Param("statuses") Collection<FocusSessionStatus> statuses,
      @Param("kind") FocusIntervalKind kind,
      @Param("startUtc") LocalDateTime startUtc,
      @Param("endUtcExclusive") LocalDateTime endUtcExclusive);

  /**
   * 선택 기간 시작 전의 누적 순공시간과 직전 기간 합계를 DB에서 한 행으로 집계한다.
   *
   * <p>원본 구간 시작부터 경계까지의 정수 초를 계산하고 두 경계의 차이를 구한다. 구간을 먼저 자른 뒤 각각 절삭할 때 발생하는 소수 초 손실을 방지하며, 서비스의 차트
   * 분배와 같은 계산 기준을 사용한다. 과거 원본 구간을 애플리케이션에 적재하지 않는다.
   *
   * @param userId 인증된 사용자 ID
   * @param statuses 집계 대상 종료 상태 이름 목록. 네이티브 쿼리에 enum 이름을 명시적으로 전달한다
   * @param kind 집계할 구간 종류 이름. 순공시간 조회에는 FOCUS를 전달한다
   * @param previousStartUtc 직전 기간 시작 시각(UTC, 포함)
   * @param startUtc 선택 기간 시작 시각이자 직전 기간 종료 시각(UTC, 미포함)
   * @return 직전 기간 합계와 선택 기간 시작 전 누적 합계. 대상 기록이 없으면 두 값 모두 0
   */
  @Query(
      value =
          """
          select coalesce(sum(
                   case when i.ended_at > :previousStartUtc then
                     timestampdiff(second, i.started_at, least(i.ended_at, :startUtc))
                       - greatest(0, timestampdiff(second, i.started_at, :previousStartUtc))
                   else 0 end
                 ), 0) as previousFocusSeconds,
                 coalesce(sum(
                   timestampdiff(second, i.started_at, least(i.ended_at, :startUtc))
                 ), 0) as focusSecondsBeforePeriod
          from focus_sessions s
          join focus_rounds r on r.session_id = s.session_id
          join focus_intervals i on i.round_id = r.round_id
          where s.users_id = :userId and s.status in (:statuses)
            and i.kind = :kind and i.ended_at is not null
            and i.ended_at > i.started_at and i.started_at < :startUtc
          """,
      nativeQuery = true)
  FocusStatisticsHistoryProjection findStatisticsHistory(
      @Param("userId") String userId,
      @Param("statuses") Collection<String> statuses,
      @Param("kind") String kind,
      @Param("previousStartUtc") LocalDateTime previousStartUtc,
      @Param("startUtc") LocalDateTime startUtc);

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
