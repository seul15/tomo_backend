package com.tomo.todo.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.category.service.CategoryTodoQueryService;
import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.todo.entity.TodoPriority;
import com.tomo.todo.exception.TodoErrorCode;
import com.tomo.todo.service.command.CreateTodoCommand;
import com.tomo.todo.service.command.UpdateTodoCommand;
import com.tomo.todo.service.command.UpdateTodoCompletionCommand;
import com.tomo.todo.service.model.TodoCalendarItemResult;
import com.tomo.todo.service.model.TodoDetailResult;
import com.tomo.todo.service.model.TodoListResult;
import com.tomo.todo.service.query.TodoCalendarQuery;
import com.tomo.todo.service.query.TodoListQuery;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TodoFacadeTest {
  private static final String USER_ID = "user-id";
  private static final Long TODO_ID = 1L;
  private static final LocalDate DUE_DATE = LocalDate.of(2026, 10, 6);

  @Mock private TodoCommandService todoCommandService;
  @Mock private TodoQueryService todoQueryService;
  @Mock private CategoryTodoQueryService categoryTodoQueryService;

  private TodoFacade facade;

  @BeforeEach
  void setUp() {
    facade =
        new TodoFacade(
            todoCommandService, todoQueryService, categoryTodoQueryService, userId -> true);
  }

  @Test
  @DisplayName("유효한 사용자 ID와 본인 소유 카테고리가 확인되면 To-do 생성 서비스를 호출한다")
  void createsTodo() {
    // given
    CreateTodoCommand command =
        new CreateTodoCommand(USER_ID, "자료구조 2장 학습", "전공", TodoPriority.HIGH, DUE_DATE, 60, null);
    when(categoryTodoQueryService.existsUserCategory(USER_ID, "전공")).thenReturn(true);

    // when
    facade.createTodo(command);

    // then
    verify(categoryTodoQueryService).existsUserCategory(USER_ID, "전공");
    verify(todoCommandService).createTodo(command);
  }

  @Test
  @DisplayName("사용자 ID가 null이면 INVALID_ACCESS_TOKEN으로 거부한다")
  void rejectsNullUserId() {
    // given
    CreateTodoCommand command =
        new CreateTodoCommand(null, "자료구조 2장 학습", "전공", TodoPriority.HIGH, DUE_DATE, 60, null);

    // when
    Throwable thrown = catchThrowable(() -> facade.createTodo(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(categoryTodoQueryService, todoCommandService);
  }

  @Test
  @DisplayName("사용자 ID가 공백이면 INVALID_ACCESS_TOKEN으로 거부한다")
  void rejectsBlankUserId() {
    // given
    CreateTodoCommand command =
        new CreateTodoCommand("   ", "자료구조 2장 학습", "전공", TodoPriority.HIGH, DUE_DATE, 60, null);

    // when
    Throwable thrown = catchThrowable(() -> facade.createTodo(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(categoryTodoQueryService, todoCommandService);
  }

  @Test
  @DisplayName("요청 필드가 유효하지 않으면 카테고리 조회 없이 INVALID_REQUEST로 거부한다")
  void rejectsInvalidCommandBeforeCheckingCategory() {
    // given
    CreateTodoCommand command =
        new CreateTodoCommand(USER_ID, "  ", "전공", TodoPriority.HIGH, DUE_DATE, 60, null);

    // when
    Throwable thrown = catchThrowable(() -> facade.createTodo(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(categoryTodoQueryService, todoCommandService);
  }

  @Test
  @DisplayName("사용자에게 등록되지 않은 카테고리 이름이면 INVALID_REQUEST로 거부한다")
  void rejectsUnregisteredUserCategory() {
    // given
    CreateTodoCommand command =
        new CreateTodoCommand(USER_ID, "자료구조 2장 학습", "미등록", TodoPriority.HIGH, DUE_DATE, 60, null);
    when(categoryTodoQueryService.existsUserCategory(USER_ID, "미등록")).thenReturn(false);

    // when
    Throwable thrown = catchThrowable(() -> facade.createTodo(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(todoCommandService);
  }

  @Test
  @DisplayName("To-do 수정 시 카테고리가 전달되면 카테고리 존재 여부를 확인한 뒤 수정 서비스를 호출한다")
  void updatesTodoWithCategoryCheck() {
    // given
    UpdateTodoCommand command =
        new UpdateTodoCommand(
            USER_ID, TODO_ID, "자료구조 3장 학습", "전공", TodoPriority.MEDIUM, DUE_DATE, 90, null);
    when(categoryTodoQueryService.existsUserCategory(USER_ID, "전공")).thenReturn(true);

    // when
    facade.updateTodo(command);

    // then
    verify(categoryTodoQueryService).existsUserCategory(USER_ID, "전공");
    verify(todoCommandService).updateTodo(command);
  }

  @Test
  @DisplayName("To-do 수정 시 카테고리가 생략되면 카테고리 조회 없이 수정 서비스를 호출한다")
  void updatesTodoWithoutCategoryCheckWhenCategoryIsNull() {
    // given
    UpdateTodoCommand command =
        new UpdateTodoCommand(USER_ID, TODO_ID, "자료구조 3장 학습", null, null, null, null, null);

    // when
    facade.updateTodo(command);

    // then
    verifyNoInteractions(categoryTodoQueryService);
    verify(todoCommandService).updateTodo(command);
  }

  @Test
  @DisplayName("To-do 수정 시 등록되지 않은 카테고리가 전달되면 INVALID_REQUEST로 거부한다")
  void rejectsUpdateWithUnregisteredCategory() {
    // given
    UpdateTodoCommand command =
        new UpdateTodoCommand(USER_ID, TODO_ID, null, "미등록", null, null, null, null);
    when(categoryTodoQueryService.existsUserCategory(USER_ID, "미등록")).thenReturn(false);

    // when
    Throwable thrown = catchThrowable(() -> facade.updateTodo(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(todoCommandService);
  }

  @Test
  @DisplayName("To-do 수정 시 사용자 ID가 없으면 INVALID_ACCESS_TOKEN으로 거부한다")
  void rejectsUpdateWithoutUserId() {
    // given
    UpdateTodoCommand command =
        new UpdateTodoCommand(null, TODO_ID, "자료구조 3장 학습", null, null, null, null, null);

    // when
    Throwable thrown = catchThrowable(() -> facade.updateTodo(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(categoryTodoQueryService, todoCommandService);
  }

  @Test
  @DisplayName("유효한 사용자 ID와 todoId로 To-do 삭제를 요청하면 삭제 서비스를 호출한다")
  void deletesTodo() {
    // when
    facade.deleteTodo(USER_ID, TODO_ID);

    // then
    verify(todoCommandService).deleteTodo(USER_ID, TODO_ID);
  }

  @Test
  @DisplayName("To-do 삭제 시 사용자 ID가 없으면 INVALID_ACCESS_TOKEN으로 거부한다")
  void rejectsDeleteWithoutUserId() {
    // when
    Throwable thrown = catchThrowable(() -> facade.deleteTodo(" ", TODO_ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(todoCommandService);
  }

  @Test
  @DisplayName("To-do 삭제 시 todoId가 0 이하이면 삭제 서비스 호출 전에 INVALID_TODO_ID로 거부한다")
  void rejectsDeleteWithInvalidTodoId() {
    // when
    Throwable thrown = catchThrowable(() -> facade.deleteTodo(USER_ID, 0L));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(TodoErrorCode.INVALID_TODO_ID));
    verifyNoInteractions(todoCommandService);
  }

  @Test
  @DisplayName("유효한 사용자 ID와 완료 상태 변경 정보로 요청하면 완료 상태 변경 서비스를 호출한다")
  void updatesTodoCompletion() {
    // given
    UpdateTodoCompletionCommand command = new UpdateTodoCompletionCommand(USER_ID, TODO_ID, true);

    // when
    facade.updateTodoCompletion(command);

    // then
    verify(todoCommandService).updateTodoCompletion(command);
  }

  @Test
  @DisplayName("To-do 완료 상태 변경 시 사용자 ID가 없으면 INVALID_ACCESS_TOKEN으로 거부한다")
  void rejectsUpdateTodoCompletionWithoutUserId() {
    // given
    UpdateTodoCompletionCommand command = new UpdateTodoCompletionCommand(" ", TODO_ID, true);

    // when
    Throwable thrown = catchThrowable(() -> facade.updateTodoCompletion(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(todoCommandService);
  }

  @Test
  @DisplayName("To-do 완료 상태 변경 시 todoId나 isCompleted가 유효하지 않으면 INVALID_REQUEST로 거부한다")
  void rejectsUpdateTodoCompletionWithInvalidCommand() {
    // given
    UpdateTodoCompletionCommand command = new UpdateTodoCompletionCommand(USER_ID, 0L, true);

    // when
    Throwable thrown = catchThrowable(() -> facade.updateTodoCompletion(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(todoCommandService);
  }

  @Test
  @DisplayName("유효한 사용자 ID로 To-do 상세 조회를 요청하면 조회 서비스 결과를 반환한다")
  void getsTodoDetail() {
    // given
    TodoDetailResult expected =
        new TodoDetailResult("자료구조 2장 학습", "전공", TodoPriority.HIGH, 60, DUE_DATE, null, false);
    when(todoQueryService.getTodoDetail(USER_ID, TODO_ID)).thenReturn(expected);

    // when
    TodoDetailResult result = facade.getTodoDetail(USER_ID, TODO_ID);

    // then
    assertThat(result).isEqualTo(expected);
    verify(todoQueryService).getTodoDetail(USER_ID, TODO_ID);
  }

  @Test
  @DisplayName("To-do 상세 조회 시 사용자 ID가 없으면 INVALID_ACCESS_TOKEN으로 거부한다")
  void rejectsGetTodoDetailWithoutUserId() {
    // when
    Throwable thrown = catchThrowable(() -> facade.getTodoDetail(" ", TODO_ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(todoQueryService);
  }

  @Test
  @DisplayName("유효한 사용자 ID로 To-do 목록 조회를 요청하면 조회 서비스 결과를 반환한다")
  void getsTodoList() {
    // given
    TodoListQuery query = new TodoListQuery(USER_ID, null, null, null, null, 0, 20);
    TodoListResult expected = new TodoListResult(List.of(), 0, 20, 0L);
    when(todoQueryService.getTodoList(query)).thenReturn(expected);

    // when
    TodoListResult result = facade.getTodoList(query);

    // then
    assertThat(result).isEqualTo(expected);
    verify(todoQueryService).getTodoList(query);
  }

  @Test
  @DisplayName("To-do 목록 조회 시 사용자 ID가 없으면 INVALID_ACCESS_TOKEN으로 거부한다")
  void rejectsGetTodoListWithoutUserId() {
    // given
    TodoListQuery query = new TodoListQuery(" ", null, null, null, null, 0, 20);

    // when
    Throwable thrown = catchThrowable(() -> facade.getTodoList(query));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(todoQueryService);
  }

  @Test
  @DisplayName("유효한 사용자 ID로 캘린더 조회를 요청하면 조회 서비스 결과를 반환한다")
  void getsCalendarTodos() {
    // given
    TodoCalendarQuery query =
        new TodoCalendarQuery(USER_ID, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31));
    List<TodoCalendarItemResult> expected =
        List.of(new TodoCalendarItemResult(1L, DUE_DATE, "공부공부", true));
    when(todoQueryService.getCalendarTodos(query)).thenReturn(expected);

    // when
    List<TodoCalendarItemResult> result = facade.getCalendarTodos(query);

    // then
    assertThat(result).isEqualTo(expected);
    verify(todoQueryService).getCalendarTodos(query);
  }

  @Test
  @DisplayName("캘린더 조회 시 사용자 ID가 없으면 INVALID_ACCESS_TOKEN으로 거부한다")
  void rejectsGetCalendarTodosWithoutUserId() {
    // given
    TodoCalendarQuery query =
        new TodoCalendarQuery(" ", LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31));

    // when
    Throwable thrown = catchThrowable(() -> facade.getCalendarTodos(query));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(todoQueryService);
  }

  @Test
  @DisplayName("탈퇴 회원의 To-do 생성은 DB 변경 전에 거부한다")
  void rejectsWithdrawnUserWrite() {
    // given
    TodoFacade guarded =
        new TodoFacade(
            todoCommandService, todoQueryService, categoryTodoQueryService, userId -> false);
    CreateTodoCommand command =
        new CreateTodoCommand(USER_ID, "학습", "전공", TodoPriority.HIGH, DUE_DATE, 60, null);

    // when
    Throwable thrown = catchThrowable(() -> guarded.createTodo(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(categoryTodoQueryService, todoCommandService);
  }
}
