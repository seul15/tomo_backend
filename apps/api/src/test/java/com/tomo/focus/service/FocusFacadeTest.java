package com.tomo.focus.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.focus.entity.FocusSessionStatus;
import com.tomo.focus.exception.FocusErrorCode;
import com.tomo.focus.service.command.ExtendFocusSessionCommand;
import com.tomo.focus.service.command.LinkFocusSessionTodoCommand;
import com.tomo.focus.service.command.StartFocusSessionCommand;
import com.tomo.focus.service.model.ActiveFocusSessionResult;
import com.tomo.focus.service.model.FocusSessionDetailResult;
import com.tomo.focus.service.model.FocusSessionDetailSummary;
import com.tomo.focus.service.model.FocusSessionListResult;
import com.tomo.focus.service.model.FocusSessionPeriod;
import com.tomo.focus.service.model.FocusSessionResult;
import com.tomo.focus.service.model.FocusSessionSummaryItem;
import com.tomo.focus.service.model.FocusSessionSummaryPage;
import com.tomo.focus.service.model.FocusSessionTodoLinkResult;
import com.tomo.focus.service.query.FocusSessionListQuery;
import com.tomo.todo.exception.TodoErrorCode;
import com.tomo.todo.service.TodoFocusQueryService;
import com.tomo.todo.service.model.TodoFocusAccess;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class FocusFacadeTest {
  private static final String USER_ID = "user-id";

  @Mock private FocusCommandService focusCommandService;
  @Mock private FocusStatusCommandService focusStatusCommandService;
  @Mock private FocusQueryService focusQueryService;
  @Mock private TodoFocusQueryService todoFocusQueryService;
  @Mock private ActiveUserWriteLock userFocusSessionLockService;

  private FocusFacade focusFacade;

  @BeforeEach
  void setUp() {
    focusFacade =
        new FocusFacade(
            focusCommandService,
            focusStatusCommandService,
            focusQueryService,
            todoFocusQueryService,
            userFocusSessionLockService);
  }

  @Test
  @DisplayName("활성 세션 조회 요청은 상태 변경 서비스로 전달한다")
  void findsActiveSession() {
    // given
    ActiveFocusSessionResult expected = ActiveFocusSessionResult.empty();
    when(focusStatusCommandService.findActiveSession(USER_ID)).thenReturn(expected);

    // when
    ActiveFocusSessionResult result = focusFacade.findActiveSession(USER_ID);

    // then
    assertThat(result).isEqualTo(expected);
    verify(focusStatusCommandService).findActiveSession(USER_ID);
  }

  @Test
  @DisplayName("사용자 ID가 비어 있으면 INVALID_ACCESS_TOKEN으로 활성 세션 조회를 거부한다")
  void rejectsBlankUserIdForActiveSession() {
    // when
    Throwable thrown = catchThrowable(() -> focusFacade.findActiveSession(" "));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(focusStatusCommandService);
  }

  @Test
  @DisplayName("집중 세션 목록 조회 시 연결된 To-do 제목을 일괄 조회해 결합한다")
  void mergesTodoTitlesIntoSessionList() {
    // given
    FocusSessionListQuery query =
        new FocusSessionListQuery(
            USER_ID, FocusSessionPeriod.WEEK, LocalDate.of(2026, 10, 13), 0, 20);
    OffsetDateTime startedAt = OffsetDateTime.parse("2026-10-13T01:00:00Z");
    OffsetDateTime endedAt = OffsetDateTime.parse("2026-10-13T02:55:00Z");
    FocusSessionSummaryPage summaryPage =
        new FocusSessionSummaryPage(
            List.of(
                new FocusSessionSummaryItem(
                    "session_01",
                    FocusSessionStatus.COMPLETED,
                    25,
                    5,
                    4,
                    100,
                    10L,
                    1L,
                    "집중이 잘 되었음",
                    startedAt,
                    endedAt),
                new FocusSessionSummaryItem(
                    "session_02",
                    FocusSessionStatus.STOPPED,
                    25,
                    5,
                    4,
                    30,
                    null,
                    null,
                    null,
                    startedAt.minusHours(2),
                    startedAt.minusHours(1))),
            0,
            20,
            2);
    when(focusQueryService.getSessionList(query)).thenReturn(summaryPage);
    when(todoFocusQueryService.findTodoTitlesByIds(USER_ID, List.of(10L)))
        .thenReturn(Map.of(10L, "API 명세서 작성"));

    // when
    FocusSessionListResult result = focusFacade.getSessionList(query);

    // then
    assertThat(result.page()).isZero();
    assertThat(result.size()).isEqualTo(20);
    assertThat(result.totalElements()).isEqualTo(2);
    assertThat(result.sessions()).hasSize(2);
    assertThat(result.sessions().get(0).todoTitle()).isEqualTo("API 명세서 작성");
    assertThat(result.sessions().get(0).recordId()).isEqualTo(1L);
    assertThat(result.sessions().get(0).reflection()).isEqualTo("집중이 잘 되었음");
    assertThat(result.sessions().get(1).todoTitle()).isNull();
    assertThat(result.sessions().get(1).recordId()).isNull();
    assertThat(result.sessions().get(1).reflection()).isNull();
    verify(todoFocusQueryService).findTodoTitlesByIds(USER_ID, List.of(10L));
  }

  @Test
  @DisplayName("연결된 To-do가 없는 세션 목록 조회는 To-do 조회 서비스를 호출하지 않는다")
  void skipsTodoLookupWhenNoTodoIdsPresent() {
    // given
    FocusSessionListQuery query =
        new FocusSessionListQuery(
            USER_ID, FocusSessionPeriod.DAY, LocalDate.of(2026, 10, 13), 0, 20);
    when(focusQueryService.getSessionList(query))
        .thenReturn(new FocusSessionSummaryPage(List.of(), 0, 20, 0));

    // when
    FocusSessionListResult result = focusFacade.getSessionList(query);

    // then
    assertThat(result.sessions()).isEmpty();
    verifyNoInteractions(todoFocusQueryService);
  }

  @Test
  @DisplayName("세션 목록 조회 조건이 null이거나 사용자 ID가 비어 있으면 예외를 던진다")
  void rejectsInvalidSessionListQueryInFacade() {
    // given
    FocusSessionListQuery blankUserQuery =
        new FocusSessionListQuery(" ", FocusSessionPeriod.DAY, LocalDate.of(2026, 10, 13), 0, 20);

    // when
    Throwable nullQueryThrown = catchThrowable(() -> focusFacade.getSessionList(null));
    Throwable blankUserThrown = catchThrowable(() -> focusFacade.getSessionList(blankUserQuery));

    // then
    assertThat(nullQueryThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    assertThat(blankUserThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(focusQueryService, todoFocusQueryService);
  }

  @Test
  @DisplayName("집중 세션 상세 조회 시 연결된 To-do 제목을 결합해 반환한다")
  void mergesTodoTitleIntoSessionDetail() {
    // given
    OffsetDateTime startedAt = OffsetDateTime.parse("2026-10-06T01:00:00Z");
    OffsetDateTime endedAt = OffsetDateTime.parse("2026-10-06T03:05:00Z");
    when(focusQueryService.getSessionDetail(USER_ID, "session_01J9ABCDEF"))
        .thenReturn(
            new FocusSessionDetailSummary(
                "session_01J9ABCDEF",
                FocusSessionStatus.COMPLETED,
                25,
                5,
                4,
                4,
                100,
                10,
                15,
                10L,
                startedAt,
                endedAt));
    when(todoFocusQueryService.findTodoTitlesByIds(USER_ID, List.of(10L)))
        .thenReturn(Map.of(10L, "API 명세서 작성"));

    // when
    FocusSessionDetailResult result = focusFacade.getSessionDetail(USER_ID, "session_01J9ABCDEF");

    // then
    assertThat(result.sessionId()).isEqualTo("session_01J9ABCDEF");
    assertThat(result.currentCount()).isEqualTo(4);
    assertThat(result.totalFocusMinutes()).isEqualTo(100);
    assertThat(result.totalPausedMinutes()).isEqualTo(10);
    assertThat(result.totalBreakMinutes()).isEqualTo(15);
    assertThat(result.todoTitle()).isEqualTo("API 명세서 작성");
    verify(todoFocusQueryService).findTodoTitlesByIds(USER_ID, List.of(10L));
  }

  @Test
  @DisplayName("연결된 To-do가 없는 세션 상세 조회는 To-do 조회 서비스를 호출하지 않는다")
  void skipsTodoLookupWhenSessionDetailHasNoTodo() {
    // given
    OffsetDateTime startedAt = OffsetDateTime.parse("2026-10-06T01:00:00Z");
    OffsetDateTime endedAt = OffsetDateTime.parse("2026-10-06T01:30:00Z");
    when(focusQueryService.getSessionDetail(USER_ID, "session_01J9ABCDEF"))
        .thenReturn(
            new FocusSessionDetailSummary(
                "session_01J9ABCDEF",
                FocusSessionStatus.STOPPED,
                25,
                5,
                4,
                1,
                25,
                0,
                5,
                null,
                startedAt,
                endedAt));

    // when
    FocusSessionDetailResult result = focusFacade.getSessionDetail(USER_ID, "session_01J9ABCDEF");

    // then
    assertThat(result.todoTitle()).isNull();
    verifyNoInteractions(todoFocusQueryService);
  }

  @Test
  @DisplayName("집중 세션 상세 조회 시 사용자 ID가 비어 있으면 INVALID_ACCESS_TOKEN을 던진다")
  void rejectsBlankUserIdForSessionDetail() {
    // when
    Throwable thrown =
        catchThrowable(() -> focusFacade.getSessionDetail(" ", "session_01J9ABCDEF"));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(focusQueryService, todoFocusQueryService);
  }

  @Test
  @DisplayName("To-do가 없는 요청은 사용자 잠금 후 집중 세션 생성을 요청한다")
  void startsSessionWithoutTodo() {
    // given
    StartFocusSessionCommand command = new StartFocusSessionCommand(USER_ID, 25, 5, 4, null);
    FocusSessionResult expected = new FocusSessionResult("session_01J9ABCDEF");
    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(true);
    when(focusCommandService.startSession(command)).thenReturn(expected);

    // when
    FocusSessionResult result = focusFacade.startSession(command);

    // then
    assertThat(result).isEqualTo(expected);
    verify(userFocusSessionLockService).lockUser(USER_ID);
    verify(focusCommandService).startSession(command);
    verifyNoInteractions(todoFocusQueryService);
  }

  @Test
  @DisplayName("다른 사용자의 To-do는 TODO_ACCESS_FORBIDDEN으로 거부한다")
  void rejectsTodoOwnedByAnotherUser() {
    // given
    StartFocusSessionCommand command = new StartFocusSessionCommand(USER_ID, 25, 5, 4, 1L);
    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(true);
    when(todoFocusQueryService.getTodoFocusAccess(USER_ID, 1L))
        .thenReturn(TodoFocusAccess.FORBIDDEN);

    // when
    Throwable thrown = catchThrowable(() -> focusFacade.startSession(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusErrorCode.TODO_ACCESS_FORBIDDEN));
  }

  @Test
  @DisplayName("없는 To-do는 TODO_NOT_FOUND로 거부한다")
  void rejectsMissingTodo() {
    // given
    StartFocusSessionCommand command = new StartFocusSessionCommand(USER_ID, 25, 5, 4, 1L);
    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(true);
    when(todoFocusQueryService.getTodoFocusAccess(USER_ID, 1L))
        .thenThrow(new BusinessException(TodoErrorCode.TODO_NOT_FOUND));

    // when
    Throwable thrown = catchThrowable(() -> focusFacade.startSession(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(TodoErrorCode.TODO_NOT_FOUND));
  }

  @Test
  @DisplayName("소유한 진행 중 세션에 본인 To-do를 연결하고 세션 정보를 반환한다")
  void linksTodoToOwnedSession() {
    // given
    LinkFocusSessionTodoCommand command =
        new LinkFocusSessionTodoCommand(USER_ID, "session_01J9ABCDEF", 1L);
    FocusSessionTodoLinkResult expected =
        new FocusSessionTodoLinkResult(
            command.sessionId(),
            FocusSessionStatus.FOCUSING,
            25,
            5,
            4,
            OffsetDateTime.of(2026, 10, 6, 1, 0, 0, 0, ZoneOffset.UTC));
    when(focusCommandService.getSessionForTodoLink(command)).thenReturn(expected);
    when(todoFocusQueryService.getTodoFocusAccess(USER_ID, 1L))
        .thenReturn(TodoFocusAccess.AVAILABLE);

    // when
    FocusSessionTodoLinkResult result = focusFacade.linkTodo(command);

    // then
    assertThat(result).isEqualTo(expected);
    verify(focusCommandService).linkTodo(command);
  }

  @Test
  @DisplayName("없는 To-do는 TODO_NOT_FOUND로 거부하고 세션 연결을 변경하지 않는다")
  void rejectsMissingTodoForLink() {
    // given
    LinkFocusSessionTodoCommand command =
        new LinkFocusSessionTodoCommand(USER_ID, "session_01J9ABCDEF", 1L);
    when(focusCommandService.getSessionForTodoLink(command))
        .thenReturn(
            new FocusSessionTodoLinkResult(
                command.sessionId(),
                FocusSessionStatus.FOCUSING,
                25,
                5,
                4,
                OffsetDateTime.now(ZoneOffset.UTC)));
    when(todoFocusQueryService.getTodoFocusAccess(USER_ID, 1L))
        .thenThrow(new BusinessException(TodoErrorCode.TODO_NOT_FOUND));

    // when
    Throwable thrown = catchThrowable(() -> focusFacade.linkTodo(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(TodoErrorCode.TODO_NOT_FOUND));
    verify(focusCommandService, org.mockito.Mockito.never()).linkTodo(command);
  }

  @Test
  @DisplayName("다른 사용자의 To-do는 FOCUS_SESSION_TODO_LINK_FORBIDDEN으로 거부한다")
  void rejectsTodoOwnedByAnotherUserForLink() {
    // given
    LinkFocusSessionTodoCommand command =
        new LinkFocusSessionTodoCommand(USER_ID, "session_01J9ABCDEF", 1L);
    when(focusCommandService.getSessionForTodoLink(command))
        .thenReturn(
            new FocusSessionTodoLinkResult(
                command.sessionId(),
                FocusSessionStatus.FOCUSING,
                25,
                5,
                4,
                OffsetDateTime.now(ZoneOffset.UTC)));
    when(todoFocusQueryService.getTodoFocusAccess(USER_ID, 1L))
        .thenReturn(TodoFocusAccess.FORBIDDEN);

    // when
    Throwable thrown = catchThrowable(() -> focusFacade.linkTodo(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusErrorCode.FOCUS_SESSION_TODO_LINK_FORBIDDEN));
    verify(focusCommandService, org.mockito.Mockito.never()).linkTodo(command);
  }

  @Test
  @DisplayName("세션 연장 요청은 상태 변경 서비스로 전달한다")
  void extendsFocusSession() {
    // given
    ExtendFocusSessionCommand command =
        new ExtendFocusSessionCommand(USER_ID, "session_01J9ABCDEF", 5);
    when(focusStatusCommandService.extendSession(command)).thenReturn(false);

    // when
    focusFacade.extendSession(command);

    // then
    verify(focusStatusCommandService).extendSession(command);
  }

  @Test
  @DisplayName("복구 기한이 지난 세션의 연장 요청은 FOCUS_SESSION_EXTENSION_CONFLICT로 거부한다")
  void rejectsExtensionAfterRecoveryDeadline() {
    // given
    ExtendFocusSessionCommand command =
        new ExtendFocusSessionCommand(USER_ID, "session_01J9ABCDEF", 5);
    when(focusStatusCommandService.extendSession(command)).thenReturn(true);

    // when
    Throwable thrown = catchThrowable(() -> focusFacade.extendSession(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusErrorCode.FOCUS_SESSION_EXTENSION_CONFLICT));
  }
}
