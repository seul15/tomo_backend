package com.tomo.focus.service;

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
import com.tomo.focus.repository.FocusIntervalStatisticsProjection;
import com.tomo.focus.repository.FocusReflectionNoteProjection;
import com.tomo.focus.repository.FocusRoundRepository;
import com.tomo.focus.repository.FocusSessionRepository;
import com.tomo.focus.repository.FocusStatisticsHistoryProjection;
import com.tomo.focus.service.model.FocusSessionDetailSummary;
import com.tomo.focus.service.model.FocusSessionPeriod;
import com.tomo.focus.service.model.FocusSessionReflectionAccess;
import com.tomo.focus.service.model.FocusSessionSummaryItem;
import com.tomo.focus.service.model.FocusSessionSummaryPage;
import com.tomo.focus.service.model.FocusStatisticsResult;
import com.tomo.focus.service.model.FocusStatisticsResult.ChartPointResult;
import com.tomo.focus.service.model.FocusStatisticsResult.Granularity;
import com.tomo.focus.service.query.FocusSessionListQuery;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 종료된 집중 세션 목록과 통계를 조회한다. */
@Service
public class FocusQueryService
    implements FocusReflectionSessionQueryService, FocusNotificationQueryService {
  /** 기본 페이지 번호. */
  public static final int DEFAULT_PAGE = 0;

  /** 기본 페이지 크기. */
  public static final int DEFAULT_SIZE = 20;

  private static final int SECONDS_PER_MINUTE = 60;
  private static final ZoneId KST_ZONE = ZoneId.of("Asia/Seoul");
  private static final List<FocusSessionStatus> TERMINAL_STATUSES =
      List.of(FocusSessionStatus.COMPLETED, FocusSessionStatus.STOPPED);
  private static final List<String> TERMINAL_STATUS_NAMES =
      TERMINAL_STATUSES.stream().map(FocusSessionStatus::name).toList();
  private static final int HOURS_PER_DAY = 24;
  private static final LocalDateTime MIN_DATABASE_DATE_TIME = LocalDateTime.of(1000, 1, 1, 0, 0);
  private static final LocalDateTime MAX_DATABASE_DATE_TIME =
      LocalDateTime.of(9999, 12, 31, 23, 59, 59);
  private static final DateTimeFormatter HOUR_LABEL_FORMATTER =
      DateTimeFormatter.ofPattern("HH", Locale.ROOT);
  private static final Pattern SESSION_ID_PATTERN =
      Pattern.compile("^session_[A-Za-z0-9_-]{1,35}$");

  private final FocusSessionRepository focusSessionRepository;
  private final FocusRoundRepository focusRoundRepository;
  private final FocusIntervalRepository focusIntervalRepository;
  private final Clock clock;

  /**
   * 집중 세션·회차·시간 구간 저장소와 시계를 주입받는다.
   *
   * @param focusSessionRepository 집중 세션 저장소
   * @param focusRoundRepository 집중 세션 회차 저장소
   * @param focusIntervalRepository 집중 세션 시간 구간 저장소
   * @param clock 서버 기준 시계
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public FocusQueryService(
      FocusSessionRepository focusSessionRepository,
      FocusRoundRepository focusRoundRepository,
      FocusIntervalRepository focusIntervalRepository,
      Clock clock) {
    this.focusSessionRepository = focusSessionRepository;
    this.focusRoundRepository = focusRoundRepository;
    this.focusIntervalRepository = focusIntervalRepository;
    this.clock = clock;
  }

  /**
   * 회고를 작성할 집중 세션의 존재, 소유권 및 종료 상태를 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param sessionId 집중 세션 ID
   * @return 존재하는 집중 세션의 회고 작성 가능 여부
   * @throws BusinessException 인증 정보가 없거나, sessionId가 비어 있거나, 집중 세션이 존재하지 않거나, 본인 세션이 아직 종료되지 않은 경우
   */
  @Override
  @Transactional(readOnly = true)
  public FocusSessionReflectionAccess getSessionForReflection(String userId, String sessionId) {
    validateUserId(userId);
    if (sessionId == null || sessionId.isBlank()) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }

    FocusSession session =
        focusSessionRepository
            .findById(sessionId)
            .orElseThrow(() -> new BusinessException(FocusErrorCode.FOCUS_SESSION_NOT_FOUND));
    if (!session.getUserId().equals(userId)) {
      return FocusSessionReflectionAccess.FORBIDDEN;
    }
    if (!session.getStatus().isTerminal()) {
      throw new BusinessException(FocusErrorCode.FOCUS_SESSION_NOT_COMPLETED);
    }
    return FocusSessionReflectionAccess.AVAILABLE;
  }

  /**
   * 지정한 집중 세션이 인증된 사용자 소유인지 확인한다.
   *
   * @param userId 인증된 사용자 ID
   * @param sessionId 집중 세션 ID
   * @return 세션이 존재하고 요청한 사용자 소유이면 true, 그렇지 않으면 false
   * @throws BusinessException 인증 정보가 없거나 sessionId가 비어 있는 경우
   */
  @Override
  @Transactional(readOnly = true)
  public boolean isSessionOwner(String userId, String sessionId) {
    validateUserId(userId);
    if (sessionId == null || sessionId.isBlank()) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    return focusSessionRepository
        .findById(sessionId)
        .map(session -> session.getUserId().equals(userId))
        .orElse(false);
  }

  /**
   * 인증된 사용자의 기간 내 종료된 집중 세션 목록을 페이지 조회한다.
   *
   * @param query 집중 세션 목록 조회 조건
   * @return To-do 제목 결합 전의 집중 세션 목록 페이지 결과
   * @throws BusinessException 인증 정보가 없거나 조회 조건·페이지 파라미터가 유효하지 않은 경우
   */
  @Transactional(readOnly = true)
  public FocusSessionSummaryPage getSessionList(FocusSessionListQuery query) {
    validateListQuery(query);

    int resolvedPage = query.page() != null ? query.page() : DEFAULT_PAGE;
    int resolvedSize = query.size() != null ? query.size() : DEFAULT_SIZE;
    LocalDate baseDate =
        query.date() != null ? query.date() : LocalDate.now(clock.withZone(KST_ZONE));
    LocalDate startDate = resolveStartDate(baseDate, query.period());
    LocalDate endDateExclusive = resolveEndDateExclusive(startDate, query.period());
    LocalDateTime startUtc = toUtcLocalDateTime(startDate);
    LocalDateTime endUtcExclusive = toUtcLocalDateTime(endDateExclusive);

    Page<FocusSession> sessionPage =
        focusSessionRepository.findTerminalSessionsInPeriod(
            query.userId(),
            TERMINAL_STATUSES,
            startUtc,
            endUtcExclusive,
            PageRequest.of(resolvedPage, resolvedSize));

    List<FocusSession> sessions = sessionPage.getContent();
    if (sessions.isEmpty()) {
      return new FocusSessionSummaryPage(
          List.of(), resolvedPage, resolvedSize, sessionPage.getTotalElements());
    }

    List<String> sessionIds = sessions.stream().map(FocusSession::getId).toList();
    List<FocusRound> rounds =
        focusRoundRepository.findAllBySessionIdInOrderByRoundNoAsc(sessionIds);
    Map<String, List<FocusRound>> roundsBySessionId = groupRoundsBySessionId(rounds);

    List<Long> roundIds = rounds.stream().map(FocusRound::getId).toList();
    List<FocusInterval> intervals =
        roundIds.isEmpty()
            ? List.of()
            : focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(roundIds);
    Map<Long, List<FocusInterval>> intervalsByRoundId = groupIntervalsByRoundId(intervals);

    Map<String, ReflectionSummary> reflectionBySessionId = loadReflections(sessionIds);

    List<FocusSessionSummaryItem> items = new ArrayList<>(sessions.size());
    for (FocusSession session : sessions) {
      List<FocusRound> sessionRounds = roundsBySessionId.getOrDefault(session.getId(), List.of());
      int totalFocusMinutes = calculateTotalFocusMinutes(sessionRounds, intervalsByRoundId);
      ReflectionSummary reflection = reflectionBySessionId.get(session.getId());
      items.add(
          new FocusSessionSummaryItem(
              session.getId(),
              session.getStatus(),
              session.getFocusSeconds() / SECONDS_PER_MINUTE,
              session.getBreakSeconds() / SECONDS_PER_MINUTE,
              session.getRepeatCount(),
              totalFocusMinutes,
              session.getTodoId(),
              reflection == null ? null : reflection.recordId(),
              reflection == null ? null : reflection.note(),
              session.getStartedAt().atOffset(ZoneOffset.UTC),
              session.getUpdatedAt().atOffset(ZoneOffset.UTC)));
    }
    return new FocusSessionSummaryPage(
        items, resolvedPage, resolvedSize, sessionPage.getTotalElements());
  }

  /**
   * 인증된 사용자의 종료된 집중 세션 단건 상세 결과를 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param sessionId 조회할 집중 세션 ID
   * @return To-do 제목 결합 전의 집중 세션 상세 조회 결과
   * @throws BusinessException 인증 정보가 없거나, sessionId 형식이 잘못되었거나, 세션이 없거나, 접근 권한이 없거나, 아직 종료되지 않은 경우
   */
  @Transactional(readOnly = true)
  public FocusSessionDetailSummary getSessionDetail(String userId, String sessionId) {
    validateUserId(userId);
    validateSessionId(sessionId);

    FocusSession session =
        focusSessionRepository
            .findById(sessionId)
            .orElseThrow(() -> new BusinessException(FocusErrorCode.FOCUS_SESSION_NOT_FOUND));
    if (!session.getUserId().equals(userId)) {
      throw new BusinessException(FocusErrorCode.FOCUS_SESSION_RECORD_VIEW_FORBIDDEN);
    }
    if (!session.getStatus().isTerminal()) {
      throw new BusinessException(FocusErrorCode.FOCUS_SESSION_RECORD_NOT_READY);
    }

    List<FocusRound> rounds = focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc(sessionId);
    List<Long> roundIds = rounds.stream().map(FocusRound::getId).toList();
    List<FocusInterval> intervals =
        roundIds.isEmpty()
            ? List.of()
            : focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(roundIds);

    int completedRoundCount =
        (int) rounds.stream().filter(round -> round.getFocusCompletedAt() != null).count();
    IntervalTotals totals = calculateIntervalTotals(intervals);

    return new FocusSessionDetailSummary(
        session.getId(),
        session.getStatus(),
        session.getFocusSeconds() / SECONDS_PER_MINUTE,
        session.getBreakSeconds() / SECONDS_PER_MINUTE,
        session.getRepeatCount(),
        completedRoundCount,
        totals.focusMinutes(),
        totals.pausedMinutes(),
        totals.breakMinutes(),
        session.getTodoId(),
        session.getStartedAt().atOffset(ZoneOffset.UTC),
        session.getUpdatedAt().atOffset(ZoneOffset.UTC));
  }

  /**
   * 인증된 사용자의 확정 순공시간을 일·주·월 단위로 조회한다.
   *
   * <p>완료·중단된 세션의 닫힌 FOCUS 구간만 집계하며, 날짜 경계는 Asia/Seoul을 따른다. 현재 기간은 차트에 필요한 원본 시각만 조회하고, 이전 기간과 과거
   * 누적값은 DB에서 한 번에 합산한다. 두 조회가 동일한 확정 기록을 보도록 이 메서드에만 반복 읽기 격리 수준을 적용한다.
   *
   * <p>원본 구간별 정수 초 계산 기준을 유지하면서 기간 경계까지의 누적 초 차분으로 시간을 분배한다. 주·월 평균은 미기록·미래 날짜를 포함한 전체 날짜 수로 나누고
   * 소수점을 버린다. DAY 결과의 평균은 null이며 HTTP 응답에서 필드를 생략한다.
   *
   * @param userId 인증된 사용자 ID
   * @param period 조회 단위(DAY·WEEK·MONTH)
   * @param date 조회 기간에 포함되는 한국 날짜. null이면 조회 시각의 한국 날짜를 사용한다
   * @return 기간 요약·직전 기간 비교·누적값과 0초 구간을 포함한 차트 결과
   * @throws BusinessException 인증 정보가 없거나, 조회 단위가 없거나, 계산한 UTC 조회 경계가 DB 지원 범위를 벗어난 경우
   */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public FocusStatisticsResult getFocusStatistics(
      String userId, FocusSessionPeriod period, LocalDate date) {
    validateUserId(userId);
    if (period == null) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }

    ZonedDateTime now = clock.instant().atZone(KST_ZONE);
    LocalDate baseDate = date != null ? date : now.toLocalDate();
    StatisticsRange range = resolveStatisticsRange(baseDate, period);
    LocalDateTime[] boundaries = createStatisticsBoundaries(range, period);

    List<FocusIntervalStatisticsProjection> intervals =
        focusIntervalRepository.findStatisticsIntervals(
            userId,
            TERMINAL_STATUSES,
            FocusIntervalKind.FOCUS,
            range.startUtc(),
            range.endUtcExclusive());
    long[] secondsByBucket = distributeFocusSeconds(intervals, boundaries);
    List<ChartPointResult> points = new ArrayList<>(secondsByBucket.length);
    long focusSeconds = 0L;
    for (int index = 0; index < secondsByBucket.length; index++) {
      long bucketSeconds = secondsByBucket[index];
      focusSeconds = Math.addExact(focusSeconds, bucketSeconds);
      points.add(createStatisticsPoint(range.startDate(), period, index, bucketSeconds, now));
    }

    FocusStatisticsHistoryProjection history =
        focusIntervalRepository.findStatisticsHistory(
            userId,
            TERMINAL_STATUS_NAMES,
            FocusIntervalKind.FOCUS.name(),
            range.previousStartUtc(),
            range.startUtc());
    long previousFocusSeconds = history.getPreviousFocusSeconds();
    long cumulativeFocusSeconds =
        Math.addExact(history.getFocusSecondsBeforePeriod(), focusSeconds);
    Long dailyAverageSeconds =
        period == FocusSessionPeriod.DAY ? null : focusSeconds / points.size();

    return new FocusStatisticsResult(
        period,
        range.startDate(),
        range.endDateExclusive().minusDays(1),
        focusSeconds > 0L,
        focusSeconds,
        dailyAverageSeconds,
        cumulativeFocusSeconds,
        previousFocusSeconds,
        focusSeconds - previousFocusSeconds,
        period == FocusSessionPeriod.DAY ? Granularity.HOUR : Granularity.DAY,
        points);
  }

  /** 한국 날짜 범위를 정규화하고 직전 기간을 포함한 UTC 경계가 MySQL DATETIME 범위에 있는지 확인한다. */
  private StatisticsRange resolveStatisticsRange(LocalDate baseDate, FocusSessionPeriod period) {
    try {
      LocalDate startDate = resolveStartDate(baseDate, period);
      LocalDate endDateExclusive = resolveEndDateExclusive(startDate, period);
      LocalDate previousStartDate = resolveStartDate(startDate.minusDays(1), period);
      LocalDateTime previousStartUtc = toUtcLocalDateTime(previousStartDate);
      LocalDateTime startUtc = toUtcLocalDateTime(startDate);
      LocalDateTime endUtcExclusive = toUtcLocalDateTime(endDateExclusive);
      if (previousStartUtc.isBefore(MIN_DATABASE_DATE_TIME)
          || endUtcExclusive.isAfter(MAX_DATABASE_DATE_TIME)) {
        throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
      }
      return new StatisticsRange(
          startDate, endDateExclusive, previousStartUtc, startUtc, endUtcExclusive);
    } catch (DateTimeException exception) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  /**
   * 차트에 필요한 UTC 경계를 한 번만 만든다. 과거 한국 서머타임 날짜에도 DAY는 현지 00~23시의 24개 구간을 유지하며, 소실된 시간은 0폭 구간으로, 반복된
   * 시간은 하나의 긴 구간으로 계산한다.
   */
  private LocalDateTime[] createStatisticsBoundaries(
      StatisticsRange range, FocusSessionPeriod period) {
    int bucketCount =
        period == FocusSessionPeriod.DAY
            ? HOURS_PER_DAY
            : (int) ChronoUnit.DAYS.between(range.startDate(), range.endDateExclusive());
    LocalDateTime[] boundaries = new LocalDateTime[bucketCount + 1];
    for (int index = 0; index <= bucketCount; index++) {
      boundaries[index] =
          period == FocusSessionPeriod.DAY
              ? range
                  .startDate()
                  .atTime(0, 0)
                  .plusHours(index)
                  .atZone(KST_ZONE)
                  .withZoneSameInstant(ZoneOffset.UTC)
                  .toLocalDateTime()
              : toUtcLocalDateTime(range.startDate().plusDays(index));
    }
    return boundaries;
  }

  /** 원본 구간의 정수 초를 겹치는 차트 구간에만 분배한다. 첫 구간은 이진 탐색으로 찾고 요청된 최대 31개 구간 밖은 순회하지 않는다. */
  private long[] distributeFocusSeconds(
      List<FocusIntervalStatisticsProjection> intervals, LocalDateTime[] boundaries) {
    long[] secondsByBucket = new long[boundaries.length - 1];
    for (FocusIntervalStatisticsProjection interval : intervals) {
      LocalDateTime startedAt = interval.getStartedAt();
      LocalDateTime endedAt = interval.getEndedAt();
      int boundaryIndex = Arrays.binarySearch(boundaries, startedAt);
      int bucketIndex = boundaryIndex >= 0 ? boundaryIndex : Math.max(0, -boundaryIndex - 2);
      if (bucketIndex >= secondsByBucket.length) {
        continue;
      }
      long countedBefore = calculateFocusSecondsBefore(startedAt, endedAt, boundaries[bucketIndex]);
      while (bucketIndex < secondsByBucket.length && boundaries[bucketIndex].isBefore(endedAt)) {
        long countedThrough =
            calculateFocusSecondsBefore(startedAt, endedAt, boundaries[bucketIndex + 1]);
        secondsByBucket[bucketIndex] =
            Math.addExact(secondsByBucket[bucketIndex], countedThrough - countedBefore);
        countedBefore = countedThrough;
        bucketIndex++;
      }
    }
    return secondsByBucket;
  }

  /** 원본 구간 시작부터 경계까지의 정수 초를 구해 분할 시 추가 절삭으로 인한 시간 손실을 막는다. */
  private long calculateFocusSecondsBefore(
      LocalDateTime startedAt, LocalDateTime endedAt, LocalDateTime boundary) {
    LocalDateTime countedUntil = endedAt.isBefore(boundary) ? endedAt : boundary;
    return calculateElapsedSeconds(startedAt, countedUntil);
  }

  /** 실제 조회 시각의 한국 날짜·시각을 기준으로 현재 구간을 표시하고 고정된 현지 축 식별자를 만든다. */
  private ChartPointResult createStatisticsPoint(
      LocalDate startDate,
      FocusSessionPeriod period,
      int index,
      long focusSeconds,
      ZonedDateTime now) {
    if (period == FocusSessionPeriod.DAY) {
      LocalDateTime hour = startDate.atTime(index, 0);
      // 전환일에도 현지 시간 구간 식별자를 보존한다. 유효하지 않거나 반복된 시각은 전환 전 오프셋을 사용한다.
      return new ChartPointResult(
          hour.atOffset(KST_ZONE.getRules().getOffset(hour))
              .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
          hour.format(HOUR_LABEL_FORMATTER),
          focusSeconds,
          startDate.equals(now.toLocalDate()) && index == now.getHour());
    }
    LocalDate pointDate = startDate.plusDays(index);
    String label =
        period == FocusSessionPeriod.WEEK
            ? pointDate.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.KOREAN)
            : Integer.toString(pointDate.getDayOfMonth());
    return new ChartPointResult(
        pointDate.toString(), label, focusSeconds, pointDate.equals(now.toLocalDate()));
  }

  private void validateSessionId(String sessionId) {
    if (sessionId == null || !SESSION_ID_PATTERN.matcher(sessionId).matches()) {
      throw new BusinessException(FocusErrorCode.INVALID_SESSION_ID);
    }
  }

  private void validateListQuery(FocusSessionListQuery query) {
    if (query == null) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    validateUserId(query.userId());
    if (query.period() == null) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    if (query.page() != null && query.page() < 0) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    if (query.size() != null && query.size() <= 0) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  private void validateUserId(String userId) {
    if (userId == null || userId.isBlank()) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
  }

  private LocalDate resolveStartDate(LocalDate baseDate, FocusSessionPeriod period) {
    return switch (period) {
      case DAY -> baseDate;
      case WEEK -> baseDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
      case MONTH -> baseDate.withDayOfMonth(1);
    };
  }

  private LocalDate resolveEndDateExclusive(LocalDate startDate, FocusSessionPeriod period) {
    return switch (period) {
      case DAY -> startDate.plusDays(1);
      case WEEK -> startDate.plusWeeks(1);
      case MONTH -> startDate.plusMonths(1);
    };
  }

  private LocalDateTime toUtcLocalDateTime(LocalDate kstDate) {
    return kstDate.atStartOfDay(KST_ZONE).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
  }

  private Map<String, List<FocusRound>> groupRoundsBySessionId(List<FocusRound> rounds) {
    Map<String, List<FocusRound>> grouped = new HashMap<>();
    for (FocusRound round : rounds) {
      grouped.computeIfAbsent(round.getSessionId(), key -> new ArrayList<>()).add(round);
    }
    return grouped;
  }

  private Map<Long, List<FocusInterval>> groupIntervalsByRoundId(List<FocusInterval> intervals) {
    Map<Long, List<FocusInterval>> grouped = new HashMap<>();
    for (FocusInterval interval : intervals) {
      grouped.computeIfAbsent(interval.getRoundId(), key -> new ArrayList<>()).add(interval);
    }
    return grouped;
  }

  private Map<String, ReflectionSummary> loadReflections(List<String> sessionIds) {
    List<FocusReflectionNoteProjection> projections =
        focusSessionRepository.findReflectionNotesBySessionIds(sessionIds);
    Map<String, ReflectionSummary> reflectionBySessionId = new HashMap<>();
    for (FocusReflectionNoteProjection projection : projections) {
      reflectionBySessionId.put(
          projection.getSessionId(),
          new ReflectionSummary(projection.getRecordId(), projection.getNote()));
    }
    return reflectionBySessionId;
  }

  private int calculateTotalFocusMinutes(
      List<FocusRound> sessionRounds, Map<Long, List<FocusInterval>> intervalsByRoundId) {
    long totalFocusSeconds = 0L;
    for (FocusRound round : sessionRounds) {
      List<FocusInterval> roundIntervals =
          intervalsByRoundId.getOrDefault(round.getId(), List.of());
      for (FocusInterval interval : roundIntervals) {
        if (interval.getKind() != FocusIntervalKind.FOCUS) {
          continue;
        }
        long elapsedSeconds =
            calculateElapsedSeconds(interval.getStartedAt(), interval.getEndedAt());
        if (elapsedSeconds > 0L) {
          totalFocusSeconds += elapsedSeconds;
        }
      }
    }
    return (int) (totalFocusSeconds / SECONDS_PER_MINUTE);
  }

  private IntervalTotals calculateIntervalTotals(List<FocusInterval> intervals) {
    long totalFocusSeconds = 0L;
    long totalPausedSeconds = 0L;
    long totalBreakSeconds = 0L;
    for (FocusInterval interval : intervals) {
      long elapsedSeconds = calculateElapsedSeconds(interval.getStartedAt(), interval.getEndedAt());
      if (elapsedSeconds <= 0L) {
        continue;
      }
      switch (interval.getKind()) {
        case FOCUS -> totalFocusSeconds += elapsedSeconds;
        case PAUSE -> totalPausedSeconds += elapsedSeconds;
        case BREAK -> totalBreakSeconds += elapsedSeconds;
      }
    }
    return new IntervalTotals(
        (int) (totalFocusSeconds / SECONDS_PER_MINUTE),
        (int) (totalPausedSeconds / SECONDS_PER_MINUTE),
        (int) (totalBreakSeconds / SECONDS_PER_MINUTE));
  }

  /** 기존 집중 기록과 통계에서 공통으로 사용하는 양의 정수 초 계산. 닫히지 않았거나 양의 시간이 없는 구간은 0초다. */
  private long calculateElapsedSeconds(LocalDateTime startedAt, LocalDateTime endedAt) {
    if (endedAt == null || !endedAt.isAfter(startedAt)) {
      return 0L;
    }
    return Duration.between(startedAt, endedAt).getSeconds();
  }

  private record StatisticsRange(
      LocalDate startDate,
      LocalDate endDateExclusive,
      LocalDateTime previousStartUtc,
      LocalDateTime startUtc,
      LocalDateTime endUtcExclusive) {}

  private record ReflectionSummary(Long recordId, String note) {}

  private record IntervalTotals(int focusMinutes, int pausedMinutes, int breakMinutes) {}

  /**
   * 집중 상태에 따른 비필수 알림의 즉시 노출 제한 여부를 읽기 전용으로 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param now UTC 조회 기준 시각
   * @return 복구 기한 내 진행 중인 집중 세션이 있으면 true
   */
  @Override
  @Transactional(readOnly = true)
  public boolean suppressTodoNotification(String userId, LocalDateTime now) {
    return focusSessionRepository.existsByUserIdAndStatusNotInAndLastSeenAtGreaterThan(
        userId,
        TERMINAL_STATUSES,
        now.truncatedTo(ChronoUnit.MILLIS)
            .minusSeconds(FocusStatusCommandService.RECOVERY_TIMEOUT_SECONDS));
  }
}
