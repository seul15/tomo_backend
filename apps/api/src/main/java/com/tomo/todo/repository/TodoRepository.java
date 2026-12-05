package com.tomo.todo.repository;

import com.tomo.todo.entity.Todo;
import com.tomo.todo.entity.TodoPriority;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** To-do 저장과 조회를 제공한다. */
public interface TodoRepository extends JpaRepository<Todo, Long> {
  /**
   * 탈퇴 회원의 데이터를 소프트 삭제 여부와 관계없이 물리 삭제한다.
   *
   * @param userId 탈퇴 사용자 ID
   * @return 삭제 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("delete from Todo t where t.userId = :userId")
  int deleteAllByUserId(@Param("userId") String userId);

  /**
   * 삭제되지 않은 To-do를 조회한다. 소유권은 호출 측에서 별도로 검증한다.
   *
   * @param id To-do 식별자
   * @return 삭제되지 않은 To-do
   */
  Optional<Todo> findByIdAndDeletedAtIsNull(Long id);

  /**
   * 사용자 소유의 삭제되지 않은 To-do를 조회한다.
   *
   * @param id To-do 식별자
   * @param userId 소유자 식별자
   * @return 조건에 맞는 To-do
   */
  Optional<Todo> findByIdAndUserIdAndDeletedAtIsNull(Long id, String userId);

  /**
   * 사용자 소유의 To-do 목록을 ID 집합으로 일괄 조회한다. 과거 학습 기록 표시를 위해 소프트 삭제된 To-do도 포함한다.
   *
   * @param userId 소유자 식별자
   * @param ids 조회할 To-do 식별자 목록
   * @return 일치하는 To-do 목록
   */
  List<Todo> findAllByUserIdAndIdIn(String userId, Collection<Long> ids);

