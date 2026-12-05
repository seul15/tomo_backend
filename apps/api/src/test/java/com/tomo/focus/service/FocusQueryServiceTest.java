package com.tomo.focus.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.focus.entity.FocusInterval;
import com.tomo.focus.entity.FocusIntervalKind;
import com.tomo.focus.entity.FocusRound;
import com.tomo.focus.entity.FocusSession;
import com.tomo.focus.entity.FocusSessionStatus;
import com.tomo.focus.exception.FocusErrorCode;
import com.tomo.focus.repository.FocusIntervalRepository;
import com.tomo.focus.repository.FocusReflectionNoteProjection;
import com.tomo.focus.repository.FocusRoundRepository;
import com.tomo.focus.repository.FocusSessionRepository;
import com.tomo.focus.service.model.FocusSessionDetailSummary;
import com.tomo.focus.service.model.FocusSessionPeriod;
import com.tomo.focus.service.model.FocusSessionSummaryItem;
import com.tomo.focus.service.model.FocusSessionSummaryPage;
import com.tomo.focus.service.query.FocusSessionListQuery;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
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
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class FocusQueryServiceTest {
  private static final String USER_ID = "user-id";
  private static final List<FocusSessionStatus> TERMINAL_STATUSES =
      List.of(FocusSessionStatus.COMPLETED, FocusSessionStatus.STOPPED);
  private static final Clock FIXED_CLOCK =
      Clock.fixed(Instant.parse("2026-10-13T15:30:00Z"), ZoneOffset.UTC);

  @Mock private FocusSessionRepository focusSessionRepository;
  @Mock private FocusRoundRepository focusRoundRepository;
  @Mock private FocusIntervalRepository focusIntervalRepository;

  private FocusQueryService service;

  @BeforeEach
  void setUp() {
    service =
        new FocusQueryService(
            focusSessionRepository, focusRoundRepository, focusIntervalRepository, FIXED_CLOCK);
  }

  @Test
  @DisplayName("date·page·size가 미전달되면 KST 오늘 기준 DAY 범위와 기본 페이지(0, 20)로 조회한다")
  void usesKstTodayAndDefaultPaginationWhenOptionalParamsOmitted() {
    // given
    FocusSessionListQuery query =
        new FocusSessionListQuery(USER_ID, FocusSessionPeriod.DAY, null, null, null);
    LocalDateTime expectedStartUtc = LocalDateTime.of(2026, 10, 13, 15, 0, 0);
    LocalDateTime expectedEndUtc = LocalDateTime.of(2026, 10, 14, 15, 0, 0);
    when(focusSessionRepository.findTerminalSessionsInPeriod(
            USER_ID, TERMINAL_STATUSES, expectedStartUtc, expectedEndUtc, PageRequest.of(0, 20)))
        .thenReturn(Page.empty(PageRequest.of(0, 20)));

    // when
    FocusSessionSummaryPage result = service.getSessionList(query);

    // then
    assertThat(result.items()).isEmpty();
    assertThat(result.page()).isZero();
    assertThat(result.size()).isEqualTo(20);
    assertThat(result.totalElements()).isZero();
    verify(focusSessionRepository)
        .findTerminalSessionsInPeriod(
            USER_ID, TERMINAL_STATUSES, expectedStartUtc, expectedEndUtc, PageRequest.of(0, 20));
    verifyNoInteractions(focusRoundRepository, focusIntervalRepository);
  }

  @Test
  @DisplayName("WEEK 조회에서 일요일 기준일을 전달하면 해당 주 월요일~일요일(KST)을 UTC로 변환해 조회한다")
  void resolvesIsoWeekBoundariesForSundayInKst() {
    // given
    LocalDate sunday = LocalDate.of(2026, 10, 18);
    FocusSessionListQuery query =
        new FocusSessionListQuery(USER_ID, FocusSessionPeriod.WEEK, sunday, 1, 10);
    LocalDateTime expectedStartUtc = LocalDateTime.of(2026, 10, 11, 15, 0, 0);
    LocalDateTime expectedEndUtc = LocalDateTime.of(2026, 10, 18, 15, 0, 0);
    when(focusSessionRepository.findTerminalSessionsInPeriod(
            USER_ID, TERMINAL_STATUSES, expectedStartUtc, expectedEndUtc, PageRequest.of(1, 10)))
        .thenReturn(Page.empty(PageRequest.of(1, 10)));

    // when
    FocusSessionSummaryPage result = service.getSessionList(query);

    // then
    assertThat(result.page()).isEqualTo(1);
    assertThat(result.size()).isEqualTo(10);
    verify(focusSessionRepository)
        .findTerminalSessionsInPeriod(
            USER_ID, TERMINAL_STATUSES, expectedStartUtc, expectedEndUtc, PageRequest.of(1, 10));
  }

  @Test
  @DisplayName("MONTH 조회는 기준일이 속한 달의 1일 00:00~익월 1일 00:00(KST) 범위로 조회한다")
  void resolvesMonthBoundariesInKst() {
    // given
    LocalDate date = LocalDate.of(2026, 10, 13);
    FocusSessionListQuery query =
        new FocusSessionListQuery(USER_ID, FocusSessionPeriod.MONTH, date, 0, 20);
    LocalDateTime expectedStartUtc = LocalDateTime.of(2026, 9, 30, 15, 0, 0);
    LocalDateTime expectedEndUtc = LocalDateTime.of(2026, 10, 31, 15, 0, 0);
    when(focusSessionRepository.findTerminalSessionsInPeriod(
            USER_ID, TERMINAL_STATUSES, expectedStartUtc, expectedEndUtc, PageRequest.of(0, 20)))
        .thenReturn(Page.empty(PageRequest.of(0, 20)));

    // when
    FocusSessionSummaryPage result = service.getSessionList(query);

    // then
    assertThat(result.items()).isEmpty();
    verify(focusSessionRepository)
        .findTerminalSessionsInPeriod(
            USER_ID, TERMINAL_STATUSES, expectedStartUtc, expectedEndUtc, PageRequest.of(0, 20));
  }

  @Test
  @DisplayName("연장 FOCUS 구간을 합산하고 BREAK·PAUSE를 제외한 분(내림)과 회고·종료 시각을 계산한다")
  void calculatesTotalFocusMinutesEndedAtAndReflections() {
    // given
    LocalDateTime startedAt1 = LocalDateTime.of(2026, 10, 13, 1, 0, 0);
    LocalDateTime roundEndedAt1 = LocalDateTime.of(2026, 10, 13, 2, 10, 0);
    LocalDateTime completedAt1 = roundEndedAt1.plusMinutes(1);
    FocusSession completedSession =
        createSession(
            "session_01",
            101L,
            FocusSessionStatus.COMPLETED,
            2,
            1500,
            300,
            startedAt1,
            completedAt1);

    LocalDateTime startedAt2 = LocalDateTime.of(2026, 10, 13, 0, 0, 0);
    LocalDateTime updatedAt2 = LocalDateTime.of(2026, 10, 13, 0, 12, 0);
    FocusSession stoppedSession =
        createSession(
            "session_02", null, FocusSessionStatus.STOPPED, 4, 1500, 300, startedAt2, updatedAt2);

    PageRequest pageable = PageRequest.of(0, 20);
    when(focusSessionRepository.findTerminalSessionsInPeriod(
            eq(USER_ID), eq(TERMINAL_STATUSES), any(), any(), eq(pageable)))
        .thenReturn(new PageImpl<>(List.of(completedSession, stoppedSession), pageable, 2));

    FocusRound round1 = createRound(10L, "session_01", 1, startedAt1, startedAt1.plusMinutes(30));
    FocusRound round2 =
        createRound(11L, "session_01", 2, startedAt1.plusMinutes(30), roundEndedAt1);
    FocusRound roundWithoutEndedAt = createRound(12L, "session_02", 1, startedAt2, null);
    when(focusRoundRepository.findAllBySessionIdInOrderByRoundNoAsc(
            List.of("session_01", "session_02")))
        .thenReturn(List.of(round1, round2, roundWithoutEndedAt));

    List<FocusInterval> intervals =
        List.of(
            createInterval(10L, FocusIntervalKind.FOCUS, startedAt1, startedAt1.plusMinutes(25)),
            createInterval(
                10L,
                FocusIntervalKind.BREAK,
                startedAt1.plusMinutes(25),
                startedAt1.plusMinutes(30)),
            createInterval(
                11L,
                FocusIntervalKind.FOCUS,
                startedAt1.plusMinutes(30),
                startedAt1.plusMinutes(55)),
            createInterval(
                11L,
                FocusIntervalKind.PAUSE,
                startedAt1.plusMinutes(55),
                startedAt1.plusMinutes(58)),
            createInterval(
                11L,
                FocusIntervalKind.FOCUS,
                startedAt1.plusMinutes(58),
                startedAt1.plusMinutes(68).plusSeconds(59)),
            createInterval(12L, FocusIntervalKind.FOCUS, startedAt2, null));
    when(focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(List.of(10L, 11L, 12L)))
        .thenReturn(intervals);

    FocusReflectionNoteProjection noteProjection =
        new FocusReflectionNoteProjection() {
          @Override
          public Long getRecordId() {
            return 1L;
          }

          @Override
          public String getSessionId() {
            return "session_01";
          }

          @Override
          public String getNote() {
            return "집중이 잘 되었음";
          }
        };
    FocusReflectionNoteProjection nullNoteProjection =
        new FocusReflectionNoteProjection() {
          @Override
          public Long getRecordId() {
            return 2L;
          }

          @Override
          public String getSessionId() {
            return "session_02";
          }

          @Override
          public String getNote() {
            return null;
          }
        };
    when(focusSessionRepository.findReflectionNotesBySessionIds(
            List.of("session_01", "session_02")))
        .thenReturn(List.of(noteProjection, nullNoteProjection));

    // when
    FocusSessionSummaryPage result =
        service.getSessionList(
            new FocusSessionListQuery(
                USER_ID, FocusSessionPeriod.DAY, LocalDate.of(2026, 10, 13), 0, 20));

    // then
    assertThat(result.totalElements()).isEqualTo(2);
    assertThat(result.items()).hasSize(2);

    FocusSessionSummaryItem first = result.items().get(0);
    assertThat(first.sessionId()).isEqualTo("session_01");
    assertThat(first.status()).isEqualTo(FocusSessionStatus.COMPLETED);
    assertThat(first.focusMinutes()).isEqualTo(25);
    assertThat(first.breakMinutes()).isEqualTo(5);
    assertThat(first.repeatCount()).isEqualTo(2);
    assertThat(first.totalFocusMinutes()).isEqualTo(60);
    assertThat(first.todoId()).isEqualTo(101L);
    assertThat(first.recordId()).isEqualTo(1L);
    assertThat(first.reflection()).isEqualTo("집중이 잘 되었음");
    assertThat(first.startedAt()).isEqualTo(OffsetDateTime.of(startedAt1, ZoneOffset.UTC));
    assertThat(first.endedAt()).isEqualTo(OffsetDateTime.of(completedAt1, ZoneOffset.UTC));

    FocusSessionSummaryItem second = result.items().get(1);
    assertThat(second.sessionId()).isEqualTo("session_02");
    assertThat(second.status()).isEqualTo(FocusSessionStatus.STOPPED);
    assertThat(second.totalFocusMinutes()).isZero();
    assertThat(second.todoId()).isNull();
    assertThat(second.recordId()).isEqualTo(2L);
    assertThat(second.reflection()).isNull();
    assertThat(second.startedAt()).isEqualTo(OffsetDateTime.of(startedAt2, ZoneOffset.UTC));
    assertThat(second.endedAt()).isEqualTo(OffsetDateTime.of(updatedAt2, ZoneOffset.UTC));
  }

  @Test
  @DisplayName("회고가 작성되지 않은 세션은 recordId와 reflection을 모두 null로 반환한다")
  void returnsNullRecordIdAndReflectionWhenReflectionDoesNotExist() {
    // given
    LocalDateTime startedAt = LocalDateTime.of(2026, 10, 13, 1, 0, 0);
    LocalDateTime endedAt = LocalDateTime.of(2026, 10, 13, 1, 25, 0);
    FocusSession session =
        createSession(
            "session_no_reflection",
            null,
            FocusSessionStatus.COMPLETED,
            1,
            1500,
            300,
            startedAt,
            endedAt);
    PageRequest pageable = PageRequest.of(0, 20);
    when(focusSessionRepository.findTerminalSessionsInPeriod(
            eq(USER_ID), eq(TERMINAL_STATUSES), any(), any(), eq(pageable)))
        .thenReturn(new PageImpl<>(List.of(session), pageable, 1));
    when(focusRoundRepository.findAllBySessionIdInOrderByRoundNoAsc(
            List.of("session_no_reflection")))
        .thenReturn(List.of());
    when(focusSessionRepository.findReflectionNotesBySessionIds(List.of("session_no_reflection")))
        .thenReturn(List.of());

    // when
    FocusSessionSummaryPage result =
        service.getSessionList(
            new FocusSessionListQuery(
                USER_ID, FocusSessionPeriod.DAY, LocalDate.of(2026, 10, 13), 0, 20));

    // then
    assertThat(result.items()).hasSize(1);
    FocusSessionSummaryItem item = result.items().get(0);
    assertThat(item.recordId()).isNull();
    assertThat(item.reflection()).isNull();
  }

  @Test
  @DisplayName("period 누락·음수 page·0 이하 size 요청은 INVALID_REQUEST를 던진다")
  void rejectsInvalidListQueryParameters() {
    // given
    FocusSessionListQuery missingPeriod =
        new FocusSessionListQuery(USER_ID, null, LocalDate.of(2026, 10, 13), 0, 20);
    FocusSessionListQuery negativePage =
        new FocusSessionListQuery(
            USER_ID, FocusSessionPeriod.DAY, LocalDate.of(2026, 10, 13), -1, 20);
    FocusSessionListQuery zeroSize =
        new FocusSessionListQuery(
            USER_ID, FocusSessionPeriod.DAY, LocalDate.of(2026, 10, 13), 0, 0);

    // when
    Throwable missingPeriodThrown = catchThrowable(() -> service.getSessionList(missingPeriod));
    Throwable negativePageThrown = catchThrowable(() -> service.getSessionList(negativePage));
    Throwable zeroSizeThrown = catchThrowable(() -> service.getSessionList(zeroSize));

    // then
    assertThat(missingPeriodThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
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
    verifyNoInteractions(focusSessionRepository, focusRoundRepository, focusIntervalRepository);
  }

  @Test
  @DisplayName("목록·상세 조회 시 사용자 ID가 비어 있으면 INVALID_ACCESS_TOKEN을 던진다")
  void rejectsBlankUserIdWithInvalidAccessToken() {
    // given
    FocusSessionListQuery blankUserListQuery =
        new FocusSessionListQuery(" ", FocusSessionPeriod.DAY, LocalDate.of(2026, 10, 13), 0, 20);

    // when
    Throwable listThrown = catchThrowable(() -> service.getSessionList(blankUserListQuery));
    Throwable detailThrown =
        catchThrowable(() -> service.getSessionDetail(" ", "session_01J9ABCDEF"));

    // then
    assertThat(listThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    assertThat(detailThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(focusSessionRepository, focusRoundRepository, focusIntervalRepository);
  }

  @Test
  @DisplayName("종료된 집중 세션 상세 조회 시 완료 회차 수와 집중·일시정지·휴식 합계 및 종료 시각을 계산한다")
  void getsCompletedSessionDetailWithIntervalTotals() {
    // given
    LocalDateTime startedAt = LocalDateTime.of(2026, 10, 6, 1, 0, 0);
    LocalDateTime completedAt = startedAt.plusMinutes(76);
    FocusSession session =
        createSession(
            "session_01J9ABCDEF",
            101L,
            FocusSessionStatus.COMPLETED,
            2,
            1500,
            300,
            startedAt,
            completedAt);
    when(focusSessionRepository.findById("session_01J9ABCDEF")).thenReturn(Optional.of(session));

    FocusRound round1 =
        createRoundWithCompletion(
            10L,
            "session_01J9ABCDEF",
            1,
            startedAt,
            startedAt.plusMinutes(25),
            startedAt.plusMinutes(30));
    FocusRound round2 =
        createRoundWithCompletion(
            11L,
            "session_01J9ABCDEF",
            2,
            startedAt.plusMinutes(30),
            startedAt.plusMinutes(60),
            startedAt.plusMinutes(75));
    when(focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc("session_01J9ABCDEF"))
        .thenReturn(List.of(round1, round2));

    List<FocusInterval> intervals =
        List.of(
            createInterval(10L, FocusIntervalKind.FOCUS, startedAt, startedAt.plusMinutes(25)),
            createInterval(
                10L,
                FocusIntervalKind.BREAK,
                startedAt.plusMinutes(25),
                startedAt.plusMinutes(30).plusSeconds(40)),
            createInterval(
                11L, FocusIntervalKind.FOCUS, startedAt.plusMinutes(30), startedAt.plusMinutes(55)),
            createInterval(
                11L,
                FocusIntervalKind.PAUSE,
                startedAt.plusMinutes(55),
                startedAt.plusMinutes(60).plusSeconds(50)),
            createInterval(
                11L,
                FocusIntervalKind.FOCUS,
                startedAt.plusMinutes(60),
                startedAt.plusMinutes(70).plusSeconds(59)));
    when(focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(List.of(10L, 11L)))
        .thenReturn(intervals);

    // when
    FocusSessionDetailSummary result = service.getSessionDetail(USER_ID, "session_01J9ABCDEF");

    // then
    assertThat(result.sessionId()).isEqualTo("session_01J9ABCDEF");
    assertThat(result.status()).isEqualTo(FocusSessionStatus.COMPLETED);
    assertThat(result.focusMinutes()).isEqualTo(25);
    assertThat(result.breakMinutes()).isEqualTo(5);
    assertThat(result.repeatCount()).isEqualTo(2);
    assertThat(result.currentCount()).isEqualTo(2);
    assertThat(result.totalFocusMinutes()).isEqualTo(60);
    assertThat(result.totalPausedMinutes()).isEqualTo(5);
    assertThat(result.totalBreakMinutes()).isEqualTo(5);
    assertThat(result.todoId()).isEqualTo(101L);
    assertThat(result.startedAt()).isEqualTo(OffsetDateTime.of(startedAt, ZoneOffset.UTC));
    assertThat(result.endedAt()).isEqualTo(OffsetDateTime.of(completedAt, ZoneOffset.UTC));
  }

  @Test
  @DisplayName("집중 도중 중단된 세션 상세 조회 시 미완료 회차는 currentCount에서 제외하고 순공시간은 유지한다")
  void excludesIncompleteRoundFromCurrentCountWhenStopped() {
    // given
    LocalDateTime startedAt = LocalDateTime.of(2026, 10, 6, 1, 0, 0);
    LocalDateTime stoppedAt = startedAt.plusMinutes(40);
    FocusSession session =
        createSession(
            "session_stopped_01",
            null,
            FocusSessionStatus.STOPPED,
            4,
            1500,
            300,
            startedAt,
            stoppedAt);
    when(focusSessionRepository.findById("session_stopped_01")).thenReturn(Optional.of(session));

    FocusRound completedRound =
        createRoundWithCompletion(
            20L,
            "session_stopped_01",
            1,
            startedAt,
            startedAt.plusMinutes(25),
            startedAt.plusMinutes(30));
    FocusRound stoppedRound =
        createRoundWithCompletion(
            21L, "session_stopped_01", 2, startedAt.plusMinutes(30), null, stoppedAt);
    when(focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc("session_stopped_01"))
        .thenReturn(List.of(completedRound, stoppedRound));
    when(focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(List.of(20L, 21L)))
        .thenReturn(
            List.of(
                createInterval(20L, FocusIntervalKind.FOCUS, startedAt, startedAt.plusMinutes(25)),
                createInterval(
                    20L,
                    FocusIntervalKind.BREAK,
                    startedAt.plusMinutes(25),
                    startedAt.plusMinutes(30)),
                createInterval(
                    21L,
                    FocusIntervalKind.FOCUS,
                    startedAt.plusMinutes(30),
                    startedAt.plusMinutes(40))));

    // when
    FocusSessionDetailSummary result = service.getSessionDetail(USER_ID, "session_stopped_01");

    // then
    assertThat(result.status()).isEqualTo(FocusSessionStatus.STOPPED);
    assertThat(result.repeatCount()).isEqualTo(4);
    assertThat(result.currentCount()).isEqualTo(1);
    assertThat(result.totalFocusMinutes()).isEqualTo(35);
    assertThat(result.totalPausedMinutes()).isZero();
    assertThat(result.totalBreakMinutes()).isEqualTo(5);
    assertThat(result.todoId()).isNull();
  }

  @Test
  @DisplayName("집중 세션 상세 조회 시 sessionId 형식이 올바르지 않으면 INVALID_SESSION_ID를 던진다")
  void rejectsInvalidSessionIdFormatForDetail() {
    // when
    Throwable blankThrown = catchThrowable(() -> service.getSessionDetail(USER_ID, " "));
    Throwable wrongPrefixThrown =
        catchThrowable(() -> service.getSessionDetail(USER_ID, "invalid_1234"));
    Throwable tooLongThrown =
        catchThrowable(() -> service.getSessionDetail(USER_ID, "session_" + "a".repeat(36)));

    // then
    assertThat(blankThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(FocusErrorCode.INVALID_SESSION_ID));
    assertThat(wrongPrefixThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(FocusErrorCode.INVALID_SESSION_ID));
    assertThat(tooLongThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(FocusErrorCode.INVALID_SESSION_ID));
    verifyNoInteractions(focusSessionRepository, focusRoundRepository, focusIntervalRepository);
  }

  @Test
  @DisplayName("집중 세션 상세 조회 시 세션이 없으면 FOCUS_SESSION_NOT_FOUND를 던진다")
  void rejectsMissingSessionForDetail() {
    // given
    when(focusSessionRepository.findById("session_01J9ABCDEF")).thenReturn(Optional.empty());

    // when
    Throwable thrown =
        catchThrowable(() -> service.getSessionDetail(USER_ID, "session_01J9ABCDEF"));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusErrorCode.FOCUS_SESSION_NOT_FOUND));
  }

  @Test
  @DisplayName("다른 사용자의 집중 세션 상세 조회는 FOCUS_SESSION_RECORD_VIEW_FORBIDDEN을 던진다")
  void rejectsOtherUsersSessionForDetail() {
    // given
    LocalDateTime startedAt = LocalDateTime.of(2026, 10, 6, 1, 0, 0);
    FocusSession otherSession =
        new FocusSession("session_01J9ABCDEF", "other-user", null, 4, 1500, 300, startedAt);
    when(focusSessionRepository.findById("session_01J9ABCDEF"))
        .thenReturn(Optional.of(otherSession));

    // when
    Throwable thrown =
        catchThrowable(() -> service.getSessionDetail(USER_ID, "session_01J9ABCDEF"));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusErrorCode.FOCUS_SESSION_RECORD_VIEW_FORBIDDEN));
    verifyNoInteractions(focusRoundRepository, focusIntervalRepository);
  }

  @Test
  @DisplayName("종료되지 않은 집중 세션의 상세 조회는 FOCUS_SESSION_RECORD_NOT_READY를 던진다")
  void rejectsNonTerminalSessionForDetail() {
    // given
    LocalDateTime startedAt = LocalDateTime.of(2026, 10, 6, 1, 0, 0);
    FocusSession awaitingSession =
        createSession(
            "session_01J9ABCDEF",
            null,
            FocusSessionStatus.AWAITING_EXTENSION,
            4,
            1500,
            300,
            startedAt,
            startedAt.plusMinutes(100));
    when(focusSessionRepository.findById("session_01J9ABCDEF"))
        .thenReturn(Optional.of(awaitingSession));

    // when
    Throwable thrown =
        catchThrowable(() -> service.getSessionDetail(USER_ID, "session_01J9ABCDEF"));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusErrorCode.FOCUS_SESSION_RECORD_NOT_READY));
    verifyNoInteractions(focusRoundRepository, focusIntervalRepository);
  }

  private FocusSession createSession(
      String sessionId,
      Long todoId,
      FocusSessionStatus status,
      int repeatCount,
      int focusSeconds,
      int breakSeconds,
      LocalDateTime startedAt,
      LocalDateTime updatedAt) {
    FocusSession session =
        new FocusSession(
            sessionId, USER_ID, todoId, repeatCount, focusSeconds, breakSeconds, startedAt);
    ReflectionTestUtils.setField(session, "status", status);
    ReflectionTestUtils.setField(session, "updatedAt", updatedAt);
    return session;
  }

  private FocusRound createRound(
      Long roundId, String sessionId, int roundNo, LocalDateTime startedAt, LocalDateTime endedAt) {
    FocusRound round = new FocusRound(sessionId, roundNo, 1500, 300, startedAt);
    ReflectionTestUtils.setField(round, "id", roundId);
    ReflectionTestUtils.setField(round, "endedAt", endedAt);
    return round;
  }

  private FocusRound createRoundWithCompletion(
      Long roundId,
      String sessionId,
      int roundNo,
      LocalDateTime startedAt,
      LocalDateTime focusCompletedAt,
      LocalDateTime endedAt) {
    FocusRound round = createRound(roundId, sessionId, roundNo, startedAt, endedAt);
    ReflectionTestUtils.setField(round, "focusCompletedAt", focusCompletedAt);
    return round;
  }

  private FocusInterval createInterval(
      Long roundId, FocusIntervalKind kind, LocalDateTime startedAt, LocalDateTime endedAt) {
    FocusInterval interval = new FocusInterval(roundId, kind, startedAt);
    ReflectionTestUtils.setField(interval, "endedAt", endedAt);
    return interval;
  }

  @Test
  @DisplayName("알림 노출 제한은 집중 세션 복구 기한을 조회만 하고 회차나 구간을 변경하지 않는다")
  void queriesNotificationSuppressionWithoutUpdatingSession() {
    // given
    LocalDateTime now = LocalDateTime.now(FIXED_CLOCK);
    LocalDateTime cutoff = now.minusSeconds(300);
    when(focusSessionRepository.existsByUserIdAndStatusNotInAndLastSeenAtGreaterThan(
            USER_ID, TERMINAL_STATUSES, cutoff))
        .thenReturn(true);

    // when
    boolean suppressed = service.suppressTodoNotification(USER_ID, now);

    // then
    assertThat(suppressed).isTrue();
    verify(focusSessionRepository)
        .existsByUserIdAndStatusNotInAndLastSeenAtGreaterThan(USER_ID, TERMINAL_STATUSES, cutoff);
    org.mockito.Mockito.verifyNoMoreInteractions(focusSessionRepository);
    verifyNoInteractions(focusRoundRepository, focusIntervalRepository);
  }
}
