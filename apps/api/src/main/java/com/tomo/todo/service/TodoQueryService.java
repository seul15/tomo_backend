package com.tomo.todo.service;

import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.todo.entity.Todo;
import com.tomo.todo.exception.TodoErrorCode;
import com.tomo.todo.repository.TodoRepository;
import com.tomo.todo.service.model.TodoCalendarItemResult;
import com.tomo.todo.service.model.TodoDetailResult;
import com.tomo.todo.service.model.TodoFocusAccess;
import com.tomo.todo.service.model.TodoListItemResult;
import com.tomo.todo.service.model.TodoListResult;
import com.tomo.todo.service.model.TodoListStatus;
import com.tomo.todo.service.query.TodoCalendarQuery;
import com.tomo.todo.service.query.TodoListQuery;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** To-do를 조회한다. */
@Service
public class TodoQueryService implements TodoFocusQueryService, TodoReminderQueryService {
  private static final Logger LOG = LoggerFactory.getLogger(TodoQueryService.class);

  /** 기본 페이지 번호. */
  public static final int DEFAULT_PAGE = 0;

  /** 기본 페이지 크기. */
  public static final int DEFAULT_SIZE = 20;

  /** 오늘 기준일 계산용 한국 표준시 타임존. */
  private static final ZoneId KST_ZONE = ZoneId.of("Asia/Seoul");

  private final TodoRepository todoRepository;
  private final TodoAccessService todoAccessService;

  /**
   * To-do 저장소와 소유권·존재 검증 서비스를 주입받는다.
   *
   * @param todoRepository To-do 저장소
   * @param todoAccessService To-do 소유권 및 존재 검증 서비스
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public TodoQueryService(TodoRepository todoRepository, TodoAccessService todoAccessService) {
    this.todoRepository = todoRepository;
    this.todoAccessService = todoAccessService;
  }

  /**
   * 집중 세션에 연결할 To-do의 존재와 소유권을 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param todoId 연결할 To-do ID
   * @return To-do 접근 결과
   */
  @Override
  @Transactional(readOnly = true)
  public TodoFocusAccess getTodoFocusAccess(String userId, Long todoId) {
    Todo todo =
        todoRepository
            .findByIdAndDeletedAtIsNull(todoId)
            .orElseThrow(() -> new BusinessException(TodoErrorCode.TODO_NOT_FOUND));
    return userId.equals(todo.getUserId()) ? TodoFocusAccess.AVAILABLE : TodoFocusAccess.FORBIDDEN;
  }

  /**
   * 집중 세션 목록에 표시할 To-do 제목을 ID 목록으로 일괄 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param todoIds 조회할 To-do ID 목록
   * @return To-do ID별 제목 불변 맵
   */
  @Override
  @Transactional(readOnly = true)
  public Map<Long, String> findTodoTitlesByIds(String userId, Collection<Long> todoIds) {
    if (userId == null || userId.isBlank() || todoIds == null || todoIds.isEmpty()) {
      return Map.of();
    }
    List<Todo> todos = todoRepository.findAllByUserIdAndIdIn(userId, todoIds);
    Map<Long, String> titleById = new HashMap<>();
    for (Todo todo : todos) {
      titleById.put(todo.getId(), todo.getTitle());
    }
    return Collections.unmodifiableMap(titleById);
  }

  /**
   * 인증된 사용자 소유의 삭제되지 않은 To-do 상세 정보를 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param todoId 조회할 To-do ID
   * @return To-do 상세 조회 결과
   * @throws BusinessException todoId가 유효하지 않거나, 대상이 존재하지 않거나, 조회 권한이 없는 경우
   */
  @Transactional(readOnly = true)
  public TodoDetailResult getTodoDetail(String userId, Long todoId) {
    Todo todo = todoAccessService.getOwnedTodo(userId, todoId);
    return TodoDetailResult.from(todo);
  }

  /**
   * 인증된 사용자의 삭제되지 않은 To-do 목록을 조건·정렬·페이지네이션에 따라 조회한다.
   *
   * @param query To-do 목록 조회 조건
   * @return To-do 목록 페이지 조회 결과
   * @throws BusinessException 페이지 조건이나 조회 조건이 유효하지 않은 경우
   */
  @Transactional(readOnly = true)
  public TodoListResult getTodoList(TodoListQuery query) {
    validateListQuery(query);

    int resolvedPage = query.page() != null ? query.page() : DEFAULT_PAGE;
    int resolvedSize = query.size() != null ? query.size() : DEFAULT_SIZE;
    Pageable pageable = PageRequest.of(resolvedPage, resolvedSize);

    LocalDate baseDate = query.date() != null ? query.date() : LocalDate.now(KST_ZONE);
    LocalDate exactDueDate = resolveExactDueDate(query.date(), query.status(), baseDate);
    LocalDate afterDueDate = resolveAfterDueDate(query.status(), baseDate);
    String reminderMode = query.filter() != null ? query.filter().name() : null;

    Page<Todo> todoPage =
        query.sort() == null
            ? todoRepository.findTodoListByCreatedAtDesc(
                query.userId(), exactDueDate, afterDueDate, reminderMode, pageable)
            : switch (query.sort()) {
              case ESTIMATED_MINUTES ->
                  todoRepository.findTodoListByEstimatedMinutesAsc(
                      query.userId(), exactDueDate, afterDueDate, reminderMode, pageable);
              case PRIORITY ->
                  todoRepository.findTodoListByPriorityAsc(
                      query.userId(), exactDueDate, afterDueDate, reminderMode, pageable);
            };

    List<TodoListItemResult> items =
        todoPage.getContent().stream().map(TodoListItemResult::from).toList();
    return new TodoListResult(items, resolvedPage, resolvedSize, todoPage.getTotalElements());
  }

