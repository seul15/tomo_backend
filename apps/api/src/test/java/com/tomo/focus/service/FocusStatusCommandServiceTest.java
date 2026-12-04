package com.tomo.focus.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.focus.entity.FocusInterval;
import com.tomo.focus.entity.FocusIntervalKind;
import com.tomo.focus.entity.FocusRound;
import com.tomo.focus.entity.FocusSession;
import com.tomo.focus.entity.FocusSessionAction;
import com.tomo.focus.entity.FocusSessionStatus;
import com.tomo.focus.exception.FocusErrorCode;
import com.tomo.focus.repository.FocusIntervalRepository;
import com.tomo.focus.repository.FocusRoundRepository;
import com.tomo.focus.repository.FocusSessionRepository;
import com.tomo.focus.service.command.ChangeFocusSessionStatusCommand;
import com.tomo.focus.service.command.ExtendFocusSessionCommand;
import com.tomo.focus.service.model.ActiveFocusSessionResult;
import com.tomo.focus.service.model.FocusSessionStatusChangeOutcome;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class FocusStatusCommandServiceTest {
  private static final String USER_ID = "user-id";
  private static final String SESSION_ID = "session_01J9ABCDEF";
  private static final LocalDateTime STARTED_AT = LocalDateTime.of(2026, 10, 6, 1, 0);

  @Mock private FocusSessionRepository focusSessionRepository;
  @Mock private FocusRoundRepository focusRoundRepository;
  @Mock private FocusIntervalRepository focusIntervalRepository;
  @Mock private FocusSessionOutboxPublisher outboxPublisher;
  @Mock private ActiveUserWriteLock userFocusSessionLockService;

  private FocusStatusCommandService service;

  @BeforeEach
  void setUp() {
    Clock clock = Clock.fixed(Instant.parse("2026-10-06T01:00:10Z"), ZoneOffset.UTC);
    service =
        new FocusStatusCommandService(
            focusSessionRepository,
            focusRoundRepository,
            focusIntervalRepository,
            outboxPublisher,
            userFocusSessionLockService,
            clock);
  }

  @Test
  @DisplayName("활성 집중 세션이 없으면 접속 갱신 없이 session이 null인 결과를 반환한다")
  void returnsEmptyWhenNoActiveSessionExists() {
    // given
    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(true);
    when(focusSessionRepository.findAllByUserIdAndStatusInForUpdate(eq(USER_ID), anyCollection()))
        .thenReturn(List.of());

    // when
    ActiveFocusSessionResult result = service.findActiveSession(USER_ID);

    // then
    assertThat(result.session()).isNull();
    assertThat(result.serverTime()).isNull();
    verify(focusSessionRepository, never()).recordSuccessfulContact(any(), any());
    verify(outboxPublisher, never()).publish(any(), any());
  }

  @Test
  @DisplayName("활성 집중 세션 조회 권한이 없으면 FOCUS_SESSION_VIEW_FORBIDDEN을 반환한다")
  void rejectsActiveSessionQueryWithoutPermission() {
    // given
    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(false);

    // when
    Throwable thrown = catchThrowable(() -> service.findActiveSession(USER_ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusErrorCode.FOCUS_SESSION_VIEW_FORBIDDEN));
    verify(focusSessionRepository, never())
        .findAllByUserIdAndStatusInForUpdate(any(), anyCollection());
    verify(outboxPublisher, never()).publish(any(), any());
  }

  @Test
  @DisplayName("마지막 확인 후 299,999ms에는 활성 집중 세션을 복구하고 상태 변경 없이 접속과 Outbox만 기록한다")
  void recoversActiveFocusingSessionJustBeforeRecoveryDeadline() {
    // given
    LocalDateTime requestTime = STARTED_AT.plusSeconds(299).plusNanos(999_000_000L);
    service = serviceAt(requestTime);
    FocusSession focusingSession = session(FocusSessionStatus.FOCUSING, STARTED_AT, 0);
    FocusSession contactedSession = session(FocusSessionStatus.FOCUSING, requestTime, 1);
    FocusRound round = round(1, 1500, 300, null, null);
    FocusInterval openFocus = interval(FocusIntervalKind.FOCUS, STARTED_AT, null);
    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(true);
    when(focusSessionRepository.findAllByUserIdAndStatusInForUpdate(eq(USER_ID), anyCollection()))
        .thenReturn(List.of(focusingSession));
    when(focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc(SESSION_ID))
        .thenReturn(List.of(round));
    when(focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(List.of(1L)))
        .thenReturn(List.of(openFocus));
    when(focusSessionRepository.recordSuccessfulContact(SESSION_ID, requestTime)).thenReturn(1);
    when(focusSessionRepository.findByIdForUpdate(SESSION_ID))
        .thenReturn(Optional.of(contactedSession));

    // when
    ActiveFocusSessionResult result = service.findActiveSession(USER_ID);

    // then
    assertThat(result.session()).isNotNull();
    assertThat(result.session().sessionId()).isEqualTo(SESSION_ID);
    assertThat(result.session().status()).isEqualTo(FocusSessionStatus.FOCUSING);
    assertThat(result.session().focusMinutes()).isEqualTo(25);
    assertThat(result.session().breakMinutes()).isEqualTo(5);
    assertThat(result.session().repeatCount()).isEqualTo(3);
    assertThat(result.session().currentCycle()).isEqualTo(1);
    assertThat(result.session().totalCycles()).isEqualTo(3);
    assertThat(result.session().remainingCycles()).isEqualTo(3);
    assertThat(result.session().phaseRemainingSeconds()).isEqualTo(1201);
    assertThat(result.session().phaseEndsAt())
        .isEqualTo(OffsetDateTime.of(STARTED_AT.plusSeconds(1500), ZoneOffset.UTC));
    assertThat(result.session().startedAt())
        .isEqualTo(OffsetDateTime.of(STARTED_AT, ZoneOffset.UTC));
    assertThat(result.serverTime()).isEqualTo(OffsetDateTime.of(requestTime, ZoneOffset.UTC));
    verify(focusSessionRepository, never()).updateStatus(any(), any(), any());
    verify(focusSessionRepository).recordSuccessfulContact(SESSION_ID, requestTime);
    verify(outboxPublisher).publish(contactedSession, requestTime);
  }

  @Test
  @DisplayName("PAUSED 활성 세션 조회는 고정 잔여 초와 null phaseEndsAt을 반환한다")
  void returnsPausedActiveSessionWithFixedRemainingSecondsAndNullPhaseEndsAt() {
    // given
    LocalDateTime requestTime = STARTED_AT.plusSeconds(120);
    service = serviceAt(requestTime);
    FocusSession pausedSession = session(FocusSessionStatus.PAUSED, STARTED_AT.plusSeconds(60), 1);
    FocusSession contactedSession = session(FocusSessionStatus.PAUSED, requestTime, 2);
    FocusRound round = round(1, 1500, 300, null, null);
    FocusInterval closedFocus =
        interval(FocusIntervalKind.FOCUS, STARTED_AT, STARTED_AT.plusSeconds(60));
    FocusInterval openPause = interval(FocusIntervalKind.PAUSE, STARTED_AT.plusSeconds(60), null);
    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(true);
    when(focusSessionRepository.findAllByUserIdAndStatusInForUpdate(eq(USER_ID), anyCollection()))
        .thenReturn(List.of(pausedSession));
    when(focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc(SESSION_ID))
        .thenReturn(List.of(round));
    when(focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(List.of(1L)))
        .thenReturn(List.of(closedFocus, openPause));
    when(focusSessionRepository.recordSuccessfulContact(SESSION_ID, requestTime)).thenReturn(1);
    when(focusSessionRepository.findByIdForUpdate(SESSION_ID))
        .thenReturn(Optional.of(contactedSession));

    // when
    ActiveFocusSessionResult result = service.findActiveSession(USER_ID);

    // then
    assertThat(result.session()).isNotNull();
    assertThat(result.session().status()).isEqualTo(FocusSessionStatus.PAUSED);
    assertThat(result.session().phaseRemainingSeconds()).isEqualTo(1440);
    assertThat(result.session().phaseEndsAt()).isNull();
    verify(focusSessionRepository, never()).updateStatus(any(), any(), any());
    verify(outboxPublisher).publish(contactedSession, requestTime);
  }

  @Test
  @DisplayName("AWAITING_EXTENSION 활성 세션 조회는 remainingCycles 0, 잔여 초 0, phaseEndsAt null을 반환한다")
  void returnsAwaitingExtensionActiveSession() {
    // given
    LocalDateTime requestTime = STARTED_AT.plusSeconds(10);
    FocusSession awaitingSession = session(FocusSessionStatus.AWAITING_EXTENSION, STARTED_AT, 2);
    FocusSession contactedSession = session(FocusSessionStatus.AWAITING_EXTENSION, requestTime, 3);
    FocusRound lastRound = round(3, 1500, 300, STARTED_AT, STARTED_AT);
    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(true);
    when(focusSessionRepository.findAllByUserIdAndStatusInForUpdate(eq(USER_ID), anyCollection()))
        .thenReturn(List.of(awaitingSession));
    when(focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc(SESSION_ID))
        .thenReturn(List.of(lastRound));
    when(focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(List.of(3L)))
        .thenReturn(List.of());
    when(focusSessionRepository.recordSuccessfulContact(SESSION_ID, requestTime)).thenReturn(1);
    when(focusSessionRepository.findByIdForUpdate(SESSION_ID))
        .thenReturn(Optional.of(contactedSession));

    // when
    ActiveFocusSessionResult result = service.findActiveSession(USER_ID);

    // then
    assertThat(result.session()).isNotNull();
    assertThat(result.session().status()).isEqualTo(FocusSessionStatus.AWAITING_EXTENSION);
    assertThat(result.session().currentCycle()).isEqualTo(3);
    assertThat(result.session().totalCycles()).isEqualTo(3);
    assertThat(result.session().repeatCount()).isEqualTo(3);
    assertThat(result.session().remainingCycles()).isZero();
    assertThat(result.session().phaseRemainingSeconds()).isZero();
    assertThat(result.session().phaseEndsAt()).isNull();
    verify(outboxPublisher).publish(contactedSession, requestTime);
  }

  @Test
  @DisplayName("연장 집중 중 활성 세션 조회는 기본 회차를 유지하고 remainingCycles를 0으로 반환한다")
  void keepsRemainingCyclesZeroDuringExtendedFocus() {
    // given
    LocalDateTime extendedStartedAt = STARTED_AT.plusSeconds(1500);
    LocalDateTime requestTime = extendedStartedAt.plusSeconds(60);
    service = serviceAt(requestTime);
    FocusSession extendedSession = session(FocusSessionStatus.FOCUSING, extendedStartedAt, 3);
    FocusSession contactedSession = session(FocusSessionStatus.FOCUSING, requestTime, 4);
    FocusRound extendedRound = round(3, 1800, 300, extendedStartedAt, null);
    FocusInterval closedBasicFocus =
        interval(1L, 3L, FocusIntervalKind.FOCUS, STARTED_AT, extendedStartedAt);
    FocusInterval openExtendedFocus =
        interval(2L, 3L, FocusIntervalKind.FOCUS, extendedStartedAt, null);
    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(true);
    when(focusSessionRepository.findAllByUserIdAndStatusInForUpdate(eq(USER_ID), anyCollection()))
        .thenReturn(List.of(extendedSession));
    when(focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc(SESSION_ID))
        .thenReturn(List.of(extendedRound));
    when(focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(List.of(3L)))
        .thenReturn(List.of(closedBasicFocus, openExtendedFocus));
    when(focusSessionRepository.recordSuccessfulContact(SESSION_ID, requestTime)).thenReturn(1);
    when(focusSessionRepository.findByIdForUpdate(SESSION_ID))
        .thenReturn(Optional.of(contactedSession));

    // when
    ActiveFocusSessionResult result = service.findActiveSession(USER_ID);

    // then
    assertThat(result.session()).isNotNull();
    assertThat(result.session().status()).isEqualTo(FocusSessionStatus.FOCUSING);
    assertThat(result.session().currentCycle()).isEqualTo(3);
    assertThat(result.session().totalCycles()).isEqualTo(3);
    assertThat(result.session().repeatCount()).isEqualTo(3);
    assertThat(result.session().remainingCycles()).isZero();
    assertThat(result.session().phaseRemainingSeconds()).isEqualTo(240);
    assertThat(result.session().phaseEndsAt())
        .isEqualTo(OffsetDateTime.of(extendedStartedAt.plusSeconds(300), ZoneOffset.UTC));
  }

  @Test
  @DisplayName("마지막 확인부터 정확히 300초가 지난 활성 세션 조회는 중단 정산 후 session null을 반환한다")
  void settlesExpiredFocusingSessionAndReturnsNullOnActiveQuery() {
    // given
    LocalDateTime requestTime = STARTED_AT.plusSeconds(300);
    service = serviceAt(requestTime);
    FocusSession session = session(FocusSessionStatus.FOCUSING, STARTED_AT, 0);
    FocusSession stoppedSession = session(FocusSessionStatus.STOPPED, STARTED_AT, 0);
    FocusSession stoppedVersionedSession = session(FocusSessionStatus.STOPPED, STARTED_AT, 1);
    FocusRound round = round(1, 1500, 300, null, null);
    FocusRound endedRound = round(1, 1500, 300, null, STARTED_AT);
    FocusInterval openFocus = interval(FocusIntervalKind.FOCUS, STARTED_AT, null);
    FocusInterval closedFocus = interval(FocusIntervalKind.FOCUS, STARTED_AT, STARTED_AT);
    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(true);
    when(focusSessionRepository.findAllByUserIdAndStatusInForUpdate(eq(USER_ID), anyCollection()))
        .thenReturn(List.of(session));
    when(focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc(SESSION_ID))
        .thenReturn(List.of(round));
    when(focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(List.of(1L)))
        .thenReturn(List.of(openFocus));
    when(focusIntervalRepository.closeOpenInterval(1L, STARTED_AT)).thenReturn(1);
    when(focusIntervalRepository.findById(1L)).thenReturn(Optional.of(closedFocus));
    when(focusRoundRepository.markEnded(1L, STARTED_AT)).thenReturn(1);
    when(focusRoundRepository.findById(1L)).thenReturn(Optional.of(endedRound));
    when(focusSessionRepository.updateStatus(SESSION_ID, FocusSessionStatus.STOPPED, STARTED_AT))
        .thenReturn(1);
    when(focusSessionRepository.incrementEventVersion(SESSION_ID)).thenReturn(1);
    when(focusSessionRepository.findByIdForUpdate(SESSION_ID))
        .thenReturn(Optional.of(stoppedSession), Optional.of(stoppedVersionedSession));

    // when
    ActiveFocusSessionResult result = service.findActiveSession(USER_ID);

    // then
    assertThat(result.session()).isNull();
    assertThat(result.serverTime()).isNull();
    verify(focusSessionRepository, never()).recordSuccessfulContact(any(), any());
    verify(focusSessionRepository).incrementEventVersion(SESSION_ID);
    verify(outboxPublisher).publish(stoppedVersionedSession, requestTime);
  }

  @Test
  @DisplayName("미완료 연장 집중 중 300초가 지나면 기본 집중이 완료되었더라도 STOPPED로 정산한다")
  void settlesIncompleteExtendedFocusAsStoppedOnRecoveryExpiration() {
    // given
    LocalDateTime extendedStartedAt = STARTED_AT.plusSeconds(1500);
    LocalDateTime requestTime = extendedStartedAt.plusSeconds(300);
    service = serviceAt(requestTime);
    FocusSession extendedSession = session(FocusSessionStatus.FOCUSING, extendedStartedAt, 2);
    FocusSession stoppedSession = session(FocusSessionStatus.STOPPED, extendedStartedAt, 2);
    FocusSession stoppedVersionedSession =
        session(FocusSessionStatus.STOPPED, extendedStartedAt, 3);
    FocusRound r1 = round(1, 1500, 300, STARTED_AT, STARTED_AT);
    FocusRound r2 = round(2, 1500, 300, STARTED_AT, STARTED_AT);
    FocusRound r3 = round(3, 1800, 300, extendedStartedAt, null);
    FocusRound endedR3 = round(3, 1800, 300, extendedStartedAt, extendedStartedAt);
    FocusInterval closedBasicFocus =
        interval(1L, 3L, FocusIntervalKind.FOCUS, STARTED_AT, extendedStartedAt);
    FocusInterval openExtendedFocus =
        interval(2L, 3L, FocusIntervalKind.FOCUS, extendedStartedAt, null);
    FocusInterval closedExtendedFocus =
        interval(2L, 3L, FocusIntervalKind.FOCUS, extendedStartedAt, extendedStartedAt);
    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(true);
    when(focusSessionRepository.findAllByUserIdAndStatusInForUpdate(eq(USER_ID), anyCollection()))
        .thenReturn(List.of(extendedSession));
    when(focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc(SESSION_ID))
        .thenReturn(List.of(r1, r2, r3));
    when(focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(List.of(1L, 2L, 3L)))
        .thenReturn(List.of(closedBasicFocus, openExtendedFocus));
    when(focusIntervalRepository.closeOpenInterval(2L, extendedStartedAt)).thenReturn(1);
    when(focusIntervalRepository.findById(2L)).thenReturn(Optional.of(closedExtendedFocus));
    when(focusRoundRepository.markEnded(3L, extendedStartedAt)).thenReturn(1);
    when(focusRoundRepository.findById(3L)).thenReturn(Optional.of(endedR3));
    when(focusSessionRepository.updateStatus(
            SESSION_ID, FocusSessionStatus.STOPPED, extendedStartedAt))
        .thenReturn(1);
    when(focusSessionRepository.incrementEventVersion(SESSION_ID)).thenReturn(1);
    when(focusSessionRepository.findByIdForUpdate(SESSION_ID))
        .thenReturn(Optional.of(stoppedSession), Optional.of(stoppedVersionedSession));

    // when
    ActiveFocusSessionResult result = service.findActiveSession(USER_ID);

    // then
    assertThat(result.session()).isNull();
    verify(focusSessionRepository)
        .updateStatus(SESSION_ID, FocusSessionStatus.STOPPED, extendedStartedAt);
    verify(outboxPublisher).publish(stoppedVersionedSession, requestTime);
  }

  @Test
  @DisplayName("집중 중 PAUSE는 열린 FOCUS를 닫고 남은 시간과 접속 Outbox를 기록한다")
  void pausesFocusAndPublishesOutbox() {
    // given
    FocusSession focusingSession = session(FocusSessionStatus.FOCUSING, STARTED_AT, 0);
    FocusSession pausedSession = session(FocusSessionStatus.PAUSED, STARTED_AT, 0);
    FocusSession contactedSession =
        session(FocusSessionStatus.PAUSED, STARTED_AT.plusSeconds(10), 1);
    FocusRound round = round(1, 1500, 300, null, null);
    FocusInterval openFocus = interval(FocusIntervalKind.FOCUS, STARTED_AT, null);
    FocusInterval closedFocus =
        interval(FocusIntervalKind.FOCUS, STARTED_AT, STARTED_AT.plusSeconds(10));
    prepare(focusingSession, round, openFocus);
    when(focusSessionRepository.updateStatus(
            SESSION_ID, FocusSessionStatus.PAUSED, STARTED_AT.plusSeconds(10)))
        .thenReturn(1);
    when(focusSessionRepository.recordSuccessfulContact(SESSION_ID, STARTED_AT.plusSeconds(10)))
        .thenReturn(1);
    when(focusSessionRepository.findByIdForUpdate(SESSION_ID))
        .thenReturn(
            Optional.of(focusingSession),
            Optional.of(pausedSession),
            Optional.of(contactedSession));
    when(focusIntervalRepository.closeOpenInterval(1L, STARTED_AT.plusSeconds(10))).thenReturn(1);
    when(focusIntervalRepository.findById(1L)).thenReturn(Optional.of(closedFocus));
    when(focusIntervalRepository.saveAndFlush(any(FocusInterval.class)))
        .thenAnswer(invocation -> invocation.<FocusInterval>getArgument(0));

    // when
    FocusSessionStatusChangeOutcome outcome =
        service.changeStatus(
            new ChangeFocusSessionStatusCommand(USER_ID, SESSION_ID, FocusSessionAction.PAUSE));

    // then
    assertThat(outcome.recoveryExpired()).isFalse();
    assertThat(outcome.result().previousStatus()).isEqualTo(FocusSessionStatus.FOCUSING);
    assertThat(outcome.result().status()).isEqualTo(FocusSessionStatus.PAUSED);
    assertThat(outcome.result().phaseRemainingSeconds()).isEqualTo(1490);
    assertThat(outcome.result().phaseEndsAt()).isNull();
    verify(focusIntervalRepository).closeOpenInterval(1L, STARTED_AT.plusSeconds(10));
    verify(focusSessionRepository).recordSuccessfulContact(SESSION_ID, STARTED_AT.plusSeconds(10));
    verify(outboxPublisher).publish(contactedSession, STARTED_AT.plusSeconds(10));
  }

  @Test
  @DisplayName("RESTING 중 PAUSE는 409로 거부하고 접속 확인을 갱신하지 않는다")
  void rejectsPauseDuringBreak() {
    // given
    FocusSession session = session(FocusSessionStatus.RESTING, STARTED_AT, 0);
    FocusRound round = mock(FocusRound.class);
    when(round.getId()).thenReturn(1L);
    when(round.getPlannedBreakSeconds()).thenReturn(300);
    FocusInterval openBreak = interval(FocusIntervalKind.BREAK, STARTED_AT, null);
    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(true);
    when(focusSessionRepository.findByIdForUpdate(SESSION_ID)).thenReturn(Optional.of(session));
    when(focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc(SESSION_ID))
        .thenReturn(List.of(round));
    when(focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(List.of(1L)))
        .thenReturn(List.of(openBreak));

    // when
    Throwable thrown =
        catchThrowable(
            () ->
                service.changeStatus(
                    new ChangeFocusSessionStatusCommand(
                        USER_ID, SESSION_ID, FocusSessionAction.PAUSE)));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusErrorCode.INVALID_FOCUS_SESSION_STATE));
    verify(focusSessionRepository, never()).recordSuccessfulContact(any(), any());
    verify(outboxPublisher, never()).publish(any(), any());
  }

  @Test
  @DisplayName("last_seen_at부터 정확히 300초가 지나면 마지막 확인 시각까지 중단 정산한다")
  void finalizesSessionAtRecoveryDeadline() {
    // given
    service = serviceAt(STARTED_AT.plusMinutes(5));
    FocusSession session = session(FocusSessionStatus.FOCUSING, STARTED_AT, 0);
    FocusSession stoppedSession = session(FocusSessionStatus.STOPPED, STARTED_AT, 0);
    FocusSession stoppedVersionedSession = session(FocusSessionStatus.STOPPED, STARTED_AT, 1);
    FocusRound round = mock(FocusRound.class);
    when(round.getId()).thenReturn(1L);
    when(round.getPlannedFocusSeconds()).thenReturn(1500);
    FocusInterval openFocus = interval(FocusIntervalKind.FOCUS, STARTED_AT, null);
    FocusInterval closedFocus = interval(FocusIntervalKind.FOCUS, STARTED_AT, STARTED_AT);
    FocusRound endedRound = round(1, 1500, 300, null, STARTED_AT);
    prepare(session, round, openFocus);
    when(focusIntervalRepository.closeOpenInterval(1L, STARTED_AT)).thenReturn(1);
    when(focusIntervalRepository.findById(1L)).thenReturn(Optional.of(closedFocus));
    when(focusRoundRepository.markEnded(1L, STARTED_AT)).thenReturn(1);
    when(focusRoundRepository.findById(1L)).thenReturn(Optional.of(endedRound));
    when(focusSessionRepository.updateStatus(SESSION_ID, FocusSessionStatus.STOPPED, STARTED_AT))
        .thenReturn(1);
    when(focusSessionRepository.incrementEventVersion(SESSION_ID)).thenReturn(1);
    when(focusSessionRepository.findByIdForUpdate(SESSION_ID))
        .thenReturn(
            Optional.of(session),
            Optional.of(stoppedSession),
            Optional.of(stoppedVersionedSession));

    // when
    FocusSessionStatusChangeOutcome outcome =
        service.changeStatus(
            new ChangeFocusSessionStatusCommand(USER_ID, SESSION_ID, FocusSessionAction.PAUSE));

    // then
    assertThat(outcome.recoveryExpired()).isTrue();
    verify(focusSessionRepository).incrementEventVersion(SESSION_ID);
    verify(outboxPublisher).publish(stoppedVersionedSession, STARTED_AT.plusMinutes(5));
  }

  @Test
  @DisplayName("마지막 집중 종료 시 COMPLETE는 회차를 0으로 반환한다")
  void completesFinalCycleWithNoRemainingCycles() {
    // given
    FocusSession session = session(FocusSessionStatus.FOCUSING, STARTED_AT, 0);
    FocusSession awaitingSession = session(FocusSessionStatus.AWAITING_EXTENSION, STARTED_AT, 0);
    FocusSession completedSession = session(FocusSessionStatus.COMPLETED, STARTED_AT, 0);
    FocusSession completedVersionedSession = session(FocusSessionStatus.COMPLETED, STARTED_AT, 1);
    FocusRound round = round(3, 10, 300, null, null);
    FocusInterval openFocus = interval(FocusIntervalKind.FOCUS, STARTED_AT, null);
    FocusInterval closedFocus =
        interval(FocusIntervalKind.FOCUS, STARTED_AT, STARTED_AT.plusSeconds(10));
    FocusRound completedRound = round(3, 10, 300, STARTED_AT.plusSeconds(10), null);
    FocusRound endedRound =
        round(3, 10, 300, STARTED_AT.plusSeconds(10), STARTED_AT.plusSeconds(10));
    prepare(session, round, openFocus);
    when(focusIntervalRepository.closeOpenInterval(1L, STARTED_AT.plusSeconds(10))).thenReturn(1);
    when(focusIntervalRepository.findById(1L)).thenReturn(Optional.of(closedFocus));
    when(focusRoundRepository.markFocusCompleted(3L, STARTED_AT.plusSeconds(10))).thenReturn(1);
    when(focusRoundRepository.markEnded(3L, STARTED_AT.plusSeconds(10))).thenReturn(1);
    when(focusRoundRepository.findById(3L))
        .thenReturn(Optional.of(completedRound), Optional.of(endedRound));
    when(focusSessionRepository.updateStatus(
            SESSION_ID, FocusSessionStatus.AWAITING_EXTENSION, STARTED_AT.plusSeconds(10)))
        .thenReturn(1);
    when(focusSessionRepository.updateStatus(
            SESSION_ID, FocusSessionStatus.COMPLETED, STARTED_AT.plusSeconds(10)))
        .thenReturn(1);
    when(focusSessionRepository.incrementEventVersion(SESSION_ID)).thenReturn(1);
    when(focusSessionRepository.findByIdForUpdate(SESSION_ID))
        .thenReturn(
            Optional.of(session),
            Optional.of(awaitingSession),
            Optional.of(completedSession),
            Optional.of(completedVersionedSession));

    // when
    FocusSessionStatusChangeOutcome outcome =
        service.changeStatus(
            new ChangeFocusSessionStatusCommand(USER_ID, SESSION_ID, FocusSessionAction.COMPLETE));

    // then
    assertThat(outcome.result().status()).isEqualTo(FocusSessionStatus.COMPLETED);
    assertThat(outcome.result().currentCycle()).isEqualTo(3);
    assertThat(outcome.result().remainingCycles()).isZero();
    assertThat(outcome.result().phaseRemainingSeconds()).isNull();
    assertThat(outcome.result().phaseEndsAt()).isNull();
    verify(outboxPublisher).publish(completedVersionedSession, STARTED_AT.plusSeconds(10));
  }

  @Test
  @DisplayName("연장 집중 종료 시 기존 완료 시각을 유지하고 세션을 완료한다")
  void completesExtendedFocusWithoutRewritingFocusCompletedAt() {
    // given
    LocalDateTime completedAt = STARTED_AT.plusSeconds(10);
    FocusSession focusingSession = session(FocusSessionStatus.FOCUSING, STARTED_AT, 0);
    FocusSession awaitingSession = session(FocusSessionStatus.AWAITING_EXTENSION, STARTED_AT, 0);
    FocusSession completedSession = session(FocusSessionStatus.COMPLETED, STARTED_AT, 0);
    FocusSession completedVersionedSession = session(FocusSessionStatus.COMPLETED, STARTED_AT, 1);
    FocusRound extendedRound = round(3, 10, 300, STARTED_AT, null);
    FocusRound endedRound = round(3, 10, 300, STARTED_AT, completedAt);
    FocusInterval openFocus = interval(FocusIntervalKind.FOCUS, STARTED_AT, null);
    FocusInterval closedFocus = interval(FocusIntervalKind.FOCUS, STARTED_AT, completedAt);
    prepare(focusingSession, extendedRound, openFocus);
    when(focusIntervalRepository.closeOpenInterval(1L, completedAt)).thenReturn(1);
    when(focusIntervalRepository.findById(1L)).thenReturn(Optional.of(closedFocus));
    when(focusRoundRepository.markEnded(3L, completedAt)).thenReturn(1);
    when(focusRoundRepository.findById(3L)).thenReturn(Optional.of(endedRound));
    when(focusSessionRepository.updateStatus(
            SESSION_ID, FocusSessionStatus.AWAITING_EXTENSION, completedAt))
        .thenReturn(1);
    when(focusSessionRepository.updateStatus(SESSION_ID, FocusSessionStatus.COMPLETED, completedAt))
        .thenReturn(1);
    when(focusSessionRepository.incrementEventVersion(SESSION_ID)).thenReturn(1);
    when(focusSessionRepository.findByIdForUpdate(SESSION_ID))
        .thenReturn(
            Optional.of(focusingSession),
            Optional.of(awaitingSession),
            Optional.of(completedSession),
            Optional.of(completedVersionedSession));

    // when
    FocusSessionStatusChangeOutcome outcome =
        service.changeStatus(
            new ChangeFocusSessionStatusCommand(USER_ID, SESSION_ID, FocusSessionAction.COMPLETE));

    // then
    assertThat(outcome.result().previousStatus()).isEqualTo(FocusSessionStatus.AWAITING_EXTENSION);
    assertThat(outcome.result().status()).isEqualTo(FocusSessionStatus.COMPLETED);
    verify(focusRoundRepository, never()).markFocusCompleted(anyLong(), any());
    verify(focusSessionRepository)
        .updateStatus(SESSION_ID, FocusSessionStatus.AWAITING_EXTENSION, completedAt);
    verify(outboxPublisher).publish(completedVersionedSession, completedAt);
  }

  @Test
  @DisplayName("마지막 기본 집중이 끝난 세션은 같은 회차에 연장 시간을 더하고 FOCUS를 다시 시작한다")
  void extendsLastRoundAndPublishesOutbox() {
    // given
    LocalDateTime changedAt = STARTED_AT.plusSeconds(10);
    FocusSession awaitingSession = session(FocusSessionStatus.AWAITING_EXTENSION, STARTED_AT, 0);
    FocusSession focusingSession = session(FocusSessionStatus.FOCUSING, STARTED_AT, 0);
    FocusSession contactedSession = session(FocusSessionStatus.FOCUSING, changedAt, 1);
    FocusRound completedRound = round(3, 1500, 300, STARTED_AT, STARTED_AT);
    FocusRound extendedRound = round(3, 1800, 300, STARTED_AT, null);
    FocusInterval closedFocus =
        interval(FocusIntervalKind.FOCUS, STARTED_AT, STARTED_AT.plusSeconds(1500));

    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(true);
    when(focusSessionRepository.findByIdForUpdate(SESSION_ID))
        .thenReturn(
            Optional.of(awaitingSession),
            Optional.of(focusingSession),
            Optional.of(contactedSession));
    when(focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc(SESSION_ID))
        .thenReturn(List.of(completedRound));
    when(focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(List.of(3L)))
        .thenReturn(List.of(closedFocus));
    when(focusRoundRepository.extendCompletedFocus(3L, 1500, 1800)).thenReturn(1);
    when(focusRoundRepository.findById(3L)).thenReturn(Optional.of(extendedRound));
    when(focusSessionRepository.updateStatus(SESSION_ID, FocusSessionStatus.FOCUSING, changedAt))
        .thenReturn(1);
    when(focusSessionRepository.recordSuccessfulContact(SESSION_ID, changedAt)).thenReturn(1);
    when(focusIntervalRepository.saveAndFlush(any(FocusInterval.class)))
        .thenAnswer(invocation -> invocation.<FocusInterval>getArgument(0));

    // when
    boolean recoveryExpired =
        service.extendSession(new ExtendFocusSessionCommand(USER_ID, SESSION_ID, 5));

    // then
    assertThat(recoveryExpired).isFalse();
    verify(focusRoundRepository).extendCompletedFocus(3L, 1500, 1800);
    verify(focusSessionRepository).updateStatus(SESSION_ID, FocusSessionStatus.FOCUSING, changedAt);
    verify(focusSessionRepository).recordSuccessfulContact(SESSION_ID, changedAt);
    verify(focusIntervalRepository)
        .saveAndFlush(
            org.mockito.ArgumentMatchers.argThat(
                interval ->
                    interval.getRoundId().equals(3L)
                        && interval.getKind() == FocusIntervalKind.FOCUS
                        && interval.getStartedAt().equals(changedAt)));
    verify(outboxPublisher).publish(contactedSession, changedAt);
  }

  @Test
  @DisplayName("연장 시간이 계획 집중시간의 정수 범위를 넘으면 INVALID_REQUEST로 거부한다")
  void rejectsExtensionWhenPlannedFocusSecondsOverflow() {
    // given
    FocusSession awaitingSession = session(FocusSessionStatus.AWAITING_EXTENSION, STARTED_AT, 0);
    FocusRound completedRound = round(3, Integer.MAX_VALUE, 300, STARTED_AT, STARTED_AT);

    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(true);
    when(focusSessionRepository.findByIdForUpdate(SESSION_ID))
        .thenReturn(Optional.of(awaitingSession));
    when(focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc(SESSION_ID))
        .thenReturn(List.of(completedRound));
    when(focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(List.of(3L)))
        .thenReturn(List.of());

    // when
    Throwable thrown =
        catchThrowable(
            () -> service.extendSession(new ExtendFocusSessionCommand(USER_ID, SESSION_ID, 1)));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verify(focusRoundRepository, never()).extendCompletedFocus(anyLong(), anyInt(), anyInt());
    verify(focusSessionRepository, never()).recordSuccessfulContact(any(), any());
    verify(outboxPublisher, never()).publish(any(), any());
  }

  @Test
  @DisplayName("연장 대기 상태가 아니면 FOCUS_SESSION_EXTENSION_CONFLICT로 거부하고 접속을 갱신하지 않는다")
  void rejectsExtensionOutsideAwaitingState() {
    // given
    FocusSession focusingSession = session(FocusSessionStatus.FOCUSING, STARTED_AT, 0);
    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(true);
    when(focusSessionRepository.findByIdForUpdate(SESSION_ID))
        .thenReturn(Optional.of(focusingSession));

    // when
    Throwable thrown =
        catchThrowable(
            () -> service.extendSession(new ExtendFocusSessionCommand(USER_ID, SESSION_ID, 5)));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusErrorCode.FOCUS_SESSION_EXTENSION_CONFLICT));
    verify(focusSessionRepository, never()).recordSuccessfulContact(any(), any());
    verify(outboxPublisher, never()).publish(any(), any());
  }

  @Test
  @DisplayName("복구 기한 만료 후 연장은 기존 접속 시각까지 정산하고 접속을 갱신하지 않는다")
  void settlesExpiredSessionWithoutRecordingExtensionContact() {
    // given
    LocalDateTime requestTime = STARTED_AT.plusSeconds(300);
    service = serviceAt(requestTime);
    FocusSession awaitingSession = session(FocusSessionStatus.AWAITING_EXTENSION, STARTED_AT, 0);
    FocusSession completedSession = session(FocusSessionStatus.COMPLETED, STARTED_AT, 0);
    FocusSession completedVersionedSession = session(FocusSessionStatus.COMPLETED, STARTED_AT, 1);
    List<FocusRound> completedRounds =
        List.of(
            round(1, 1500, 300, STARTED_AT, STARTED_AT),
            round(2, 1500, 300, STARTED_AT, STARTED_AT),
            round(3, 1500, 300, STARTED_AT, STARTED_AT));

    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(true);
    when(focusSessionRepository.findByIdForUpdate(SESSION_ID))
        .thenReturn(
            Optional.of(awaitingSession),
            Optional.of(completedSession),
            Optional.of(completedVersionedSession));
    when(focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc(SESSION_ID))
        .thenReturn(completedRounds);
    when(focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(List.of(1L, 2L, 3L)))
        .thenReturn(List.of());
    when(focusSessionRepository.updateStatus(SESSION_ID, FocusSessionStatus.COMPLETED, STARTED_AT))
        .thenReturn(1);
    when(focusSessionRepository.incrementEventVersion(SESSION_ID)).thenReturn(1);

    // when
    boolean recoveryExpired =
        service.extendSession(new ExtendFocusSessionCommand(USER_ID, SESSION_ID, 5));

    // then
    assertThat(recoveryExpired).isTrue();
    verify(focusSessionRepository, never()).recordSuccessfulContact(any(), any());
    verify(focusRoundRepository, never()).extendCompletedFocus(anyLong(), anyInt(), anyInt());
    verify(outboxPublisher).publish(completedVersionedSession, requestTime);
  }

  private FocusStatusCommandService serviceAt(LocalDateTime dateTime) {
    return new FocusStatusCommandService(
        focusSessionRepository,
        focusRoundRepository,
        focusIntervalRepository,
        outboxPublisher,
        userFocusSessionLockService,
        Clock.fixed(dateTime.toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
  }

  private void prepare(FocusSession session, FocusRound round, FocusInterval openInterval) {
    when(userFocusSessionLockService.lockUser(USER_ID)).thenReturn(true);
    when(focusSessionRepository.findByIdForUpdate(SESSION_ID)).thenReturn(Optional.of(session));
    when(focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc(SESSION_ID))
        .thenReturn(List.of(round));
    when(focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(List.of(round.getId())))
        .thenReturn(List.of(openInterval));
  }

  private static FocusSession session(
      FocusSessionStatus status, LocalDateTime lastSeenAt, long eventVersion) {
    FocusSession session = mock(FocusSession.class);
    lenient().when(session.getId()).thenReturn(SESSION_ID);
    lenient().when(session.getUserId()).thenReturn(USER_ID);
    lenient().when(session.getStatus()).thenReturn(status);
    lenient().when(session.getLastSeenAt()).thenReturn(lastSeenAt);
    lenient().when(session.getEventVersion()).thenReturn(eventVersion);
    lenient().when(session.getRepeatCount()).thenReturn(3);
    lenient().when(session.getFocusSeconds()).thenReturn(1500);
    lenient().when(session.getBreakSeconds()).thenReturn(300);
    lenient().when(session.getStartedAt()).thenReturn(STARTED_AT);
    return session;
  }

  private static FocusRound round(
      int roundNo,
      int focusSeconds,
      int breakSeconds,
      LocalDateTime focusCompletedAt,
      LocalDateTime endedAt) {
    FocusRound round = mock(FocusRound.class);
    lenient().when(round.getId()).thenReturn((long) roundNo);
    lenient().when(round.getRoundNo()).thenReturn(roundNo);
    lenient().when(round.getPlannedFocusSeconds()).thenReturn(focusSeconds);
    lenient().when(round.getPlannedBreakSeconds()).thenReturn(breakSeconds);
    lenient().when(round.getStartedAt()).thenReturn(STARTED_AT);
    lenient().when(round.getFocusCompletedAt()).thenReturn(focusCompletedAt);
    lenient().when(round.getEndedAt()).thenReturn(endedAt);
    return round;
  }

  private static FocusInterval interval(
      FocusIntervalKind kind, LocalDateTime startedAt, LocalDateTime endedAt) {
    return interval(1L, 1L, kind, startedAt, endedAt);
  }

  private static FocusInterval interval(
      long intervalId,
      long roundId,
      FocusIntervalKind kind,
      LocalDateTime startedAt,
      LocalDateTime endedAt) {
    FocusInterval interval = mock(FocusInterval.class);
    lenient().when(interval.getId()).thenReturn(intervalId);
    lenient().when(interval.getRoundId()).thenReturn(roundId);
    lenient().when(interval.getKind()).thenReturn(kind);
    lenient().when(interval.getStartedAt()).thenReturn(startedAt);
    lenient().when(interval.getEndedAt()).thenReturn(endedAt);
    return interval;
  }
}
