package com.tomo.retrospective.repository;

import com.tomo.retrospective.entity.ReflectionDistraction;
import com.tomo.retrospective.entity.ReflectionDistractionId;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 집중 회고 방해요소 저장소. */
public interface ReflectionDistractionRepository
    extends JpaRepository<ReflectionDistraction, ReflectionDistractionId> {
  /**
   * 지정한 집중 회고의 방해요소 목록을 조회한다.
   *
   * @param focusReflectionId 집중 회고 ID
   * @return 방해요소 목록
   */
  List<ReflectionDistraction> findAllByFocusReflectionId(Long focusReflectionId);

  /**
   * 지정한 집중 회고의 기존 방해요소 목록을 일괄 삭제한다.
   *
   * @param focusReflectionId 집중 회고 ID
   * @return 삭제된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("delete from ReflectionDistraction d where d.focusReflectionId = :focusReflectionId")
  int deleteAllByFocusReflectionId(@Param("focusReflectionId") Long focusReflectionId);

  /**
   * 탈퇴 대상 집중 세션의 회고에 연결된 방해요소를 물리 삭제한다.
   *
   * @param sessionIds 삭제 대상 집중 세션 ID 목록
   * @return 삭제된 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "delete from ReflectionDistraction d where d.focusReflectionId in (select r.id from FocusReflection r where r.sessionId in :sessionIds)")
  int deleteAllBySessionIds(@Param("sessionIds") List<String> sessionIds);
}
