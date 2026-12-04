package com.tomo.retrospective.repository;

import com.tomo.retrospective.entity.FocusReflection;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 집중 회고 저장소. */
public interface FocusReflectionRepository extends JpaRepository<FocusReflection, Long> {
  /**
   * 지정한 집중 세션에 이미 회고가 존재하는지 확인한다.
   *
   * @param sessionId 집중 세션 ID
   * @return 회고가 존재하면 true
   */
  boolean existsBySessionId(String sessionId);

  /**
   * 수정 시점의 {@code updatedAt}을 검증하며 집중 회고 필드를 원자적으로 수정한다.
   *
   * @param recordId 수정할 집중 회고 ID
   * @param previousUpdatedAt 조회 시점의 수정 시각(UTC)
   * @param focusScore 변경할 집중도 점수(1~5)
   * @param otherDistraction 변경할 기타 방해요소
   * @param note 변경할 한 줄 회고
   * @param updatedAt 새로운 수정 시각(UTC)
   * @return 수정된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      """
      update FocusReflection r
      set r.focusScore = :focusScore,
          r.otherDistraction = :otherDistraction,
          r.note = :note,
          r.updatedAt = :updatedAt
      where r.id = :recordId
        and r.updatedAt = :previousUpdatedAt
      """)
  int updateReflection(
      @Param("recordId") Long recordId,
      @Param("previousUpdatedAt") LocalDateTime previousUpdatedAt,
      @Param("focusScore") byte focusScore,
      @Param("otherDistraction") String otherDistraction,
      @Param("note") String note,
      @Param("updatedAt") LocalDateTime updatedAt);

  /**
   * 탈퇴 대상 집중 세션의 회고를 물리 삭제한다.
   *
   * @param sessionIds 삭제 대상 집중 세션 ID 목록
   * @return 삭제된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("delete from FocusReflection r where r.sessionId in :sessionIds")
  int deleteAllBySessionIds(@Param("sessionIds") List<String> sessionIds);
}
