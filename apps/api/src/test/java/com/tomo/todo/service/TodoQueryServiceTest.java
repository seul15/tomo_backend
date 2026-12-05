package com.tomo.todo.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.todo.entity.Todo;
import com.tomo.todo.entity.TodoPriority;
import com.tomo.todo.exception.TodoErrorCode;
import com.tomo.todo.repository.TodoRepository;
import com.tomo.todo.service.model.TodoCalendarItemResult;
import com.tomo.todo.service.model.TodoDetailResult;
import com.tomo.todo.service.model.TodoListResult;
import com.tomo.todo.service.model.TodoListSort;
import com.tomo.todo.service.model.TodoListStatus;
import com.tomo.todo.service.model.TodoReminderFilter;
import com.tomo.todo.service.query.TodoCalendarQuery;
import com.tomo.todo.service.query.TodoListQuery;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class TodoQueryServiceTest {
  private static final String USER_ID = "user-id";
  private static final Long TODO_ID = 1L;

  @Mock private TodoRepository todoRepository;
  @Mock private TodoAccessService todoAccessService;

  private TodoQueryService service;

  @BeforeEach
  void setUp() {
    service = new TodoQueryService(todoRepository, todoAccessService);
  }

  @Test
  @DisplayName("집중 세션용 To-do 조회에서 대상이 없으면 TODO_NOT_FOUND를 던진다")
  void rejectsMissingTodoForFocusSession() {
    // given
    when(todoRepository.findByIdAndDeletedAtIsNull(TODO_ID)).thenReturn(Optional.empty());

    // when
    Throwable thrown = catchThrowable(() -> service.getTodoFocusAccess(USER_ID, TODO_ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(TodoErrorCode.TODO_NOT_FOUND));
  }

  @Test
  @DisplayName("본인 소유의 삭제되지 않은 To-do 상세 정보를 조회하면 UTC 알림 시각과 완료 여부를 포함해 반환한다")
  void returnsTodoDetail() {
    // given
    Todo todo =
        new Todo(
            USER_ID,
            "자료구조 2장 학습",
            "전공",
            TodoPriority.HIGH,
            LocalDate.of(2026, 10, 6),
            60,
            LocalDateTime.of(2026, 10, 6, 9, 0, 0),
            null,
            LocalDateTime.of(2026, 10, 1, 0, 0, 0));
    when(todoAccessService.getOwnedTodo(USER_ID, TODO_ID)).thenReturn(todo);

    // when
    TodoDetailResult result = service.getTodoDetail(USER_ID, TODO_ID);

    // then
    assertThat(result.title()).isEqualTo("자료구조 2장 학습");
    assertThat(result.category()).isEqualTo("전공");
    assertThat(result.priority()).isEqualTo(TodoPriority.HIGH);
    assertThat(result.estimatedMinutes()).isEqualTo(60);
    assertThat(result.dueDate()).isEqualTo(LocalDate.of(2026, 10, 6));
    assertThat(result.reminderAt())
        .isEqualTo(OffsetDateTime.of(2026, 10, 6, 9, 0, 0, 0, ZoneOffset.UTC));
    assertThat(result.completed()).isFalse();
  }

  @Test
  @DisplayName("알림 시각이 없는 To-do는 reminderAt을 null로 반환한다")
  void returnsTodoDetailWithNullReminder() {
    // given
    Todo todo =
        new Todo(
            USER_ID,
            "자료구조 2장 학습",
            "전공",
            TodoPriority.MEDIUM,
            LocalDate.of(2026, 10, 6),
            30,
            null,
            null,
            LocalDateTime.of(2026, 10, 1, 0, 0, 0));
    when(todoAccessService.getOwnedTodo(USER_ID, TODO_ID)).thenReturn(todo);

    // when
    TodoDetailResult result = service.getTodoDetail(USER_ID, TODO_ID);

    // then
    assertThat(result.reminderAt()).isNull();
    assertThat(result.completed()).isFalse();
  }

  @Test
  @DisplayName("접근 검증 서비스에서 예외가 발생하면 그대로 전파한다")
  void propagatesAccessException() {
    // given
    when(todoAccessService.getOwnedTodo(USER_ID, TODO_ID))
        .thenThrow(new BusinessException(TodoErrorCode.TODO_VIEW_FORBIDDEN));

    // when
    Throwable thrown = catchThrowable(() -> service.getTodoDetail(USER_ID, TODO_ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(TodoErrorCode.TODO_VIEW_FORBIDDEN));
  }

  @Test
  @DisplayName("목록 조회 조건이 미전달되면 기본 페이지(0, 20)와 생성일시 최신순 쿼리로 조회한다")
  void returnsTodoListWithDefaultSortAndPagination() {
    // given
    Todo todo =
        new Todo(
            USER_ID,
            "자료구조 2장 학습",
            "전공",
            TodoPriority.HIGH,
            LocalDate.of(2026, 10, 6),
            60,
            LocalDateTime.of(2026, 10, 6, 9, 0, 0),
            null,
            LocalDateTime.of(2026, 10, 1, 0, 0, 0));
    PageRequest pageRequest = PageRequest.of(0, 20);
    when(todoRepository.findTodoListByCreatedAtDesc(USER_ID, null, null, null, pageRequest))
        .thenReturn(new PageImpl<Todo>(List.of(todo), pageRequest, 1L));

    TodoListQuery query = new TodoListQuery(USER_ID, null, null, null, null, null, null);

    // when
    TodoListResult result = service.getTodoList(query);

    // then
    assertThat(result.page()).isEqualTo(0);
    assertThat(result.size()).isEqualTo(20);
    assertThat(result.totalElements()).isEqualTo(1L);
    assertThat(result.todos()).hasSize(1);
    assertThat(result.todos().getFirst().title()).isEqualTo("자료구조 2장 학습");
    assertThat(result.todos().getFirst().reminderAt())
        .isEqualTo(OffsetDateTime.of(2026, 10, 6, 9, 0, 0, 0, ZoneOffset.UTC));
  }

  @Test
  @DisplayName("date와 EXPECTED, ESTIMATED_MINUTES, REMINDER 조건으로 목록 조회하면 해당 쿼리를 호출한다")
  void returnsTodoListWithExpectedAndEstimatedMinutesSort() {
    // given
    LocalDate date = LocalDate.of(2026, 10, 6);
    PageRequest pageRequest = PageRequest.of(1, 10);
    when(todoRepository.findTodoListByEstimatedMinutesAsc(
            USER_ID, null, date, "REMINDER", pageRequest))
        .thenReturn(new PageImpl<Todo>(List.of(), pageRequest, 0L));

    TodoListQuery query =
        new TodoListQuery(
            USER_ID,
            date,
            TodoListStatus.EXPECTED,
            TodoListSort.ESTIMATED_MINUTES,
            TodoReminderFilter.REMINDER,
            1,
            10);

    // when
    TodoListResult result = service.getTodoList(query);

    // then
    assertThat(result.page()).isEqualTo(1);
    assertThat(result.size()).isEqualTo(10);
    assertThat(result.totalElements()).isZero();
    assertThat(result.todos()).isEmpty();
    verify(todoRepository)
        .findTodoListByEstimatedMinutesAsc(USER_ID, null, date, "REMINDER", pageRequest);
  }

  @Test
  @DisplayName("date만 전달되거나 status가 TODAY이고 PRIORITY 정렬이면 exactDueDate와 우선순위 정렬 쿼리를 호출한다")
  void returnsTodoListWithTodayAndPrioritySort() {
    // given
    LocalDate date = LocalDate.of(2026, 10, 6);
    PageRequest pageRequest = PageRequest.of(0, 20);
    when(todoRepository.findTodoListByPriorityAsc(USER_ID, date, null, "NO_REMINDER", pageRequest))
        .thenReturn(new PageImpl<Todo>(List.of(), pageRequest, 0L));

    TodoListQuery query =
        new TodoListQuery(
            USER_ID,
            date,
            TodoListStatus.TODAY,
            TodoListSort.PRIORITY,
            TodoReminderFilter.NO_REMINDER,
            0,
            20);

    // when
    TodoListResult result = service.getTodoList(query);

    // then
    assertThat(result.todos()).isEmpty();
    verify(todoRepository)
        .findTodoListByPriorityAsc(USER_ID, date, null, "NO_REMINDER", pageRequest);
  }

  @Test
  @DisplayName("목록 조회 시 page가 음수이거나 size가 0 이하이면 INVALID_REQUEST를 던진다")
  void rejectsInvalidPageOrSize() {
    // given
    TodoListQuery negativePageQuery = new TodoListQuery(USER_ID, null, null, null, null, -1, 20);
    TodoListQuery zeroSizeQuery = new TodoListQuery(USER_ID, null, null, null, null, 0, 0);

    // when
    Throwable negativePageThrown = catchThrowable(() -> service.getTodoList(negativePageQuery));
    Throwable zeroSizeThrown = catchThrowable(() -> service.getTodoList(zeroSizeQuery));

    // then
    assertThat(negativePageThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    assertThat(zeroSizeThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(todoRepository);
  }

  @Test
  @DisplayName("유효한 startDate와 endDate로 캘린더 조회하면 기간 내 To-do 목록을 반환한다")
  void returnsCalendarTodos() {
    // given
    LocalDate startDate = LocalDate.of(2026, 10, 1);
    LocalDate endDate = LocalDate.of(2026, 10, 31);
    Todo todo =
        new Todo(
            USER_ID,
            "공부공부",
            "전공",
            TodoPriority.HIGH,
            LocalDate.of(2026, 10, 6),
            60,
            null,
            null,
            LocalDateTime.of(2026, 10, 1, 0, 0, 0));
    ReflectionTestUtils.setField(todo, "id", TODO_ID);
    when(todoRepository.findCalendarTodos(USER_ID, startDate, endDate)).thenReturn(List.of(todo));

    TodoCalendarQuery query = new TodoCalendarQuery(USER_ID, startDate, endDate);

    // when
    List<TodoCalendarItemResult> results = service.getCalendarTodos(query);

    // then
    assertThat(results).hasSize(1);
    assertThat(results.getFirst().todoId()).isEqualTo(TODO_ID);
    assertThat(results.getFirst().date()).isEqualTo(LocalDate.of(2026, 10, 6));
    assertThat(results.getFirst().title()).isEqualTo("공부공부");
    assertThat(results.getFirst().isCompleted()).isFalse();
    verify(todoRepository).findCalendarTodos(USER_ID, startDate, endDate);
  }

  @Test
  @DisplayName("캘린더 조회 시 startDate·endDate가 누락되거나 startDate가 endDate보다 늦으면 INVALID_REQUEST를 던진다")
  void rejectsInvalidCalendarQuery() {
    // given
    TodoCalendarQuery missingStartQuery =
        new TodoCalendarQuery(USER_ID, null, LocalDate.of(2026, 10, 31));
    TodoCalendarQuery missingEndQuery =
        new TodoCalendarQuery(USER_ID, LocalDate.of(2026, 10, 1), null);
    TodoCalendarQuery reversedRangeQuery =
        new TodoCalendarQuery(USER_ID, LocalDate.of(2026, 10, 31), LocalDate.of(2026, 10, 1));

    // when
    Throwable missingStartThrown =
        catchThrowable(() -> service.getCalendarTodos(missingStartQuery));
    Throwable missingEndThrown = catchThrowable(() -> service.getCalendarTodos(missingEndQuery));
    Throwable reversedRangeThrown =
        catchThrowable(() -> service.getCalendarTodos(reversedRangeQuery));

    // then
    assertThat(missingStartThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    assertThat(missingEndThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    assertThat(reversedRangeThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(todoRepository);
  }

  @Test
  @DisplayName("집중 세션용 To-do 제목 일괄 조회는 삭제 여부와 무관하게 본인 To-do ID별 제목을 반환한다")
  void findsTodoTitlesByIds() {
    // given
    Todo activeTodo =
        new Todo(
            USER_ID,
            "API 명세서 작성",
            "개발",
            TodoPriority.HIGH,
            LocalDate.of(2026, 10, 13),
            60,
            null,
            null,
            LocalDateTime.of(2026, 10, 13, 0, 0, 0));
    ReflectionTestUtils.setField(activeTodo, "id", 1L);
    Todo deletedTodo =
        new Todo(
            USER_ID,
            "삭제된 할 일",
            "개발",
            TodoPriority.LOW,
            LocalDate.of(2026, 10, 13),
            30,
            null,
            null,
            LocalDateTime.of(2026, 10, 13, 0, 0, 0));
    ReflectionTestUtils.setField(deletedTodo, "id", 2L);
    ReflectionTestUtils.setField(deletedTodo, "deletedAt", LocalDateTime.of(2026, 10, 13, 2, 0, 0));
    when(todoRepository.findAllByUserIdAndIdIn(USER_ID, List.of(1L, 2L)))
        .thenReturn(List.of(activeTodo, deletedTodo));

    // when
    Map<Long, String> titles = service.findTodoTitlesByIds(USER_ID, List.of(1L, 2L));

    // then
    assertThat(titles).containsEntry(1L, "API 명세서 작성").containsEntry(2L, "삭제된 할 일");
  }

  @Test
  @DisplayName("집중 세션용 To-do 제목 일괄 조회에서 ID 목록이 비어 있으면 저장소를 호출하지 않고 빈 맵을 반환한다")
  void returnsEmptyMapWhenTodoIdsEmpty() {
    // when
    Map<Long, String> titles = service.findTodoTitlesByIds(USER_ID, List.of());

    // then
    assertThat(titles).isEmpty();
    verifyNoInteractions(todoRepository);
  }
}
