package com.tomo.todo.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.todo.entity.Todo;
import com.tomo.todo.entity.TodoPriority;
import com.tomo.todo.exception.TodoErrorCode;
import com.tomo.todo.repository.TodoRepository;
import com.tomo.todo.service.command.CreateTodoCommand;
import com.tomo.todo.service.command.UpdateTodoCommand;
import com.tomo.todo.service.command.UpdateTodoCompletionCommand;
import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

@ExtendWith(MockitoExtension.class)
class TodoCommandServiceTest {
  private static final String USER_ID = "user-id";
  private static final Long TODO_ID = 1L;
  private static final LocalDate DUE_DATE = LocalDate.of(2026, 10, 6);

  @Mock private TodoRepository todoRepository;
  @Mock private TodoAccessService todoAccessService;

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-10-06T00:00:00Z"), ZoneOffset.UTC);

  private TodoCommandService service;

  @BeforeEach
  void setUp() {
    service = new TodoCommandService(todoRepository, todoAccessService, CLOCK);
  }

  @Test
  @DisplayName("필수 정보와 알림 시각이 유효하면 알림 시각을 UTC로 변환해 저장한다")
  void createsTodoWithUtcReminder() {
    // given
    OffsetDateTime kstReminder = OffsetDateTime.of(2026, 10, 6, 18, 0, 0, 0, ZoneOffset.ofHours(9));
    CreateTodoCommand command =
        new CreateTodoCommand(
            USER_ID, "자료구조 2장 학습", "전공", TodoPriority.HIGH, DUE_DATE, 60, kstReminder);

    // when
    service.createTodo(command);

    // then
    ArgumentCaptor<Todo> captor = ArgumentCaptor.forClass(Todo.class);
    verify(todoRepository).saveAndFlush(captor.capture());
    Todo saved = captor.getValue();
    assertThat(saved.getUserId()).isEqualTo(USER_ID);
    assertThat(saved.getTitle()).isEqualTo("자료구조 2장 학습");
    assertThat(saved.getCategoryName()).isEqualTo("전공");
    assertThat(saved.getPriority()).isEqualTo(TodoPriority.HIGH);
    assertThat(saved.getDueDate()).isEqualTo(DUE_DATE);
    assertThat(saved.getEstimatedMinutes()).isEqualTo(60);
    assertThat(saved.getReminderAt()).isEqualTo(LocalDateTime.of(2026, 10, 6, 9, 0, 0));
    assertThat(saved.getReminderActivatedAt()).isEqualTo(LocalDateTime.now(CLOCK));
    assertThat(saved.getCompletedAt()).isNull();
    assertThat(saved.getDeletedAt()).isNull();
    assertThat(saved.getCreatedAt()).isNotNull();
    assertThat(saved.getUpdatedAt()).isEqualTo(saved.getCreatedAt());
  }

  @Test
  @DisplayName("선택 항목인 알림 시각이 null이어도 To-do를 저장한다")
  void createsTodoWithoutReminder() {
    // given
    CreateTodoCommand command =
        new CreateTodoCommand(USER_ID, "자료구조 2장 학습", "전공", TodoPriority.MEDIUM, DUE_DATE, 30, null);

    // when
    service.createTodo(command);

    // then
    ArgumentCaptor<Todo> captor = ArgumentCaptor.forClass(Todo.class);
    verify(todoRepository).saveAndFlush(captor.capture());
    Todo saved = captor.getValue();
    assertThat(saved.getReminderAt()).isNull();
    assertThat(saved.getPriority()).isEqualTo(TodoPriority.MEDIUM);
  }

