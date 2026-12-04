package com.tomo.retrospective.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.focus.exception.FocusErrorCode;
import com.tomo.focus.service.FocusReflectionSessionQueryService;
import com.tomo.focus.service.model.FocusSessionReflectionAccess;
import com.tomo.retrospective.entity.FocusDistractionCode;
import com.tomo.retrospective.exception.FocusRecordErrorCode;
import com.tomo.retrospective.service.command.CreateFocusReflectionCommand;
import com.tomo.retrospective.service.command.UpdateFocusReflectionCommand;
import com.tomo.retrospective.service.model.FocusReflectionCreateResult;
import com.tomo.retrospective.service.model.FocusReflectionDetailResult;
import com.tomo.retrospective.service.model.FocusReflectionUpdateTarget;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RetrospectiveFacadeTest {
  private static final String USER_ID = "user-id";
  private static final String SESSION_ID = "session_01J9ABCDEF";
  private static final Long RECORD_ID = 1L;

  @Mock private RetrospectiveCommandService retrospectiveCommandService;
  @Mock private RetrospectiveQueryService retrospectiveQueryService;
  @Mock private FocusReflectionSessionQueryService focusReflectionSessionQueryService;

  private RetrospectiveFacade facade;

  @BeforeEach
  void setUp() {
    facade =
        new RetrospectiveFacade(
            retrospectiveCommandService,
            retrospectiveQueryService,
            focusReflectionSessionQueryService,
            userId -> true);
  }

  @Test
  @DisplayName("본인의 종료된 집중 세션이면 회고 작성 서비스에 위임하고 결과를 반환한다")
  void delegatesReflectionCreationWhenSessionAvailable() {
    // given
    CreateFocusReflectionCommand command =
        new CreateFocusReflectionCommand(
            USER_ID,
            SESSION_ID,
            4,
            List.of(FocusDistractionCode.SMARTPHONE_SNS),
            "택배 도착",
            "계획한 내용을 대부분 완료했다.");
    when(focusReflectionSessionQueryService.getSessionForReflection(USER_ID, SESSION_ID))
        .thenReturn(FocusSessionReflectionAccess.AVAILABLE);
    when(retrospectiveCommandService.createReflection(command))
        .thenReturn(new FocusReflectionCreateResult(1L));

    // when
    FocusReflectionCreateResult result = facade.createReflection(command);

    // then
    assertThat(result.recordId()).isEqualTo(1L);
    verify(focusReflectionSessionQueryService).getSessionForReflection(USER_ID, SESSION_ID);
    verify(retrospectiveCommandService).createReflection(command);
  }

  @Test
  @DisplayName("다른 사용자의 집중 세션이면 FOCUS_RECORD_CREATE_FORBIDDEN 예외를 던진다")
  void throwsForbiddenWhenSessionOwnedByAnotherUser() {
    // given
    CreateFocusReflectionCommand command =
        new CreateFocusReflectionCommand(USER_ID, SESSION_ID, 4, null, null, null);
    when(focusReflectionSessionQueryService.getSessionForReflection(USER_ID, SESSION_ID))
        .thenReturn(FocusSessionReflectionAccess.FORBIDDEN);

    // when
    Throwable thrown = catchThrowable(() -> facade.createReflection(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusRecordErrorCode.FOCUS_RECORD_CREATE_FORBIDDEN));
    verifyNoInteractions(retrospectiveCommandService);
  }

  @Test
  @DisplayName("집중 세션이 종료되지 않았으면 FOCUS_SESSION_NOT_COMPLETED 예외를 전파한다")
  void propagatesConflictWhenSessionNotCompleted() {
    // given
    CreateFocusReflectionCommand command =
        new CreateFocusReflectionCommand(USER_ID, SESSION_ID, 4, null, null, null);
    when(focusReflectionSessionQueryService.getSessionForReflection(USER_ID, SESSION_ID))
        .thenThrow(new BusinessException(FocusErrorCode.FOCUS_SESSION_NOT_COMPLETED));

    // when
    Throwable thrown = catchThrowable(() -> facade.createReflection(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusErrorCode.FOCUS_SESSION_NOT_COMPLETED));
    verifyNoInteractions(retrospectiveCommandService);
  }

  @Test
  @DisplayName("집중 세션이 존재하지 않으면 FOCUS_SESSION_NOT_FOUND 예외를 전파한다")
  void propagatesNotFoundWhenSessionMissing() {
    // given
    CreateFocusReflectionCommand command =
        new CreateFocusReflectionCommand(USER_ID, SESSION_ID, 4, null, null, null);
    when(focusReflectionSessionQueryService.getSessionForReflection(USER_ID, SESSION_ID))
        .thenThrow(new BusinessException(FocusErrorCode.FOCUS_SESSION_NOT_FOUND));

    // when
    Throwable thrown = catchThrowable(() -> facade.createReflection(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusErrorCode.FOCUS_SESSION_NOT_FOUND));
    verifyNoInteractions(retrospectiveCommandService);
  }

  @Test
  @DisplayName("command가 null이면 INVALID_REQUEST 예외를 던진다")
  void rejectsNullCommand() {
    // given
    CreateFocusReflectionCommand command = null;

    // when
    Throwable thrown = catchThrowable(() -> facade.createReflection(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(focusReflectionSessionQueryService, retrospectiveCommandService);
  }

  @Test
  @DisplayName("인증 사용자 ID가 비어 있으면 INVALID_ACCESS_TOKEN 예외를 던진다")
  void rejectsBlankUserId() {
    // given
    CreateFocusReflectionCommand command =
        new CreateFocusReflectionCommand(" ", SESSION_ID, 4, null, null, null);

    // when
    Throwable thrown = catchThrowable(() -> facade.createReflection(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(focusReflectionSessionQueryService, retrospectiveCommandService);
  }

  @Test
  @DisplayName("입력값 검증에 실패하면 세션 조회 전에 INVALID_REQUEST 예외를 던진다")
  void validatesCommandBeforeQueryingSession() {
    // given
    CreateFocusReflectionCommand command =
        new CreateFocusReflectionCommand(USER_ID, SESSION_ID, 6, null, null, null);

    // when
    Throwable thrown = catchThrowable(() -> facade.createReflection(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(focusReflectionSessionQueryService, retrospectiveCommandService);
  }

  @Test
  @DisplayName("본인이 작성한 집중 회고이면 소유권 검증 후 회고 수정 서비스에 위임한다")
  void delegatesReflectionUpdateWhenOwned() {
    // given
    UpdateFocusReflectionCommand command =
        new UpdateFocusReflectionCommand(
            USER_ID,
            RECORD_ID,
            5,
            List.of(FocusDistractionCode.FATIGUE),
            "택배 도착",
            "수정된 회고",
            Set.of(
                UpdateFocusReflectionCommand.Field.FOCUS_SCORE,
                UpdateFocusReflectionCommand.Field.DISTRACTIONS,
                UpdateFocusReflectionCommand.Field.OTHER_DISTRACTION,
                UpdateFocusReflectionCommand.Field.NOTE));
    FocusReflectionUpdateTarget target =
        new FocusReflectionUpdateTarget(
            RECORD_ID, SESSION_ID, 4, "기존 방해", "기존 회고", LocalDateTime.of(2026, 10, 6, 1, 0, 0));
    when(retrospectiveCommandService.getReflectionForUpdate(RECORD_ID)).thenReturn(target);
    when(focusReflectionSessionQueryService.isSessionOwner(USER_ID, SESSION_ID)).thenReturn(true);

    // when
    facade.updateReflection(command);

    // then
    verify(retrospectiveCommandService).getReflectionForUpdate(RECORD_ID);
    verify(focusReflectionSessionQueryService).isSessionOwner(USER_ID, SESSION_ID);
    verify(retrospectiveCommandService).updateReflection(command, target);
  }

  @Test
  @DisplayName("다른 사용자가 작성한 집중 회고를 수정하려 하면 FOCUS_RECORD_UPDATE_FORBIDDEN 예외를 던진다")
  void throwsForbiddenWhenUpdatingAnotherUsersReflection() {
    // given
    UpdateFocusReflectionCommand command =
        new UpdateFocusReflectionCommand(
            USER_ID,
            RECORD_ID,
            5,
            null,
            null,
            null,
            Set.of(UpdateFocusReflectionCommand.Field.FOCUS_SCORE));
    FocusReflectionUpdateTarget target =
        new FocusReflectionUpdateTarget(
            RECORD_ID, SESSION_ID, 4, null, null, LocalDateTime.of(2026, 10, 6, 1, 0, 0));
    when(retrospectiveCommandService.getReflectionForUpdate(RECORD_ID)).thenReturn(target);
    when(focusReflectionSessionQueryService.isSessionOwner(USER_ID, SESSION_ID)).thenReturn(false);

    // when
    Throwable thrown = catchThrowable(() -> facade.updateReflection(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusRecordErrorCode.FOCUS_RECORD_UPDATE_FORBIDDEN));
    verify(retrospectiveCommandService, never()).updateReflection(command, target);
  }

  @Test
  @DisplayName("수정할 집중 회고가 존재하지 않으면 FOCUS_RECORD_NOT_FOUND 예외를 전파한다")
  void propagatesNotFoundWhenUpdatingMissingReflection() {
    // given
    UpdateFocusReflectionCommand command =
        new UpdateFocusReflectionCommand(
            USER_ID,
            RECORD_ID,
            5,
            null,
            null,
            null,
            Set.of(UpdateFocusReflectionCommand.Field.FOCUS_SCORE));
    when(retrospectiveCommandService.getReflectionForUpdate(RECORD_ID))
        .thenThrow(new BusinessException(FocusRecordErrorCode.FOCUS_RECORD_NOT_FOUND));

    // when
    Throwable thrown = catchThrowable(() -> facade.updateReflection(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusRecordErrorCode.FOCUS_RECORD_NOT_FOUND));
    verifyNoInteractions(focusReflectionSessionQueryService);
  }

  @Test
  @DisplayName("수정 요청이 null이거나 userId 또는 입력값이 잘못되면 조회 전에 예외를 던진다")
  void validatesUpdateRequestBeforeQuerying() {
    // given
    UpdateFocusReflectionCommand blankUserCommand =
        new UpdateFocusReflectionCommand(
            " ",
            RECORD_ID,
            4,
            null,
            null,
            null,
            Set.of(UpdateFocusReflectionCommand.Field.FOCUS_SCORE));
    UpdateFocusReflectionCommand emptyFieldsCommand =
        new UpdateFocusReflectionCommand(USER_ID, RECORD_ID, null, null, null, null, Set.of());

    // when
    Throwable nullThrown = catchThrowable(() -> facade.updateReflection(null));
    Throwable blankUserThrown = catchThrowable(() -> facade.updateReflection(blankUserCommand));
    Throwable emptyFieldsThrown = catchThrowable(() -> facade.updateReflection(emptyFieldsCommand));

    // then
    assertThat(nullThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    assertThat(blankUserThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    assertThat(emptyFieldsThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(focusReflectionSessionQueryService, retrospectiveCommandService);
  }

  @Test
  @DisplayName("본인이 작성한 집중 회고를 상세 조회하면 소유권 검증 후 상세 결과를 반환한다")
  void returnsReflectionDetailWhenOwned() {
    // given
    FocusReflectionDetailResult detail =
        new FocusReflectionDetailResult(
            SESSION_ID,
            4,
            List.of(FocusDistractionCode.SMARTPHONE_SNS, FocusDistractionCode.FATIGUE),
            "택배 도착",
            "계획한 내용을 대부분 완료했다.");
    when(retrospectiveQueryService.getReflectionDetail(RECORD_ID)).thenReturn(detail);
    when(focusReflectionSessionQueryService.isSessionOwner(USER_ID, SESSION_ID)).thenReturn(true);

    // when
    FocusReflectionDetailResult result = facade.getReflectionDetail(USER_ID, RECORD_ID);

    // then
    assertThat(result).isEqualTo(detail);
    verify(retrospectiveQueryService).getReflectionDetail(RECORD_ID);
    verify(focusReflectionSessionQueryService).isSessionOwner(USER_ID, SESSION_ID);
  }

  @Test
  @DisplayName("다른 사용자가 작성한 집중 회고를 상세 조회하면 FOCUS_RECORD_VIEW_FORBIDDEN 예외를 던진다")
  void throwsForbiddenWhenViewingAnotherUsersReflection() {
    // given
    FocusReflectionDetailResult detail =
        new FocusReflectionDetailResult(SESSION_ID, 4, List.of(), null, null);
    when(retrospectiveQueryService.getReflectionDetail(RECORD_ID)).thenReturn(detail);
    when(focusReflectionSessionQueryService.isSessionOwner(USER_ID, SESSION_ID)).thenReturn(false);

    // when
    Throwable thrown = catchThrowable(() -> facade.getReflectionDetail(USER_ID, RECORD_ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusRecordErrorCode.FOCUS_RECORD_VIEW_FORBIDDEN));
  }

  @Test
  @DisplayName("상세 조회 대상 회고가 없으면 FOCUS_RECORD_NOT_FOUND 예외를 전파한다")
  void propagatesNotFoundWhenViewingMissingReflection() {
    // given
    when(retrospectiveQueryService.getReflectionDetail(RECORD_ID))
        .thenThrow(new BusinessException(FocusRecordErrorCode.FOCUS_RECORD_NOT_FOUND));

    // when
    Throwable thrown = catchThrowable(() -> facade.getReflectionDetail(USER_ID, RECORD_ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusRecordErrorCode.FOCUS_RECORD_NOT_FOUND));
    verifyNoInteractions(focusReflectionSessionQueryService);
  }

  @Test
  @DisplayName("상세 조회 시 userId가 비어 있거나 recordId가 유효하지 않으면 조회 전에 예외를 던진다")
  void validatesDetailQueryInputsBeforeQuerying() {
    // given
    String blankUserId = " ";
    Long invalidRecordId = 0L;

    // when
    Throwable blankUserThrown =
        catchThrowable(() -> facade.getReflectionDetail(blankUserId, RECORD_ID));
    Throwable invalidRecordIdThrown =
        catchThrowable(() -> facade.getReflectionDetail(USER_ID, invalidRecordId));

    // then
    assertThat(blankUserThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    assertThat(invalidRecordIdThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusRecordErrorCode.INVALID_RECORD_ID));
    verifyNoInteractions(retrospectiveQueryService, focusReflectionSessionQueryService);
  }

  @Test
  @DisplayName("탈퇴 회원의 회고 작성은 집중 세션 조회 전 거부한다")
  void rejectsWithdrawnUserWrite() {
    // given
    RetrospectiveFacade guarded =
        new RetrospectiveFacade(
            retrospectiveCommandService,
            retrospectiveQueryService,
            focusReflectionSessionQueryService,
            userId -> false);
    CreateFocusReflectionCommand command =
        new CreateFocusReflectionCommand(USER_ID, SESSION_ID, 4, null, null, null);

    // when
    Throwable thrown = catchThrowable(() -> guarded.createReflection(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(focusReflectionSessionQueryService, retrospectiveCommandService);
  }
}
