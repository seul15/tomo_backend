package com.tomo.focus.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.focus.entity.FocusIntervalKind;
import com.tomo.focus.entity.FocusSessionStatus;
import com.tomo.focus.repository.FocusIntervalRepository;
import com.tomo.focus.repository.FocusIntervalStatisticsProjection;
import com.tomo.focus.repository.FocusRoundRepository;
import com.tomo.focus.repository.FocusSessionRepository;
import com.tomo.focus.repository.FocusStatisticsHistoryProjection;
import com.tomo.focus.service.model.FocusSessionPeriod;
import com.tomo.focus.service.model.FocusStatisticsResult;
import com.tomo.focus.service.model.FocusStatisticsResult.ChartPointResult;
import com.tomo.focus.service.model.FocusStatisticsResult.Granularity;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class FocusStatisticsQueryServiceTest {
  private static final String USER_ID = "statistics-user";
  private static final ZoneId KST_ZONE = ZoneId.of("Asia/Seoul");
  private static final List<FocusSessionStatus> TERMINAL_STATUSES =
      List.of(FocusSessionStatus.COMPLETED, FocusSessionStatus.STOPPED);
  private static final List<String> TERMINAL_STATUS_NAMES = List.of("COMPLETED", "STOPPED");
  private static final Clock FIXED_CLOCK =
      Clock.fixed(Instant.parse("2026-10-13T15:30:00Z"), ZoneOffset.UTC);
  private static final LocalDate TODAY = LocalDate.of(2026, 10, 14);
  private static final LocalDateTime DAY_START = LocalDateTime.of(2026, 10, 13, 15, 0);

  @Mock private FocusSessionRepository focusSessionRepository;
  @Mock private FocusRoundRepository focusRoundRepository;
  @Mock private FocusIntervalRepository focusIntervalRepository;

  private FocusQueryService service;

  @BeforeEach
  void setUp() {
    service = createService(FIXED_CLOCK);
  }

  @Test
  @DisplayName("기준일이 없으면 한국 시간 오늘의 24개 시간 구간과 현재 시간 표시를 반환한다")
  void usesKstTodayAndFillsEveryHour() {
    // given
    stubStatistics(DAY_START.minusDays(1), DAY_START, DAY_START.plusDays(1), List.of(), 0, 0);

    // when
    FocusStatisticsResult result =
        service.getFocusStatistics(USER_ID, FocusSessionPeriod.DAY, null);

    // then
    assertThat(result.period()).isEqualTo(FocusSessionPeriod.DAY);
    assertThat(result.startDate()).isEqualTo(TODAY);
    assertThat(result.endDate()).isEqualTo(TODAY);
    assertThat(result.hasRecords()).isFalse();
    assertThat(result.focusSeconds()).isZero();
    assertThat(result.dailyAverageSeconds()).isNull();
    assertThat(result.cumulativeFocusSeconds()).isZero();
    assertThat(result.previousFocusSeconds()).isZero();
    assertThat(result.differenceSeconds()).isZero();
    assertThat(result.granularity()).isEqualTo(Granularity.HOUR);
    assertThat(result.points()).hasSize(24);
    assertThat(result.points().getFirst())
        .isEqualTo(new ChartPointResult("2026-10-14T00:00:00+09:00", "00", 0, true));
    assertThat(result.points().getLast())
        .isEqualTo(new ChartPointResult("2026-10-14T23:00:00+09:00", "23", 0, false));
    assertThat(result.points()).allSatisfy(point -> assertThat(point.focusSeconds()).isZero());
    assertThat(result.points().stream().filter(ChartPointResult::isCurrent)).hasSize(1);
    verifyStatisticsQueries(DAY_START.minusDays(1), DAY_START, DAY_START.plusDays(1));
  }

  @Test
  @DisplayName("현재 기간이 비어도 이전 기간과 누적 집중 시간은 유지한다")
  void keepsHistoricalTotalsWhenSelectedPeriodIsEmpty() {
    // given
    stubStatistics(DAY_START.minusDays(1), DAY_START, DAY_START.plusDays(1), List.of(), 3600, 7200);

    // when
    FocusStatisticsResult result =
        service.getFocusStatistics(USER_ID, FocusSessionPeriod.DAY, TODAY);

    // then
    assertThat(result.hasRecords()).isFalse();
    assertThat(result.focusSeconds()).isZero();
    assertThat(result.previousFocusSeconds()).isEqualTo(3600);
    assertThat(result.differenceSeconds()).isEqualTo(-3600);
    assertThat(result.cumulativeFocusSeconds()).isEqualTo(7200);
  }

  @Test
  @DisplayName("시간 경계에 걸친 집중 구간을 나누고 같은 시간의 여러 기록을 합산한다")
  void splitsIntervalsAndAddsContributionsInTheSameHour() {
    // given
    List<FocusIntervalStatisticsProjection> intervals =
        List.of(
            interval(DAY_START.plusMinutes(30), DAY_START.plusMinutes(90)),
            interval(DAY_START.plusMinutes(10), DAY_START.plusMinutes(20)),
            interval(DAY_START.plusHours(3), DAY_START.plusHours(3).plusSeconds(120)));
    stubStatistics(
        DAY_START.minusDays(1), DAY_START, DAY_START.plusDays(1), intervals, 3600, 10000);

    // when
    FocusStatisticsResult result =
        service.getFocusStatistics(USER_ID, FocusSessionPeriod.DAY, TODAY);

    // then
    assertThat(result.points().get(0).focusSeconds()).isEqualTo(2400);
    assertThat(result.points().get(1).focusSeconds()).isEqualTo(1800);
    assertThat(result.points().get(2).focusSeconds()).isZero();
    assertThat(result.points().get(3).focusSeconds()).isEqualTo(120);
    assertThat(result.focusSeconds()).isEqualTo(4320);
    assertThat(result.differenceSeconds()).isEqualTo(720);
    assertThat(result.cumulativeFocusSeconds()).isEqualTo(14320);
    assertThat(result.hasRecords()).isTrue();
    assertPointTotals(result);
  }

  @Test
  @DisplayName("시간 경계 양쪽의 소수 초를 따로 절삭하여 확정된 1초를 유실하지 않는다")
  void preservesWholeSecondsAcrossHourlyBoundary() {
    // given
    LocalDateTime startedAt = DAY_START.plusHours(1).minusNanos(900_000_000);
    LocalDateTime endedAt = DAY_START.plusHours(1).plusNanos(900_000_000);
    stubStatistics(
        DAY_START.minusDays(1),
        DAY_START,
        DAY_START.plusDays(1),
        List.of(interval(startedAt, endedAt)),
        0,
        0);

    // when
    FocusStatisticsResult result =
        service.getFocusStatistics(USER_ID, FocusSessionPeriod.DAY, TODAY);

    // then
    assertThat(result.focusSeconds()).isEqualTo(1);
    assertThat(result.points().get(0).focusSeconds()).isZero();
    assertThat(result.points().get(1).focusSeconds()).isEqualTo(1);
    assertPointTotals(result);
  }

  @Test
  @DisplayName("조회 시작 전의 소수 초를 포함한 원본 구간 기준으로 자정 이후의 확정 초를 배분한다")
  void preservesWholeSecondsAcrossSelectedPeriodBoundary() {
    // given
    List<FocusIntervalStatisticsProjection> intervals =
        List.of(interval(DAY_START.minusNanos(900_000_000), DAY_START.plusNanos(900_000_000)));
    stubStatistics(DAY_START.minusDays(1), DAY_START, DAY_START.plusDays(1), intervals, 0, 0);

    // when
    FocusStatisticsResult result =
        service.getFocusStatistics(USER_ID, FocusSessionPeriod.DAY, TODAY);

    // then
    assertThat(result.focusSeconds()).isEqualTo(1);
    assertThat(result.points().getFirst().focusSeconds()).isEqualTo(1);
    assertThat(result.cumulativeFocusSeconds()).isEqualTo(1);
    assertPointTotals(result);
  }

  @Test
  @DisplayName("각각 1초 미만인 여러 확정 구간을 합쳐 존재하지 않는 정수 초를 만들지 않는다")
  void doesNotMergeFractionalRemaindersFromDifferentIntervals() {
    // given
    List<FocusIntervalStatisticsProjection> intervals =
        List.of(
            interval(DAY_START.plusNanos(100_000_000), DAY_START.plusNanos(900_000_000)),
            interval(DAY_START.plusSeconds(2), DAY_START.plusSeconds(2).plusNanos(800_000_000)));
    stubStatistics(DAY_START.minusDays(1), DAY_START, DAY_START.plusDays(1), intervals, 0, 0);

    // when
    FocusStatisticsResult result =
        service.getFocusStatistics(USER_ID, FocusSessionPeriod.DAY, TODAY);

    // then
    assertThat(result.focusSeconds()).isZero();
    assertThat(result.hasRecords()).isFalse();
    assertPointTotals(result);
  }

  @Test
  @DisplayName("주간 조회는 연도 경계에서도 월요일부터 일요일까지와 직전 주를 사용한다")
  void normalizesWeekAcrossYearBoundaryAndDividesBySeven() {
    // given
    LocalDateTime startUtc = LocalDateTime.of(2026, 12, 27, 15, 0);
    LocalDateTime endUtc = LocalDateTime.of(2027, 1, 3, 15, 0);
    List<FocusIntervalStatisticsProjection> intervals =
        List.of(
            interval(startUtc, startUtc.plusHours(2)),
            interval(startUtc.plusDays(3), startUtc.plusDays(3).plusHours(1)));
    stubStatistics(startUtc.minusWeeks(1), startUtc, endUtc, intervals, 12600, 50000);

    // when
    FocusStatisticsResult result =
        service.getFocusStatistics(USER_ID, FocusSessionPeriod.WEEK, LocalDate.of(2027, 1, 1));

    // then
    assertThat(result.startDate()).isEqualTo(LocalDate.of(2026, 12, 28));
    assertThat(result.endDate()).isEqualTo(LocalDate.of(2027, 1, 3));
    assertThat(result.granularity()).isEqualTo(Granularity.DAY);
    assertThat(result.points()).hasSize(7);
    assertThat(result.points())
        .extracting(ChartPointResult::label)
        .containsExactly("월", "화", "수", "목", "금", "토", "일");
    assertThat(result.points().getFirst().key()).isEqualTo("2026-12-28");
    assertThat(result.points().getLast().key()).isEqualTo("2027-01-03");
    assertThat(result.points()).noneMatch(ChartPointResult::isCurrent);
    assertThat(result.focusSeconds()).isEqualTo(10800);
    assertThat(result.dailyAverageSeconds()).isEqualTo(1542L);
    assertThat(result.previousFocusSeconds()).isEqualTo(12600);
    assertThat(result.differenceSeconds()).isEqualTo(-1800);
    assertThat(result.cumulativeFocusSeconds()).isEqualTo(60800);
    assertPointTotals(result);
    verifyStatisticsQueries(startUtc.minusWeeks(1), startUtc, endUtc);
  }

  @Test
  @DisplayName("진행 중인 주도 미래 날짜를 포함한 7일로 평균을 나누고 한국 시간 오늘만 강조한다")
  void usesAllDatesOfCurrentWeekForAverage() {
    // given
    LocalDateTime startUtc = LocalDateTime.of(2026, 10, 11, 15, 0);
    LocalDateTime endUtc = LocalDateTime.of(2026, 10, 18, 15, 0);
    stubStatistics(
        startUtc.minusWeeks(1),
        startUtc,
        endUtc,
        List.of(interval(startUtc, startUtc.plusHours(1))),
        0,
        0);

    // when
    FocusStatisticsResult result =
        service.getFocusStatistics(USER_ID, FocusSessionPeriod.WEEK, TODAY);

    // then
    assertThat(result.dailyAverageSeconds()).isEqualTo(514L);
    assertThat(result.points().stream().filter(ChartPointResult::isCurrent))
        .containsExactly(new ChartPointResult("2026-10-14", "수", 0, true));
    assertThat(result.points().getLast().key()).isEqualTo("2026-10-18");
  }

  @ParameterizedTest
  @CsvSource({"2024-02-19,29", "2025-02-19,28", "2026-04-19,30", "2026-12-19,31", "2027-01-19,31"})
  @DisplayName("월간 조회는 윤년과 연도 전환을 반영한 모든 날짜 및 직전 달을 조회한다")
  void includesEveryCalendarDateOfMonth(LocalDate date, int expectedDays) {
    // given
    LocalDate firstDate = date.withDayOfMonth(1);
    LocalDateTime startUtc = firstDate.atStartOfDay().minusHours(9);
    LocalDateTime endUtc = firstDate.plusMonths(1).atStartOfDay().minusHours(9);
    LocalDateTime previousStartUtc = firstDate.minusMonths(1).atStartOfDay().minusHours(9);
    stubStatistics(
        previousStartUtc,
        startUtc,
        endUtc,
        List.of(interval(startUtc, startUtc.plusHours(1))),
        0,
        0);

    // when
    FocusStatisticsResult result =
        service.getFocusStatistics(USER_ID, FocusSessionPeriod.MONTH, date);

    // then
    assertThat(result.startDate()).isEqualTo(firstDate);
    assertThat(result.endDate()).isEqualTo(firstDate.withDayOfMonth(expectedDays));
    assertThat(result.points()).hasSize(expectedDays);
    assertThat(result.points().getFirst().label()).isEqualTo("1");
    assertThat(result.points().getLast().label()).isEqualTo(Integer.toString(expectedDays));
    assertThat(result.points().getLast().key())
        .isEqualTo(firstDate.withDayOfMonth(expectedDays).toString());
    assertThat(result.focusSeconds()).isEqualTo(3600);
    assertThat(result.dailyAverageSeconds()).isEqualTo(3600L / expectedDays);
    assertPointTotals(result);
    verifyStatisticsQueries(previousStartUtc, startUtc, endUtc);
  }

  @Test
  @DisplayName("월간 그래프는 자정을 넘긴 구간의 정수 초를 중복이나 유실 없이 날짜에 배분한다")
  void partitionsWholeSecondsAcrossDailyBuckets() {
    // given
    LocalDateTime monthStart = LocalDateTime.of(2026, 9, 30, 15, 0);
    LocalDateTime midnight = LocalDateTime.of(2026, 10, 13, 15, 0);
    stubStatistics(
        LocalDateTime.of(2026, 8, 31, 15, 0),
        monthStart,
        LocalDateTime.of(2026, 10, 31, 15, 0),
        List.of(interval(midnight.minusNanos(900_000_000), midnight.plusNanos(900_000_000))),
        0,
        0);

    // when
    FocusStatisticsResult result =
        service.getFocusStatistics(USER_ID, FocusSessionPeriod.MONTH, TODAY);

    // then
    assertThat(result.points().get(12).focusSeconds()).isZero();
    assertThat(result.points().get(13).focusSeconds()).isEqualTo(1);
    assertThat(result.points().get(13).isCurrent()).isTrue();
    assertThat(result.focusSeconds()).isEqualTo(1);
    assertThat(result.dailyAverageSeconds()).isZero();
    assertPointTotals(result);
  }

  @ParameterizedTest
  @CsvSource({
    "1988-05-08,1988-05-07T15:00,1988-05-08T14:00,82800,2,0,+09:00",
    "1988-10-09,1988-10-08T14:00,1988-10-09T15:00,90000,2,7200,+10:00",
    "1961-08-10,1961-08-09T15:30,1961-08-10T15:00,84600,0,1800,+08:30"
  })
  @DisplayName("한국 시간대 변경일에도 24개의 고유 시간 구간으로 실제 경과 시간을 보존한다")
  void handlesHistoricalKoreanOffsetChanges(
      LocalDate date,
      LocalDateTime startUtc,
      LocalDateTime endUtc,
      long expectedSeconds,
      int changedHour,
      long expectedHourSeconds,
      String expectedOffset) {
    // given
    LocalDateTime previousStartUtc =
        date.minusDays(1)
            .atStartOfDay(KST_ZONE)
            .withZoneSameInstant(ZoneOffset.UTC)
            .toLocalDateTime();
    stubStatistics(previousStartUtc, startUtc, endUtc, List.of(interval(startUtc, endUtc)), 0, 0);

    // when
    FocusStatisticsResult result =
        service.getFocusStatistics(USER_ID, FocusSessionPeriod.DAY, date);

    // then
    assertThat(result.points()).hasSize(24);
    assertThat(result.points()).extracting(ChartPointResult::key).doesNotHaveDuplicates();
    assertThat(result.points().get(changedHour).focusSeconds()).isEqualTo(expectedHourSeconds);
    String expectedLabel = changedHour == 0 ? "00" : "02";
    assertThat(result.points().get(changedHour).key())
        .isEqualTo(date + "T" + expectedLabel + ":00:00" + expectedOffset);
    assertThat(result.points().get(changedHour).label()).isEqualTo(expectedLabel);
    assertThat(result.focusSeconds()).isEqualTo(expectedSeconds);
    assertThat(result.points()).noneMatch(ChartPointResult::isCurrent);
    assertPointTotals(result);
  }

  @Test
  @DisplayName("수천 년 길이의 원본 구간도 조회하는 하루 안에서만 분할한다")
  void boundsProcessingOfVeryLongIntervalToSelectedDay() {
    // given
    List<FocusIntervalStatisticsProjection> intervals =
        List.of(interval(LocalDateTime.of(1000, 1, 1, 0, 0), LocalDateTime.of(9999, 12, 31, 0, 0)));
    stubStatistics(
        DAY_START.minusDays(1), DAY_START, DAY_START.plusDays(1), intervals, 86400, 1_000_000_000);

    // when
    FocusStatisticsResult result =
        assertTimeoutPreemptively(
            Duration.ofSeconds(3),
            () -> service.getFocusStatistics(USER_ID, FocusSessionPeriod.DAY, TODAY));

    // then
    assertThat(result.focusSeconds()).isEqualTo(86400);
    assertThat(result.points())
        .hasSize(24)
        .allSatisfy(point -> assertThat(point.focusSeconds()).isEqualTo(3600));
    assertPointTotals(result);
    verifyStatisticsQueries(DAY_START.minusDays(1), DAY_START, DAY_START.plusDays(1));
  }

  @Test
  @DisplayName("누적과 이전 집중 시간이 정수 최댓값을 넘어도 long 합계와 음수 차이를 유지한다")
  void preservesTotalsAboveIntegerRange() {
    // given
    stubStatistics(
        DAY_START.minusDays(1),
        DAY_START,
        DAY_START.plusDays(1),
        List.of(interval(DAY_START, DAY_START.plusHours(1))),
        3_000_000_000L,
        6_000_000_000L);

    // when
    FocusStatisticsResult result =
        service.getFocusStatistics(USER_ID, FocusSessionPeriod.DAY, TODAY);

    // then
    assertThat(result.previousFocusSeconds()).isEqualTo(3_000_000_000L);
    assertThat(result.cumulativeFocusSeconds()).isEqualTo(6_000_003_600L);
    assertThat(result.differenceSeconds()).isEqualTo(-2_999_996_400L);
  }

  @Test
  @DisplayName("한국 자정을 넘기는 시계도 요청 중 한 번만 읽어 기본 날짜와 현재 막대를 일치시킨다")
  void capturesClockOnceAtMidnightRollover() {
    // given
    AtomicInteger clockReads = new AtomicInteger();
    Clock rolloverClock = new RolloverClock(clockReads, ZoneOffset.UTC);
    service = createService(rolloverClock);
    LocalDateTime startUtc = LocalDateTime.of(2026, 10, 12, 15, 0);
    stubStatistics(startUtc.minusDays(1), startUtc, startUtc.plusDays(1), List.of(), 0, 0);

    // when
    FocusStatisticsResult result =
        service.getFocusStatistics(USER_ID, FocusSessionPeriod.DAY, null);

    // then
    assertThat(clockReads.get()).isEqualTo(1);
    assertThat(result.startDate()).isEqualTo(LocalDate.of(2026, 10, 13));
    assertThat(result.points().stream().filter(ChartPointResult::isCurrent))
        .containsExactly(new ChartPointResult("2026-10-13T23:00:00+09:00", "23", 0, true));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" ", "\t"})
  @DisplayName("사용자 식별자가 없으면 저장소 조회 전에 INVALID_ACCESS_TOKEN을 반환한다")
  void rejectsMissingUserBeforeQuery(String userId) {
    // when
    Throwable thrown =
        catchThrowable(() -> service.getFocusStatistics(userId, FocusSessionPeriod.DAY, TODAY));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(focusSessionRepository, focusRoundRepository, focusIntervalRepository);
  }

  @Test
  @DisplayName("기간 단위가 없으면 저장소 조회 전에 INVALID_REQUEST를 반환한다")
  void rejectsMissingPeriodBeforeQuery() {
    // when
    Throwable thrown = catchThrowable(() -> service.getFocusStatistics(USER_ID, null, TODAY));

    // then
    assertInvalidRequestWithoutQueries(thrown);
  }

  @ParameterizedTest
  @MethodSource("unsupportedDates")
  @DisplayName("이전 또는 현재 조회 경계가 DB 날짜 범위를 벗어나면 조회 전에 INVALID_REQUEST를 반환한다")
  void rejectsUnrepresentableQueryBoundaries(FocusSessionPeriod period, LocalDate date) {
    // when
    Throwable thrown = catchThrowable(() -> service.getFocusStatistics(USER_ID, period, date));

    // then
    assertInvalidRequestWithoutQueries(thrown);
  }

  @Test
  @DisplayName("9999년 마지막 날도 실제 UTC 조회 경계가 DB 범위 안이면 정상 조회한다")
  void acceptsLastFourDigitDateWhenUtcBoundariesFit() {
    // given
    LocalDateTime startUtc = LocalDateTime.of(9999, 12, 30, 15, 0);
    stubStatistics(startUtc.minusDays(1), startUtc, startUtc.plusDays(1), List.of(), 0, 0);

    // when
    FocusStatisticsResult result =
        service.getFocusStatistics(USER_ID, FocusSessionPeriod.DAY, LocalDate.of(9999, 12, 31));

    // then
    assertThat(result.startDate()).isEqualTo(LocalDate.of(9999, 12, 31));
    assertThat(result.endDate()).isEqualTo(result.startDate());
    assertThat(result.points()).hasSize(24);
    assertThat(result.points().getLast().key()).isEqualTo("9999-12-31T23:00:00+09:00");
    verifyStatisticsQueries(startUtc.minusDays(1), startUtc, startUtc.plusDays(1));
  }

  @Test
  @DisplayName("통계 결과는 입력 그래프 목록을 복사하고 반환 목록의 변경을 허용하지 않는다")
  void protectsChartPointsFromExternalMutation() {
    // given
    ChartPointResult point = new ChartPointResult("2026-10-14", "14", 60, true);
    List<ChartPointResult> source = new ArrayList<>(List.of(point));
    FocusStatisticsResult result =
        new FocusStatisticsResult(
            FocusSessionPeriod.MONTH,
            LocalDate.of(2026, 10, 1),
            LocalDate.of(2026, 10, 31),
            true,
            60,
            1L,
            60,
            0,
            60,
            Granularity.DAY,
            source);

    // when
    source.clear();

    // then
    assertThat(result.points()).containsExactly(point);
    assertThatThrownBy(() -> result.points().add(point))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  private static Stream<Arguments> unsupportedDates() {
    return Stream.of(
        Arguments.of(FocusSessionPeriod.DAY, LocalDate.MIN),
        Arguments.of(FocusSessionPeriod.DAY, LocalDate.MAX),
        Arguments.of(FocusSessionPeriod.MONTH, LocalDate.MIN),
        Arguments.of(FocusSessionPeriod.MONTH, LocalDate.MAX),
        Arguments.of(FocusSessionPeriod.DAY, LocalDate.of(1000, 1, 1)),
        Arguments.of(FocusSessionPeriod.WEEK, LocalDate.of(1000, 1, 1)),
        Arguments.of(FocusSessionPeriod.MONTH, LocalDate.of(1000, 1, 1)),
        Arguments.of(FocusSessionPeriod.WEEK, LocalDate.of(9999, 12, 31)));
  }

  private FocusQueryService createService(Clock clock) {
    return new FocusQueryService(
        focusSessionRepository, focusRoundRepository, focusIntervalRepository, clock);
  }

  private void stubStatistics(
      LocalDateTime previousStartUtc,
      LocalDateTime startUtc,
      LocalDateTime endUtc,
      List<FocusIntervalStatisticsProjection> intervals,
      long previousSeconds,
      long beforePeriodSeconds) {
    when(focusIntervalRepository.findStatisticsIntervals(
            USER_ID, TERMINAL_STATUSES, FocusIntervalKind.FOCUS, startUtc, endUtc))
        .thenReturn(intervals);
    when(focusIntervalRepository.findStatisticsHistory(
            USER_ID, TERMINAL_STATUS_NAMES, "FOCUS", previousStartUtc, startUtc))
        .thenReturn(new StatisticsHistory(previousSeconds, beforePeriodSeconds));
  }

  private void verifyStatisticsQueries(
      LocalDateTime previousStartUtc, LocalDateTime startUtc, LocalDateTime endUtc) {
    verify(focusIntervalRepository)
        .findStatisticsIntervals(
            USER_ID, TERMINAL_STATUSES, FocusIntervalKind.FOCUS, startUtc, endUtc);
    verify(focusIntervalRepository)
        .findStatisticsHistory(USER_ID, TERMINAL_STATUS_NAMES, "FOCUS", previousStartUtc, startUtc);
    verifyNoMoreInteractions(focusIntervalRepository);
    verifyNoInteractions(focusSessionRepository, focusRoundRepository);
  }

  private void assertInvalidRequestWithoutQueries(Throwable thrown) {
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(focusSessionRepository, focusRoundRepository, focusIntervalRepository);
  }

  private void assertPointTotals(FocusStatisticsResult result) {
    assertThat(result.points().stream().mapToLong(ChartPointResult::focusSeconds).sum())
        .isEqualTo(result.focusSeconds());
    assertThat(result.points())
        .allSatisfy(point -> assertThat(point.focusSeconds()).isNotNegative());
  }

  private FocusIntervalStatisticsProjection interval(
      LocalDateTime startedAt, LocalDateTime endedAt) {
    return new StatisticsInterval(startedAt, endedAt);
  }

  private record StatisticsInterval(LocalDateTime startedAt, LocalDateTime endedAt)
      implements FocusIntervalStatisticsProjection {
    @Override
    public LocalDateTime getStartedAt() {
      return startedAt;
    }

    @Override
    public LocalDateTime getEndedAt() {
      return endedAt;
    }
  }

  private record StatisticsHistory(long previousFocusSeconds, long focusSecondsBeforePeriod)
      implements FocusStatisticsHistoryProjection {
    @Override
    public long getPreviousFocusSeconds() {
      return previousFocusSeconds;
    }

    @Override
    public long getFocusSecondsBeforePeriod() {
      return focusSecondsBeforePeriod;
    }
  }

  private static final class RolloverClock extends Clock {
    private final AtomicInteger reads;
    private final ZoneId zone;

    private RolloverClock(AtomicInteger reads, ZoneId zone) {
      this.reads = reads;
      this.zone = zone;
    }

    @Override
    public ZoneId getZone() {
      return zone;
    }

    @Override
    public Clock withZone(ZoneId requestedZone) {
      return new RolloverClock(reads, requestedZone);
    }

    @Override
    public Instant instant() {
      return reads.getAndIncrement() == 0
          ? Instant.parse("2026-10-13T14:59:59Z")
          : Instant.parse("2026-10-13T15:00:01Z");
    }
  }
}