  /**
   * 인증된 사용자의 삭제되지 않은 To-do를 조회 기간에 따라 캘린더 형식으로 조회한다.
   *
   * @param query 캘린더 조회 조건
   * @return 기간 내 캘린더 To-do 목록
   * @throws BusinessException 조회 시작일·종료일이 누락되었거나 시작일이 종료일보다 늦은 경우
   */
  @Transactional(readOnly = true)
  public List<TodoCalendarItemResult> getCalendarTodos(TodoCalendarQuery query) {
    validateCalendarQuery(query);

    return todoRepository
        .findCalendarTodos(query.userId(), query.startDate(), query.endDate())
        .stream()
        .map(TodoCalendarItemResult::from)
        .toList();
  }

  /**
   * To-do 목록 조회 조건이 유효한지 검증한다.
   *
   * @param query 검증할 목록 조회 조건
   * @throws BusinessException 페이지 번호가 음수이거나 페이지 크기가 1 미만인 경우
   */
  public static void validateListQuery(TodoListQuery query) {
    if (query == null
        || query.userId() == null
        || query.userId().isBlank()
        || (query.page() != null && query.page() < 0)
        || (query.size() != null && query.size() <= 0)) {
      LOG.debug("To-do 목록 조회 조건 유효성 검증 실패");
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  /**
   * 캘린더 조회 조건이 유효한지 검증한다.
   *
   * @param query 검증할 캘린더 조회 조건
   * @throws BusinessException 시작일·종료일이 누락되었거나 시작일이 종료일보다 늦은 경우
   */
  public static void validateCalendarQuery(TodoCalendarQuery query) {
    if (query == null
        || query.userId() == null
        || query.userId().isBlank()
        || query.startDate() == null
        || query.endDate() == null
        || query.startDate().isAfter(query.endDate())) {
      LOG.debug("캘린더 조회 조건 유효성 검증 실패");
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  private static LocalDate resolveExactDueDate(
      LocalDate date, TodoListStatus status, LocalDate baseDate) {
    if (status == TodoListStatus.TODAY) {
      return baseDate;
    }
    if (status == null && date != null) {
      return date;
    }
    return null;
  }

  private static LocalDate resolveAfterDueDate(TodoListStatus status, LocalDate baseDate) {
    if (status == TodoListStatus.EXPECTED) {
      return baseDate;
    }
    return null;
  }

  /**
   * 유효한 예약 후보를 시각과 ID 기준으로 분할 조회한다.
   *
   * @param from UTC 범위 하한
   * @param to UTC 범위 상한
   * @param afterAt 직전 예약 시각
   * @param afterId 직전 To-do ID
   * @param limit 최대 후보 수
   * @return 예약 후보 목록
   */
  @Override
  @Transactional(readOnly = true)
  public List<ReminderCandidate> findReminderCandidates(
      LocalDateTime from, LocalDateTime to, LocalDateTime afterAt, Long afterId, int limit) {
    return todoRepository
        .findReminderCandidates(from, to, afterAt, afterId, PageRequest.of(0, limit))
        .stream()
        .map(TodoQueryService::toReminderCandidate)
        .toList();
  }

  /**
   * 사용자 행 잠금 후 현재 To-do와 예약 상태를 재검증한다.
   *
   * @param userId 사용자 ID
   * @param todoId To-do ID
   * @param from UTC 범위 하한
   * @param to UTC 범위 상한
   * @return 유효한 현재 예약
   */
  @Override
  @Transactional(readOnly = true)
  public Optional<ReminderCandidate> findEligibleReminder(
      String userId, Long todoId, LocalDateTime from, LocalDateTime to) {
    return todoRepository
        .findByIdAndUserIdAndDeletedAtIsNull(todoId, userId)
        .filter(
            todo ->
                todo.getCompletedAt() == null
                    && todo.getReminderAt() != null
                    && todo.getReminderActivatedAt() != null
                    && todo.getReminderActivatedAt().isBefore(todo.getReminderAt())
                    && !todo.getReminderAt().isBefore(from)
                    && !todo.getReminderAt().isAfter(to))
        .map(TodoQueryService::toReminderCandidate);
  }

  /**
   * 다른 도메인이 To-do 엔티티에 직접 의존하지 않도록 예약 조회 결과를 불변 스냅샷으로 변환한다.
   *
   * @param todo 조회된 유효 예약의 To-do 엔티티
   * @return 예약 처리에 필요한 불변 정보
   */
  private static ReminderCandidate toReminderCandidate(Todo todo) {
    return new ReminderCandidate(
        todo.getId(),
        todo.getUserId(),
        todo.getTitle(),
        todo.getReminderAt(),
        todo.getReminderActivatedAt());
  }
}
