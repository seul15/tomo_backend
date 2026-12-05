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
import com.tomo.focus.repository.FocusReflectionNoteProjection;
import com.tomo.focus.repository.FocusRoundRepository;
import com.tomo.focus.repository.FocusSessionRepository;
import com.tomo.focus.service.model.FocusSessionDetailSummary;
import com.tomo.focus.service.model.FocusSessionPeriod;
import com.tomo.focus.service.model.FocusSessionReflectionAccess;
import com.tomo.focus.service.model.FocusSessionSummaryItem;
import com.tomo.focus.service.model.FocusSessionSummaryPage;
import com.tomo.focus.service.query.FocusSessionListQuery;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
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
        if (interval.getKind() != FocusIntervalKind.FOCUS || interval.getEndedAt() == null) {
          continue;
        }
        long elapsedSeconds =
            Duration.between(interval.getStartedAt(), interval.getEndedAt()).getSeconds();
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
      if (interval.getEndedAt() == null) {
        continue;
      }
      long elapsedSeconds =
          Duration.between(interval.getStartedAt(), interval.getEndedAt()).getSeconds();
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