  /**
   * 소유자와 직전 수정 시각이 일치하고 삭제되지 않은 To-do의 정보를 갱신한다.
   *
   * @param todoId To-do 식별자
   * @param userId 소유자 식별자
   * @param previousUpdatedAt 수정 전 수정 시각(UTC)
   * @param title 변경할 제목
   * @param categoryName 변경할 카테고리 이름
   * @param priority 변경할 우선순위
   * @param dueDate 변경할 마감일
   * @param estimatedMinutes 변경할 예상 학습시간(분)
   * @param reminderAt 변경할 알림 시각(UTC)
   * @param reminderActivatedAt 유효한 예약 활성화 시각(UTC)
   * @param updatedAt 새 수정 시각(UTC)
   * @return 갱신된 DB 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update Todo t set t.title = :title, t.categoryName = :categoryName, "
          + "t.priority = :priority, t.dueDate = :dueDate, "
          + "t.estimatedMinutes = :estimatedMinutes, t.reminderAt = :reminderAt, "
          + "t.reminderActivatedAt = :reminderActivatedAt, "
          + "t.updatedAt = :updatedAt "
          + "where t.id = :todoId and t.userId = :userId "
          + "and t.deletedAt is null and t.updatedAt = :previousUpdatedAt")
  int updateTodo(
      @Param("todoId") Long todoId,
      @Param("userId") String userId,
      @Param("previousUpdatedAt") LocalDateTime previousUpdatedAt,
      @Param("title") String title,
      @Param("categoryName") String categoryName,
      @Param("priority") TodoPriority priority,
      @Param("dueDate") LocalDate dueDate,
      @Param("estimatedMinutes") int estimatedMinutes,
      @Param("reminderAt") LocalDateTime reminderAt,
      @Param("reminderActivatedAt") LocalDateTime reminderActivatedAt,
      @Param("updatedAt") LocalDateTime updatedAt);

  /**
   * 소유자와 직전 수정 시각이 일치하고 삭제되지 않은 To-do를 소프트 삭제(`deleted_at`, `updated_at` 기록)한다.
   *
   * @param todoId To-do 식별자
   * @param userId 소유자 식별자
   * @param previousUpdatedAt 삭제 전 수정 시각(UTC)
   * @param deletedAt 삭제 시각(UTC)
   * @param updatedAt 새 수정 시각(UTC)
   * @return 갱신된 DB 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update Todo t set t.deletedAt = :deletedAt, t.updatedAt = :updatedAt "
          + "where t.id = :todoId and t.userId = :userId "
          + "and t.deletedAt is null and t.updatedAt = :previousUpdatedAt")
  int softDeleteTodo(
      @Param("todoId") Long todoId,
      @Param("userId") String userId,
      @Param("previousUpdatedAt") LocalDateTime previousUpdatedAt,
      @Param("deletedAt") LocalDateTime deletedAt,
      @Param("updatedAt") LocalDateTime updatedAt);

  /**
   * 소유자와 직전 수정 시각이 일치하고 삭제되지 않은 To-do의 완료 시각(`completed_at`)과 수정 시각(`updated_at`)을 갱신한다.
   *
   * @param todoId To-do 식별자
   * @param userId 소유자 식별자
   * @param previousUpdatedAt 변경 전 수정 시각(UTC)
   * @param completedAt 변경할 완료 시각(UTC, 완료 해제 시 null)
   * @param reminderActivatedAt 변경할 예약 활성화 시각(UTC)
   * @param updatedAt 새 수정 시각(UTC)
   * @return 갱신된 DB 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update Todo t set t.completedAt = :completedAt, t.updatedAt = :updatedAt, "
          + "t.reminderActivatedAt = :reminderActivatedAt "
          + "where t.id = :todoId and t.userId = :userId "
          + "and t.deletedAt is null and t.updatedAt = :previousUpdatedAt")
  int updateTodoCompletion(
      @Param("todoId") Long todoId,
      @Param("userId") String userId,
      @Param("previousUpdatedAt") LocalDateTime previousUpdatedAt,
      @Param("completedAt") LocalDateTime completedAt,
      @Param("reminderActivatedAt") LocalDateTime reminderActivatedAt,
      @Param("updatedAt") LocalDateTime updatedAt);

  /**
   * 사용자의 특정 카테고리 이름을 가진 삭제되지 않은 To-do들의 카테고리 이름을 일괄 변경한다.
   *
   * @param userId 소유자 식별자
   * @param previousCategoryName 변경 전 카테고리 이름
   * @param newCategoryName 변경 후 카테고리 이름(삭제 시 빈 문자열)
   * @param updatedAt 새 수정 시각(UTC)
   * @return 갱신된 DB 행 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update Todo t set t.categoryName = :newCategoryName, t.updatedAt = :updatedAt "
          + "where t.userId = :userId and t.categoryName = :previousCategoryName "
          + "and t.deletedAt is null")
  int updateCategoryNameByUserIdAndCategoryName(
      @Param("userId") String userId,
      @Param("previousCategoryName") String previousCategoryName,
      @Param("newCategoryName") String newCategoryName,
      @Param("updatedAt") LocalDateTime updatedAt);

  /**
   * 사용자 소유의 삭제되지 않은 To-do 목록을 생성일시 최신순(동률 시 우선순위 높은 순)으로 페이지 조회한다.
   *
   * @param userId 소유자 식별자
   * @param exactDueDate 일치해야 하는 마감일 (없으면 null)
   * @param afterDueDate 이후여야 하는 기준 마감일 (없으면 null)
   * @param reminderMode 알림 필터 ("REMINDER", "NO_REMINDER" 또는 null)
   * @param pageable 페이지 정보
   * @return 조건에 맞는 To-do 페이지
   */
  @Query(
      value =
          "select t from Todo t where t.userId = :userId and t.deletedAt is null "
              + "and (:exactDueDate is null or t.dueDate = :exactDueDate) "
              + "and (:afterDueDate is null or t.dueDate > :afterDueDate) "
              + "and (:reminderMode is null "
              + "or (:reminderMode = 'REMINDER' and t.reminderAt is not null) "
              + "or (:reminderMode = 'NO_REMINDER' and t.reminderAt is null)) "
              + "order by t.createdAt desc, "
              + "case t.priority "
              + "when com.tomo.todo.entity.TodoPriority.HIGH then 1 "
              + "when com.tomo.todo.entity.TodoPriority.MEDIUM then 2 "
              + "else 3 end asc, "
              + "t.id desc",
      countQuery =
          "select count(t) from Todo t where t.userId = :userId and t.deletedAt is null "
              + "and (:exactDueDate is null or t.dueDate = :exactDueDate) "
              + "and (:afterDueDate is null or t.dueDate > :afterDueDate) "
              + "and (:reminderMode is null "
              + "or (:reminderMode = 'REMINDER' and t.reminderAt is not null) "
              + "or (:reminderMode = 'NO_REMINDER' and t.reminderAt is null))")
  Page<Todo> findTodoListByCreatedAtDesc(
      @Param("userId") String userId,
      @Param("exactDueDate") LocalDate exactDueDate,
      @Param("afterDueDate") LocalDate afterDueDate,
      @Param("reminderMode") String reminderMode,
      Pageable pageable);