  @Test
  @DisplayName("유니코드 보조 문자 기준 제목 200자·카테고리 100자 경계값이면 저장한다")
  void createsTodoAtMaxCodePointLength() {
    // given
    String maxTitle = "👑".repeat(200);
    String maxCategory = "📚".repeat(100);
    CreateTodoCommand command =
        new CreateTodoCommand(USER_ID, maxTitle, maxCategory, TodoPriority.LOW, DUE_DATE, 1, null);

    // when
    service.createTodo(command);

    // then
    ArgumentCaptor<Todo> captor = ArgumentCaptor.forClass(Todo.class);
    verify(todoRepository).saveAndFlush(captor.capture());
    Todo saved = captor.getValue();
    assertThat(saved.getTitle()).isEqualTo(maxTitle);
    assertThat(saved.getCategoryName()).isEqualTo(maxCategory);
    assertThat(saved.getEstimatedMinutes()).isEqualTo(1);
  }

  @Test
  @DisplayName("제목이 null이면 INVALID_REQUEST를 던진다")
  void rejectsNullTitle() {
    // given
    CreateTodoCommand command =
        new CreateTodoCommand(USER_ID, null, "전공", TodoPriority.HIGH, DUE_DATE, 60, null);

    // when
    Throwable thrown = catchThrowable(() -> service.createTodo(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(todoRepository);
  }

  @Test
  @DisplayName("제목에 앞뒤 공백이나 줄 바꿈 없는 공백이 포함되면 INVALID_REQUEST를 던진다")
  void rejectsTitleWithSurroundingOrNonBreakingSpaces() {
    // given
    CreateTodoCommand command =
        new CreateTodoCommand(
            USER_ID, "\u00A0자료구조 2장 학습", "전공", TodoPriority.HIGH, DUE_DATE, 60, null);

    // when
    Throwable thrown = catchThrowable(() -> service.createTodo(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(todoRepository);
  }

  @Test
  @DisplayName("제목이 200자를 초과하면 INVALID_REQUEST를 던진다")
  void rejectsTitleExceedingMaxLength() {
    // given
    CreateTodoCommand command =
        new CreateTodoCommand(
            USER_ID, "가".repeat(201), "전공", TodoPriority.HIGH, DUE_DATE, 60, null);

    // when
    Throwable thrown = catchThrowable(() -> service.createTodo(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(todoRepository);
  }

  @Test
  @DisplayName("카테고리가 공백이거나 100자를 초과하면 INVALID_REQUEST를 던진다")
  void rejectsInvalidCategory() {
    // given
    CreateTodoCommand command =
        new CreateTodoCommand(
            USER_ID, "자료구조", "가".repeat(101), TodoPriority.HIGH, DUE_DATE, 60, null);

    // when
    Throwable thrown = catchThrowable(() -> service.createTodo(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(todoRepository);
  }

  @Test
  @DisplayName("우선순위나 마감일이 null이면 INVALID_REQUEST를 던진다")
  void rejectsNullPriorityOrDueDate() {
    // given
    CreateTodoCommand nullPriorityCommand =
        new CreateTodoCommand(USER_ID, "자료구조", "전공", null, DUE_DATE, 60, null);
    CreateTodoCommand nullDueDateCommand =
        new CreateTodoCommand(USER_ID, "자료구조", "전공", TodoPriority.HIGH, null, 60, null);

    // when
    Throwable priorityThrown = catchThrowable(() -> service.createTodo(nullPriorityCommand));
    Throwable dueDateThrown = catchThrowable(() -> service.createTodo(nullDueDateCommand));

    // then
    assertThat(priorityThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    assertThat(dueDateThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(todoRepository);
  }

  @Test
  @DisplayName("예상 학습시간이 null이거나 0 이하이면 INVALID_REQUEST를 던진다")
  void rejectsNullOrNonPositiveEstimatedMinutes() {
    // given
    CreateTodoCommand nullEstimateCommand =
        new CreateTodoCommand(USER_ID, "자료구조", "전공", TodoPriority.HIGH, DUE_DATE, null, null);
    CreateTodoCommand zeroEstimateCommand =
        new CreateTodoCommand(USER_ID, "자료구조", "전공", TodoPriority.HIGH, DUE_DATE, 0, null);

    // when
    Throwable nullThrown = catchThrowable(() -> service.createTodo(nullEstimateCommand));
    Throwable zeroThrown = catchThrowable(() -> service.createTodo(zeroEstimateCommand));

    // then
    assertThat(nullThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    assertThat(zeroThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(todoRepository);
  }

  @Test
  @DisplayName("생성 시 DB 무결성 위반을 동시 요청 충돌로 변환하지 않는다")
  void propagatesDataIntegrityViolation() {
    // given
    CreateTodoCommand command =
        new CreateTodoCommand(USER_ID, "자료구조", "전공", TodoPriority.HIGH, DUE_DATE, 60, null);
    when(todoRepository.saveAndFlush(any(Todo.class)))
        .thenThrow(new DataIntegrityViolationException("Duplicate entry"));

    // when
    Throwable thrown = catchThrowable(() -> service.createTodo(command));

    // then
    assertThat(thrown).isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  @DisplayName("모든 수정 필드가 전달되면 각 필드를 갱신하고 알림 시각을 UTC로 변환해 수정한다")
  void updatesTodoAllFields() {
    // given
    LocalDateTime previousUpdatedAt = LocalDateTime.of(2026, 10, 6, 0, 0, 0);
    Todo existing =
        new Todo(
            USER_ID,
            "자료구조 2장 학습",
            "전공",
            TodoPriority.HIGH,
            DUE_DATE,
            60,
            LocalDateTime.of(2026, 10, 6, 9, 0, 0),
            previousUpdatedAt,
            previousUpdatedAt);
    when(todoAccessService.getOwnedTodoForUpdate(USER_ID, TODO_ID)).thenReturn(existing);
    when(todoRepository.updateTodo(
            eq(TODO_ID),
            eq(USER_ID),
            eq(previousUpdatedAt),
            eq("자료구조 3장 학습"),
            eq("교양"),
            eq(TodoPriority.MEDIUM),
            eq(LocalDate.of(2026, 10, 7)),
            eq(90),
            eq(LocalDateTime.of(2026, 10, 7, 9, 0, 0)),
            eq(LocalDateTime.now(CLOCK)),
            any(LocalDateTime.class)))
        .thenReturn(1);

    UpdateTodoCommand command =
        new UpdateTodoCommand(
            USER_ID,
            TODO_ID,
            "자료구조 3장 학습",
            "교양",
            TodoPriority.MEDIUM,
            LocalDate.of(2026, 10, 7),
            90,
            OffsetDateTime.of(2026, 10, 7, 18, 0, 0, 0, ZoneOffset.ofHours(9)));

    // when
    service.updateTodo(command);

    // then
    verify(todoRepository)
        .updateTodo(
            eq(TODO_ID),
            eq(USER_ID),
            eq(previousUpdatedAt),
            eq("자료구조 3장 학습"),
            eq("교양"),
            eq(TodoPriority.MEDIUM),
            eq(LocalDate.of(2026, 10, 7)),
            eq(90),
            eq(LocalDateTime.of(2026, 10, 7, 9, 0, 0)),
            eq(LocalDateTime.now(CLOCK)),
            any(LocalDateTime.class));
  }

  @Test
  @DisplayName("일부 필드만 전달되면 생략된 필드는 기존 값을 유지하여 수정한다")
  void updatesTodoPartialFields() {
    // given
    LocalDateTime previousUpdatedAt = LocalDateTime.of(2026, 10, 6, 0, 0, 0);
    LocalDateTime existingReminder = LocalDateTime.of(2026, 10, 6, 9, 0, 0);
    Todo existing =
        new Todo(
            USER_ID,
            "자료구조 2장 학습",
            "전공",
            TodoPriority.HIGH,
            DUE_DATE,
            60,
            existingReminder,
            previousUpdatedAt,
            previousUpdatedAt);
    when(todoAccessService.getOwnedTodoForUpdate(USER_ID, TODO_ID)).thenReturn(existing);
    when(todoRepository.updateTodo(
            eq(TODO_ID),
            eq(USER_ID),
            eq(previousUpdatedAt),
            eq("자료구조 3장 학습"),
            eq("전공"),
            eq(TodoPriority.HIGH),
            eq(DUE_DATE),
            eq(60),
            eq(existingReminder),
            eq(previousUpdatedAt),
            any(LocalDateTime.class)))
        .thenReturn(1);

    UpdateTodoCommand command =
        new UpdateTodoCommand(USER_ID, TODO_ID, "자료구조 3장 학습", null, null, null, null, null);

    // when
    service.updateTodo(command);

    // then
    verify(todoRepository)
        .updateTodo(
            eq(TODO_ID),
            eq(USER_ID),
            eq(previousUpdatedAt),
            eq("자료구조 3장 학습"),
            eq("전공"),
            eq(TodoPriority.HIGH),
            eq(DUE_DATE),
            eq(60),
            eq(existingReminder),
            eq(previousUpdatedAt),
            any(LocalDateTime.class));
  }

  @Test
  @DisplayName("알림 시각을 명시적으로 null로 수정하면 기존 알림을 해제한다")
  void clearsReminderWhenExplicitlyNull() {
    // given
    LocalDateTime previousUpdatedAt = LocalDateTime.of(2026, 10, 6, 0, 0, 0);
    Todo existing =
        new Todo(
            USER_ID,
            "자료구조 2장 학습",
            "전공",
            TodoPriority.HIGH,
            DUE_DATE,
            60,
            LocalDateTime.of(2026, 10, 6, 9, 0, 0),
            previousUpdatedAt,
            previousUpdatedAt);
    when(todoAccessService.getOwnedTodoForUpdate(USER_ID, TODO_ID)).thenReturn(existing);
    when(todoRepository.updateTodo(
            eq(TODO_ID),
            eq(USER_ID),
            eq(previousUpdatedAt),
            eq("자료구조 2장 학습"),
            eq("전공"),
            eq(TodoPriority.HIGH),
            eq(DUE_DATE),
            eq(60),
            eq(null),
            eq(null),
            any(LocalDateTime.class)))
        .thenReturn(1);
    UpdateTodoCommand command =
        new UpdateTodoCommand(
            USER_ID,
            TODO_ID,
            null,
            null,
            null,
            null,
            null,
            null,
            Set.of(UpdateTodoCommand.Field.REMINDER_AT));

    // when
    service.updateTodo(command);

    // then
    verify(todoRepository)
        .updateTodo(
            eq(TODO_ID),
            eq(USER_ID),
            eq(previousUpdatedAt),
            eq("자료구조 2장 학습"),
            eq("전공"),
            eq(TodoPriority.HIGH),
            eq(DUE_DATE),
            eq(60),
            eq(null),
            eq(null),
            any(LocalDateTime.class));
  }

  @Test
  @DisplayName("To-do 수정 시 변경할 필드가 하나도 없으면 INVALID_REQUEST를 던진다")
  void rejectsUpdateWithNoFields() {
    // given
    UpdateTodoCommand command =
        new UpdateTodoCommand(USER_ID, TODO_ID, null, null, null, null, null, null);

    // when
    Throwable thrown = catchThrowable(() -> service.updateTodo(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(todoAccessService, todoRepository);
  }

  @Test
  @DisplayName("To-do 수정 시 todoId가 양수가 아니거나 전달된 필드가 유효하지 않으면 INVALID_REQUEST를 던진다")
  void rejectsInvalidUpdateFields() {
    // given
    UpdateTodoCommand zeroIdCommand =
        new UpdateTodoCommand(USER_ID, 0L, "자료구조 3장 학습", null, null, null, null, null);
    UpdateTodoCommand badTitleCommand =
        new UpdateTodoCommand(USER_ID, TODO_ID, " 앞뒤공백 ", null, null, null, null, null);
    UpdateTodoCommand nullTitleCommand =
        new UpdateTodoCommand(
            USER_ID,
            TODO_ID,
            null,
            null,
            null,
            null,
            null,
            null,
            Set.of(UpdateTodoCommand.Field.TITLE));
    UpdateTodoCommand badEstimateCommand =
        new UpdateTodoCommand(USER_ID, TODO_ID, null, null, null, null, 0, null);

    // when
    Throwable zeroIdThrown = catchThrowable(() -> service.updateTodo(zeroIdCommand));
    Throwable badTitleThrown = catchThrowable(() -> service.updateTodo(badTitleCommand));
    Throwable nullTitleThrown = catchThrowable(() -> service.updateTodo(nullTitleCommand));
    Throwable badEstimateThrown = catchThrowable(() -> service.updateTodo(badEstimateCommand));

    // then
    assertThat(zeroIdThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    assertThat(badTitleThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    assertThat(nullTitleThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    assertThat(badEstimateThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(todoAccessService, todoRepository);
  }

  @Test
  @DisplayName("동시 수정으로 갱신된 행 수가 0이면 TODO_UPDATE_CONFLICT를 던진다")
  void throwsUpdateConflictWhenZeroRowsUpdated() {
    // given
    LocalDateTime previousUpdatedAt = LocalDateTime.of(2026, 10, 6, 0, 0, 0);
    Todo existing =
        new Todo(
            USER_ID,
            "자료구조 2장 학습",
            "전공",
            TodoPriority.HIGH,
            DUE_DATE,
            60,
            null,
            null,
            previousUpdatedAt);
    when(todoAccessService.getOwnedTodoForUpdate(USER_ID, TODO_ID)).thenReturn(existing);
    when(todoRepository.updateTodo(
            eq(TODO_ID),
            eq(USER_ID),
            eq(previousUpdatedAt),
            eq("자료구조 3장 학습"),
            eq("전공"),
            eq(TodoPriority.HIGH),
            eq(DUE_DATE),
            eq(60),
            eq(null),
            eq(null),
            any(LocalDateTime.class)))
        .thenReturn(0);

    UpdateTodoCommand command =
        new UpdateTodoCommand(USER_ID, TODO_ID, "자료구조 3장 학습", null, null, null, null, null);

    // when
    Throwable thrown = catchThrowable(() -> service.updateTodo(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(TodoErrorCode.TODO_UPDATE_CONFLICT));
  }

  @Test
  @DisplayName("사용자 소유의 삭제되지 않은 To-do 삭제를 요청하면 deleted_at을 기록해 소프트 삭제한다")
  void deletesTodoWithSoftDelete() {
    // given
    LocalDateTime previousUpdatedAt = LocalDateTime.of(2026, 10, 6, 0, 0, 0);
    Todo existing =
        new Todo(
            USER_ID,
            "자료구조 2장 학습",
            "전공",
            TodoPriority.HIGH,
            DUE_DATE,
            60,
            null,
            null,
            previousUpdatedAt);
    when(todoAccessService.getOwnedTodoForDelete(USER_ID, TODO_ID)).thenReturn(existing);
    when(todoRepository.softDeleteTodo(
            eq(TODO_ID),
            eq(USER_ID),
            eq(previousUpdatedAt),
            any(LocalDateTime.class),
            any(LocalDateTime.class)))
        .thenReturn(1);

    // when
    service.deleteTodo(USER_ID, TODO_ID);

    // then
    verify(todoAccessService).getOwnedTodoForDelete(USER_ID, TODO_ID);
    verify(todoRepository)
        .softDeleteTodo(
            eq(TODO_ID),
            eq(USER_ID),
            eq(previousUpdatedAt),
            any(LocalDateTime.class),
            any(LocalDateTime.class));
  }

  @Test
  @DisplayName("To-do 삭제 시 todoId가 null이거나 0 이하이면 INVALID_TODO_ID를 던진다")
  void rejectsInvalidDeleteTodoId() {
    // when
    Throwable nullIdThrown = catchThrowable(() -> service.deleteTodo(USER_ID, null));
    Throwable zeroIdThrown = catchThrowable(() -> service.deleteTodo(USER_ID, 0L));

    // then
    assertThat(nullIdThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(TodoErrorCode.INVALID_TODO_ID));
    assertThat(zeroIdThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(TodoErrorCode.INVALID_TODO_ID));
    verifyNoInteractions(todoAccessService, todoRepository);
  }

  @Test
  @DisplayName("동시 삭제 요청으로 소프트 삭제된 행 수가 0이면 TODO_DELETE_CONFLICT를 던진다")
  void throwsDeleteConflictWhenZeroRowsSoftDeleted() {
    // given
    LocalDateTime previousUpdatedAt = LocalDateTime.of(2026, 10, 6, 0, 0, 0);
    Todo existing =
        new Todo(
            USER_ID,
            "자료구조 2장 학습",
            "전공",
            TodoPriority.HIGH,
            DUE_DATE,
            60,
            null,
            null,
            previousUpdatedAt);
    when(todoAccessService.getOwnedTodoForDelete(USER_ID, TODO_ID)).thenReturn(existing);
    when(todoRepository.softDeleteTodo(
            eq(TODO_ID),
            eq(USER_ID),
            eq(previousUpdatedAt),
            any(LocalDateTime.class),
            any(LocalDateTime.class)))
        .thenReturn(0);

    // when
    Throwable thrown = catchThrowable(() -> service.deleteTodo(USER_ID, TODO_ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(TodoErrorCode.TODO_DELETE_CONFLICT));
  }

  @Test
  @DisplayName("미완료 To-do에 isCompleted: true를 요청하면 completed_at을 기록해 완료 상태로 변경한다")
  void marksTodoCompleted() {
    // given
    LocalDateTime previousUpdatedAt = LocalDateTime.of(2026, 10, 6, 0, 0, 0);
    Todo existing =
        new Todo(
            USER_ID,
            "자료구조 2장 학습",
            "전공",
            TodoPriority.HIGH,
            DUE_DATE,
            60,
            null,
            null,
            previousUpdatedAt);
    when(todoAccessService.getOwnedTodoForCompletion(USER_ID, TODO_ID)).thenReturn(existing);
    when(todoRepository.updateTodoCompletion(
            eq(TODO_ID),
            eq(USER_ID),
            eq(previousUpdatedAt),
            any(LocalDateTime.class),
            eq(null),
            any(LocalDateTime.class)))
        .thenReturn(1);

    UpdateTodoCompletionCommand command = new UpdateTodoCompletionCommand(USER_ID, TODO_ID, true);

    // when
    service.updateTodoCompletion(command);

    // then
    ArgumentCaptor<LocalDateTime> completedAtCaptor = ArgumentCaptor.forClass(LocalDateTime.class);
    ArgumentCaptor<LocalDateTime> updatedAtCaptor = ArgumentCaptor.forClass(LocalDateTime.class);
    verify(todoRepository)
        .updateTodoCompletion(
            eq(TODO_ID),
            eq(USER_ID),
            eq(previousUpdatedAt),
            completedAtCaptor.capture(),
            eq(null),
            updatedAtCaptor.capture());
    assertThat(completedAtCaptor.getValue()).isNotNull();
    assertThat(completedAtCaptor.getValue()).isEqualTo(updatedAtCaptor.getValue());
  }

  @Test
  @DisplayName("완료된 To-do에 isCompleted: false를 요청하면 completed_at을 null로 해제한다")
  void marksTodoUncompleted() throws Exception {
    // given
    LocalDateTime previousUpdatedAt = LocalDateTime.of(2026, 10, 6, 0, 0, 0);
    Todo existing =
        new Todo(
            USER_ID,
            "자료구조 2장 학습",
            "전공",
            TodoPriority.HIGH,
            DUE_DATE,
            60,
            null,
            null,
            previousUpdatedAt);
    setCompletedAt(existing, LocalDateTime.of(2026, 10, 6, 1, 0, 0));

    when(todoAccessService.getOwnedTodoForCompletion(USER_ID, TODO_ID)).thenReturn(existing);
    when(todoRepository.updateTodoCompletion(
            eq(TODO_ID),
            eq(USER_ID),
            eq(previousUpdatedAt),
            eq(null),
            eq(null),
            any(LocalDateTime.class)))
        .thenReturn(1);

    UpdateTodoCompletionCommand command = new UpdateTodoCompletionCommand(USER_ID, TODO_ID, false);

    // when
    service.updateTodoCompletion(command);

    // then
    verify(todoRepository)
        .updateTodoCompletion(
            eq(TODO_ID),
            eq(USER_ID),
            eq(previousUpdatedAt),
            eq(null),
            eq(null),
            any(LocalDateTime.class));
  }

  @Test
  @DisplayName("이미 완료된 To-do에 isCompleted: true를 재요청하면 TODO_STATE_CONFLICT를 던진다")
  void throwsStateConflictWhenAlreadyCompleted() throws Exception {
    // given
    LocalDateTime previousUpdatedAt = LocalDateTime.of(2026, 10, 6, 0, 0, 0);
    Todo existing =
        new Todo(
            USER_ID,
            "자료구조 2장 학습",
            "전공",
            TodoPriority.HIGH,
            DUE_DATE,
            60,
            null,
            null,
            previousUpdatedAt);
    setCompletedAt(existing, LocalDateTime.of(2026, 10, 6, 1, 0, 0));
    when(todoAccessService.getOwnedTodoForCompletion(USER_ID, TODO_ID)).thenReturn(existing);

    UpdateTodoCompletionCommand command = new UpdateTodoCompletionCommand(USER_ID, TODO_ID, true);

    // when
    Throwable thrown = catchThrowable(() -> service.updateTodoCompletion(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(TodoErrorCode.TODO_STATE_CONFLICT));
    verifyNoInteractions(todoRepository);
  }

  @Test
  @DisplayName("이미 미완료인 To-do에 isCompleted: false를 재요청하면 TODO_STATE_CONFLICT를 던진다")
  void throwsStateConflictWhenAlreadyUncompleted() {
    // given
    LocalDateTime previousUpdatedAt = LocalDateTime.of(2026, 10, 6, 0, 0, 0);
    Todo existing =
        new Todo(
            USER_ID,
            "자료구조 2장 학습",
            "전공",
            TodoPriority.HIGH,
            DUE_DATE,
            60,
            null,
            null,
            previousUpdatedAt);
    when(todoAccessService.getOwnedTodoForCompletion(USER_ID, TODO_ID)).thenReturn(existing);

    UpdateTodoCompletionCommand command = new UpdateTodoCompletionCommand(USER_ID, TODO_ID, false);

    // when
    Throwable thrown = catchThrowable(() -> service.updateTodoCompletion(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(TodoErrorCode.TODO_STATE_CONFLICT));
    verifyNoInteractions(todoRepository);
  }

  @Test
  @DisplayName("완료 상태 변경 동시 요청으로 갱신된 행 수가 0이면 TODO_STATE_CONFLICT를 던진다")
  void throwsStateConflictWhenZeroRowsUpdatedForCompletion() {
    // given
    LocalDateTime previousUpdatedAt = LocalDateTime.of(2026, 10, 6, 0, 0, 0);
    Todo existing =
        new Todo(
            USER_ID,
            "자료구조 2장 학습",
            "전공",
            TodoPriority.HIGH,
            DUE_DATE,
            60,
            null,
            null,
            previousUpdatedAt);
    when(todoAccessService.getOwnedTodoForCompletion(USER_ID, TODO_ID)).thenReturn(existing);
    when(todoRepository.updateTodoCompletion(
            eq(TODO_ID),
            eq(USER_ID),
            eq(previousUpdatedAt),
            any(LocalDateTime.class),
            eq(null),
            any(LocalDateTime.class)))
        .thenReturn(0);

    UpdateTodoCompletionCommand command = new UpdateTodoCompletionCommand(USER_ID, TODO_ID, true);

    // when
    Throwable thrown = catchThrowable(() -> service.updateTodoCompletion(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(TodoErrorCode.TODO_STATE_CONFLICT));
  }

  @Test
  @DisplayName("완료 상태 변경 시 todoId가 0 이하이거나 isCompleted가 null이면 INVALID_REQUEST를 던진다")
  void rejectsInvalidCompletionCommand() {
    // given
    UpdateTodoCompletionCommand zeroIdCommand = new UpdateTodoCompletionCommand(USER_ID, 0L, true);
    UpdateTodoCompletionCommand nullCompletedCommand =
        new UpdateTodoCompletionCommand(USER_ID, TODO_ID, null);

    // when
    Throwable zeroIdThrown = catchThrowable(() -> service.updateTodoCompletion(zeroIdCommand));
    Throwable nullCompletedThrown =
        catchThrowable(() -> service.updateTodoCompletion(nullCompletedCommand));

    // then
    assertThat(zeroIdThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    assertThat(nullCompletedThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(todoAccessService, todoRepository);
  }

  @Test
  @DisplayName("카테고리 이름 수정 시 연결된 삭제되지 않은 To-do들의 카테고리 이름을 새 이름으로 일괄 갱신한다")
  void syncsUpdatedCategoryName() {
    // when
    service.syncUpdatedCategoryName(USER_ID, "전공", "교양");

    // then
    verify(todoRepository)
        .updateCategoryNameByUserIdAndCategoryName(
            eq(USER_ID), eq("전공"), eq("교양"), any(LocalDateTime.class));
  }

  @Test
  @DisplayName("카테고리 삭제 시 연결된 삭제되지 않은 To-do들의 카테고리 이름을 빈 문자열로 초기화한다")
  void clearsDeletedCategoryName() {
    // when
    service.clearDeletedCategoryName(USER_ID, "전공");

    // then
    verify(todoRepository)
        .updateCategoryNameByUserIdAndCategoryName(
            eq(USER_ID),
            eq("전공"),
            eq(TodoCommandService.EMPTY_CATEGORY_NAME),
            any(LocalDateTime.class));
  }

  private static void setCompletedAt(Todo todo, LocalDateTime completedAt) throws Exception {
    Field completedAtField = Todo.class.getDeclaredField("completedAt");
    completedAtField.setAccessible(true);
    completedAtField.set(todo, completedAt);
  }

  @Test
  @DisplayName("현재 또는 과거 알림 시각을 설정하면 입력값은 보존하고 예약을 활성화하지 않는다")
  void keepsPastReminderWithoutActivation() {
    // given
    CreateTodoCommand command =
        new CreateTodoCommand(
            USER_ID,
            "학습",
            "전공",
            TodoPriority.HIGH,
            DUE_DATE,
            60,
            OffsetDateTime.now(CLOCK).minusMinutes(1));

    // when
    service.createTodo(command);

    // then
    ArgumentCaptor<Todo> captor = ArgumentCaptor.forClass(Todo.class);
    verify(todoRepository).saveAndFlush(captor.capture());
    assertThat(captor.getValue().getReminderAt())
        .isEqualTo(LocalDateTime.now(CLOCK).minusMinutes(1));
    assertThat(captor.getValue().getReminderActivatedAt()).isNull();
  }
}