  /**
   * 사용자 소유의 삭제되지 않은 To-do 목록을 예상 학습시간 오름차순으로 페이지 조회한다.
   *
   * @param userId 소유자 식별자
   * @param exactDueDate 일치해야 하는 마감일 (없으면 null)
   * @param afterDueDate 이후여야 하는 기준 마감일 (없으면 null)
   * @param reminderMode 알림 필터 ("REMINDER", "NO_REMINDER" 또는 null)
   * @param pageable 페이지 정보
   * @return 조건에 맞는 To-do 페이지
   */
  @Query(
      value =
          "select t from Todo t where t.userId = :userId and t.deletedAt is null "
              + "and (:exactDueDate is null or t.dueDate = :exactDueDate) "
              + "and (:afterDueDate is null or t.dueDate > :afterDueDate) "
              + "and (:reminderMode is null "
              + "or (:reminderMode = 'REMINDER' and t.reminderAt is not null) "
              + "or (:reminderMode = 'NO_REMINDER' and t.reminderAt is null)) "
              + "order by t.estimatedMinutes asc, t.createdAt desc, "
              + "case t.priority "
              + "when com.tomo.todo.entity.TodoPriority.HIGH then 1 "
              + "when com.tomo.todo.entity.TodoPriority.MEDIUM then 2 "
              + "else 3 end asc, "
              + "t.id desc",
      countQuery =
          "select count(t) from Todo t where t.userId = :userId and t.deletedAt is null "
              + "and (:exactDueDate is null or t.dueDate = :exactDueDate) "
              + "and (:afterDueDate is null or t.dueDate > :afterDueDate) "
              + "and (:reminderMode is null "
              + "or (:reminderMode = 'REMINDER' and t.reminderAt is not null) "
              + "or (:reminderMode = 'NO_REMINDER' and t.reminderAt is null))")
  Page<Todo> findTodoListByEstimatedMinutesAsc(
      @Param("userId") String userId,
      @Param("exactDueDate") LocalDate exactDueDate,
      @Param("afterDueDate") LocalDate afterDueDate,
      @Param("reminderMode") String reminderMode,
      Pageable pageable);

  /**
   * 사용자 소유의 삭제되지 않은 To-do 목록을 우선순위 높은 순으로 페이지 조회한다.
   *
   * @param userId 소유자 식별자
   * @param exactDueDate 일치해야 하는 마감일 (없으면 null)
   * @param afterDueDate 이후여야 하는 기준 마감일 (없으면 null)
   * @param reminderMode 알림 필터 ("REMINDER", "NO_REMINDER" 또는 null)
   * @param pageable 페이지 정보
   * @return 조건에 맞는 To-do 페이지
   */
  @Query(
      value =
          "select t from Todo t where t.userId = :userId and t.deletedAt is null "
              + "and (:exactDueDate is null or t.dueDate = :exactDueDate) "
              + "and (:afterDueDate is null or t.dueDate > :afterDueDate) "
              + "and (:reminderMode is null "
              + "or (:reminderMode = 'REMINDER' and t.reminderAt is not null) "
              + "or (:reminderMode = 'NO_REMINDER' and t.reminderAt is null)) "
              + "order by case t.priority "
              + "when com.tomo.todo.entity.TodoPriority.HIGH then 1 "
              + "when com.tomo.todo.entity.TodoPriority.MEDIUM then 2 "
              + "else 3 end asc, "
              + "t.createdAt desc, t.id desc",
      countQuery =
          "select count(t) from Todo t where t.userId = :userId and t.deletedAt is null "
              + "and (:exactDueDate is null or t.dueDate = :exactDueDate) "
              + "and (:afterDueDate is null or t.dueDate > :afterDueDate) "
              + "and (:reminderMode is null "
              + "or (:reminderMode = 'REMINDER' and t.reminderAt is not null) "
              + "or (:reminderMode = 'NO_REMINDER' and t.reminderAt is null))")
  Page<Todo> findTodoListByPriorityAsc(
      @Param("userId") String userId,
      @Param("exactDueDate") LocalDate exactDueDate,
      @Param("afterDueDate") LocalDate afterDueDate,
      @Param("reminderMode") String reminderMode,
      Pageable pageable);

  /**
   * 사용자 소유의 삭제되지 않은 To-do 목록을 조회 기간(startDate~endDate)에 따라 마감일 오름차순으로 조회한다.
   *
   * @param userId 소유자 식별자
   * @param startDate 조회 시작일(포함)
   * @param endDate 조회 종료일(포함)
   * @return 기간 내 To-do 목록
   */
  @Query(
      "select t from Todo t where t.userId = :userId and t.deletedAt is null "
          + "and t.dueDate >= :startDate and t.dueDate <= :endDate "
          + "order by t.dueDate asc, t.createdAt desc, "
          + "case t.priority "
          + "when com.tomo.todo.entity.TodoPriority.HIGH then 1 "
          + "when com.tomo.todo.entity.TodoPriority.MEDIUM then 2 "
          + "else 3 end asc, "
          + "t.id desc")
  List<Todo> findCalendarTodos(
      @Param("userId") String userId,
      @Param("startDate") LocalDate startDate,
      @Param("endDate") LocalDate endDate);

  /**
   * 활성화된 미완료·미삭제 예약 후보를 시각과 ID 순서로 조회한다.
   *
   * @param from UTC 범위 하한
   * @param to UTC 범위 상한
   * @param afterAt 직전 예약 시각, 최초 조회는 null
   * @param afterId 직전 To-do ID, 최초 조회는 null
   * @param pageable 최대 조회 건수
   * @return 예약 후보 목록
   */
  @Query(
      "select t from Todo t where t.deletedAt is null and t.completedAt is null "
          + "and t.reminderActivatedAt is not null and t.reminderActivatedAt < t.reminderAt "
          + "and t.reminderAt >= :windowStart and t.reminderAt <= :windowEnd "
          + "and (:afterAt is null or t.reminderAt > :afterAt "
          + "or (t.reminderAt = :afterAt and t.id > :afterId)) "
          + "order by t.reminderAt asc, t.id asc")
  List<Todo> findReminderCandidates(
      @Param("windowStart") LocalDateTime from,
      @Param("windowEnd") LocalDateTime to,
      @Param("afterAt") LocalDateTime afterAt,
      @Param("afterId") Long afterId,
      Pageable pageable);
}
