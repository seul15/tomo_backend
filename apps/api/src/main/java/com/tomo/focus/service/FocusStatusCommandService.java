package com.tomo.focus.service;

import com.tomo.common.auth.exception.AuthErrorCode;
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
import com.tomo.focus.service.model.ActiveFocusSessionDetails;
import com.tomo.focus.service.model.ActiveFocusSessionResult;
import com.tomo.focus.service.model.FocusSessionStatusChangeOutcome;
import com.tomo.focus.service.model.FocusSessionStatusChangeResult;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 집중 세션 상태와 회차·시간 구간을 함께 변경하고 활성 상태를 조회한다. */
@Service
public class FocusStatusCommandService {
  static final long RECOVERY_TIMEOUT_SECONDS = 300;
  private static final List<FocusSessionStatus> ACTIVE_STATUSES =
      List.of(
          FocusSessionStatus.FOCUSING,
          FocusSessionStatus.RESTING,
          FocusSessionStatus.PAUSED,
          FocusSessionStatus.AWAITING_EXTENSION);

  private final FocusSessionRepository focusSessionRepository;
  private final FocusRoundRepository focusRoundRepository;
  private final FocusIntervalRepository focusIntervalRepository;
  private final FocusSessionOutboxPublisher outboxPublisher;
  private final ActiveUserWriteLock userFocusSessionLockService;
  private final Clock clock;

  /**
   * 집중 세션 저장소와 기준 시각을 주입받는다.
   *
   * @param focusSessionRepository 집중 세션 저장소
   * @param focusRoundRepository 집중 세션 회차 저장소
   * @param focusIntervalRepository 집중 세션 시간 구간 저장소
   * @param outboxPublisher Redis 동기화 Outbox 기록기
   * @param userFocusSessionLockService 사용자 행 잠금 서비스
   * @param clock UTC 기준 시계
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public FocusStatusCommandService(
      FocusSessionRepository focusSessionRepository,
      FocusRoundRepository focusRoundRepository,
      FocusIntervalRepository focusIntervalRepository,
      FocusSessionOutboxPublisher outboxPublisher,
      ActiveUserWriteLock userFocusSessionLockService,
      Clock clock) {
    this.focusSessionRepository = focusSessionRepository;
    this.focusRoundRepository = focusRoundRepository;
    this.focusIntervalRepository = focusIntervalRepository;
    this.outboxPublisher = outboxPublisher;
    this.userFocusSessionLockService = userFocusSessionLockService;
    this.clock = clock;
  }

  /**
   * 인증된 사용자의 활성 집중 세션을 조회하고 경과 단계·접속 확인 또는 복구 기한 만료를 반영한다.
   *
   * @param userId 인증된 사용자 ID
   * @return 활성 집중 세션과 서버 시각. 활성 세션이 없거나 복구 기한이 만료되었으면 session이 null인 결과
   * @throws BusinessException 인증 정보가 없거나 활성 집중 세션 조회 권한이 없는 경우
   * @throws IllegalStateException 활성 집중 세션이 중복 존재하거나 회차·구간 정합성이 깨진 경우
   */
  @Transactional
  public ActiveFocusSessionResult findActiveSession(String userId) {
    if (userId == null || userId.isBlank()) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
    if (!userFocusSessionLockService.lockUser(userId)) {
      throw new BusinessException(FocusErrorCode.FOCUS_SESSION_VIEW_FORBIDDEN);
    }

    List<FocusSession> activeSessions =
        focusSessionRepository.findAllByUserIdAndStatusInForUpdate(userId, ACTIVE_STATUSES);
    if (activeSessions.isEmpty()) {
      return ActiveFocusSessionResult.empty();
    }
    if (activeSessions.size() > 1) {
      throw new IllegalStateException("사용자에게 활성 집중 세션이 두 개 이상 존재합니다.");
    }

    FocusSession session = activeSessions.get(0);
    LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
    FocusSessionTimeline timeline = loadTimeline(session);
    List<FocusRound> rounds = timeline.rounds();
    List<FocusInterval> intervals = timeline.intervals();

    if (!now.isBefore(session.getLastSeenAt().plusSeconds(RECOVERY_TIMEOUT_SECONDS))) {
      finalizeExpiredSession(session, rounds, intervals, now);
      return ActiveFocusSessionResult.empty();
    }

    session = advanceElapsedPhases(session, rounds, intervals, now);
    session = recordSuccessfulContact(session, now);
    outboxPublisher.publish(session, now);

    FocusRound currentRound = currentRound(rounds);
    Timer timer = timer(session, currentRound, intervals, now);
    ActiveFocusSessionDetails details =
        new ActiveFocusSessionDetails(
            session.getId(),
            session.getStatus(),
            session.getFocusSeconds() / 60,
            session.getBreakSeconds() / 60,
            session.getRepeatCount(),
            currentRound.getRoundNo(),
            session.getRepeatCount(),
            remainingCycles(session, currentRound),
            timer.remainingSeconds(),
            timer.phaseEndsAt() == null ? null : toUtcOffset(timer.phaseEndsAt()),
            toUtcOffset(session.getStartedAt()));
    return new ActiveFocusSessionResult(details, toUtcOffset(now));
  }

  /**
   * 스케줄러가 복구 기한이 지난 세션을 사용자 → 세션 잠금 순서로 최종 정산한다.
   *
   * @param userId 세션 소유 사용자 ID
   * @param sessionId 집중 세션 ID
   * @return 이번 실행에서 세션을 만료 처리했으면 true
   * @throws IllegalStateException 세션 소유자가 존재하지 않는 경우
   */
  @Transactional
  public boolean expireIfRecoveryDeadlinePassed(String userId, String sessionId) {
    userFocusSessionLockService.lockExistingUser(userId);
    FocusSession session = focusSessionRepository.findByIdForUpdate(sessionId).orElse(null);
    if (session == null || session.getStatus().isTerminal()) {
      return false;
    }
    if (!session.getUserId().equals(userId)) {
      throw new IllegalStateException("복구 정산 후보의 소유자가 일치하지 않습니다.");
    }
    LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
    if (now.isBefore(session.getLastSeenAt().plusSeconds(RECOVERY_TIMEOUT_SECONDS))) {
      return false;
    }
    FocusSessionTimeline timeline = loadTimeline(session);
    finalizeExpiredSession(session, timeline.rounds(), timeline.intervals(), now);
    return true;
  }

  /**
   * 요청 시각까지 경과한 단계를 먼저 정산한 뒤 상태 변경 동작을 적용한다.
   *
   * @param command 사용자, 세션 및 동작
   * @return 변경된 상태와 서버 기준 타이머 정보
   * @throws BusinessException 요청·소유권·현재 상태가 유효하지 않은 경우
   */
  @Transactional
  public FocusSessionStatusChangeOutcome changeStatus(ChangeFocusSessionStatusCommand command) {
    validate(command);
    if (!userFocusSessionLockService.lockUser(command.userId())) {
      throw new BusinessException(FocusErrorCode.FOCUS_SESSION_STATUS_UPDATE_FORBIDDEN);
    }
    FocusSession session =
        focusSessionRepository
            .findByIdForUpdate(command.sessionId())
            .orElseThrow(() -> new BusinessException(FocusErrorCode.FOCUS_SESSION_NOT_FOUND));
    if (!session.getUserId().equals(command.userId())) {
      throw new BusinessException(FocusErrorCode.FOCUS_SESSION_STATUS_UPDATE_FORBIDDEN);
    }
    if (session.getStatus().isTerminal()) {
      throw invalidState();
    }

    LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
    FocusSessionTimeline timeline = loadTimeline(session);
    List<FocusRound> rounds = timeline.rounds();
    List<FocusInterval> intervals = timeline.intervals();

    if (!now.isBefore(session.getLastSeenAt().plusSeconds(RECOVERY_TIMEOUT_SECONDS))) {
      return finalizeExpiredSession(session, rounds, intervals, now);
    }

    session = advanceElapsedPhases(session, rounds, intervals, now);
    FocusSessionStatus previousStatus = session.getStatus();
    session = applyAction(command.action(), session, rounds, intervals, now);
    if (session.getStatus().isTerminal()) {
      session = incrementEventVersion(session);
    } else {
      session = recordSuccessfulContact(session, now);
    }
    outboxPublisher.publish(session, now);
    FocusRound currentRound = currentRound(rounds);
    Timer timer = timer(session, currentRound, intervals, now);

    return new FocusSessionStatusChangeOutcome(
        new FocusSessionStatusChangeResult(
            session.getId(),
            previousStatus,
            session.getStatus(),
            command.action(),
            toUtcOffset(now),
            toUtcOffset(now),
            currentRound.getRoundNo(),
            session.getRepeatCount(),
            remainingCycles(session, currentRound),
            timer.remainingSeconds(),
            timer.phaseEndsAt() == null ? null : toUtcOffset(timer.phaseEndsAt())),
        false);
  }

  /**
   * 마지막 기본 회차의 집중시간을 연장하고 새 집중 구간을 시작한다.
   *
   * @param command 사용자, 세션 및 연장 시간
   * @return 복구 기한 만료로 연장을 거부했으면 true
   * @throws BusinessException 요청·소유권·상태 또는 저장 가능한 시간 범위가 유효하지 않은 경우
   * @throws IllegalStateException 연장 대기 회차의 저장된 시간 구간이 올바르지 않은 경우
   */
  @Transactional
  public boolean extendSession(ExtendFocusSessionCommand command) {
    validateExtension(command);
    int extensionSeconds = toExtensionSeconds(command.extensionMinute());
    if (!userFocusSessionLockService.lockUser(command.userId())) {
      throw new BusinessException(FocusErrorCode.FOCUS_SESSION_EXTEND_FORBIDDEN);
    }

    FocusSession session =
        focusSessionRepository
            .findByIdForUpdate(command.sessionId())
            .orElseThrow(() -> new BusinessException(FocusErrorCode.FOCUS_SESSION_NOT_FOUND));
    if (!session.getUserId().equals(command.userId())) {
      throw new BusinessException(FocusErrorCode.FOCUS_SESSION_EXTEND_FORBIDDEN);
    }

    LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
    if (!now.isBefore(session.getLastSeenAt().plusSeconds(RECOVERY_TIMEOUT_SECONDS))) {
      FocusSessionTimeline expiredTimeline = loadTimeline(session);
      finalizeExpiredSession(session, expiredTimeline.rounds(), expiredTimeline.intervals(), now);
      return true;
    }
    if (session.getStatus() != FocusSessionStatus.AWAITING_EXTENSION) {
      throw new BusinessException(FocusErrorCode.FOCUS_SESSION_EXTENSION_CONFLICT);
    }

    FocusSessionTimeline timeline = loadTimeline(session);
    FocusRound round = currentRound(timeline.rounds());
    if (round.getRoundNo() != session.getRepeatCount()
        || round.getFocusCompletedAt() == null
        || round.getEndedAt() == null
        || hasOpenInterval(timeline.intervals())) {
      throw new IllegalStateException("연장 대기 중인 마지막 회차의 시간 구간이 올바르지 않습니다.");
    }

    int extendedFocusSeconds =
        addExtensionSeconds(round.getPlannedFocusSeconds(), extensionSeconds);
    int updated =
        focusRoundRepository.extendCompletedFocus(
            round.getId(), round.getPlannedFocusSeconds(), extendedFocusSeconds);
    if (updated != 1) {
      throw new IllegalStateException("집중 세션 회차의 연장 시간을 갱신하지 못했습니다.");
    }
    replaceRound(round, timeline.rounds());
    session = updateStatus(session, FocusSessionStatus.FOCUSING, now);
    FocusRound extendedRound = currentRound(timeline.rounds());
    timeline
        .intervals()
        .add(
            focusIntervalRepository.saveAndFlush(
                new FocusInterval(extendedRound.getId(), FocusIntervalKind.FOCUS, now)));
    session = recordSuccessfulContact(session, now);
    outboxPublisher.publish(session, now);
    return false;
  }

  private FocusSessionTimeline loadTimeline(FocusSession session) {
    List<FocusRound> rounds =
        new ArrayList<>(focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc(session.getId()));
    if (rounds.isEmpty()) {
      throw new IllegalStateException("활성 집중 세션에 회차가 없습니다.");
    }
    List<Long> roundIds = rounds.stream().map(FocusRound::getId).filter(Objects::nonNull).toList();
    List<FocusInterval> intervals =
        new ArrayList<>(focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(roundIds));
    return new FocusSessionTimeline(rounds, intervals);
  }

  private FocusSessionStatusChangeOutcome finalizeExpiredSession(
      FocusSession session,
      List<FocusRound> rounds,
      List<FocusInterval> intervals,
      LocalDateTime requestTime) {
    LocalDateTime cutoff = session.getLastSeenAt();
    session = advanceElapsedPhases(session, rounds, intervals, cutoff);
    boolean completed =
        session.getStatus() == FocusSessionStatus.AWAITING_EXTENSION
            && rounds.size() == session.getRepeatCount()
            && rounds.stream().allMatch(round -> round.getFocusCompletedAt() != null);
    if (hasOpenInterval(intervals)) {
      closeOpenInterval(intervals, null, cutoff);
    }
    FocusRound currentRound = currentRound(rounds);
    endRound(currentRound, rounds, cutoff);
    session =
        updateStatus(
            session, completed ? FocusSessionStatus.COMPLETED : FocusSessionStatus.STOPPED, cutoff);
    session = incrementEventVersion(session);
    outboxPublisher.publish(session, requestTime);
    return new FocusSessionStatusChangeOutcome(null, true);
  }

  private FocusSession advanceElapsedPhases(
      FocusSession session,
      List<FocusRound> rounds,
      List<FocusInterval> intervals,
      LocalDateTime now) {
    while (session.getStatus() == FocusSessionStatus.FOCUSING
        || session.getStatus() == FocusSessionStatus.RESTING) {
      FocusRound round = currentRound(rounds);
      FocusInterval open = openInterval(intervals);
      FocusIntervalKind expectedKind =
          session.getStatus() == FocusSessionStatus.FOCUSING
              ? FocusIntervalKind.FOCUS
              : FocusIntervalKind.BREAK;
      if (open.getKind() != expectedKind) {
        throw new IllegalStateException("집중 세션 상태와 열린 시간 구간이 일치하지 않습니다.");
      }
      LocalDateTime phaseEndsAt = phaseEndsAt(round, intervals, expectedKind, open);
      if (now.isBefore(phaseEndsAt)) {
        return session;
      }

      closeInterval(open, intervals, phaseEndsAt);
      if (expectedKind == FocusIntervalKind.FOCUS) {
        if (round.getFocusCompletedAt() == null) {
          round = completeRoundFocus(round, rounds, phaseEndsAt);
        }
        if (round.getRoundNo() == session.getRepeatCount()) {
          endRound(round, rounds, phaseEndsAt);
          session = updateStatus(session, FocusSessionStatus.AWAITING_EXTENSION, phaseEndsAt);
        } else if (round.getPlannedBreakSeconds() > 0) {
          session = updateStatus(session, FocusSessionStatus.RESTING, phaseEndsAt);
          intervals.add(
              focusIntervalRepository.saveAndFlush(
                  new FocusInterval(round.getId(), FocusIntervalKind.BREAK, phaseEndsAt)));
        } else {
          endRound(round, rounds, phaseEndsAt);
          session = startNextRound(session, rounds, intervals, phaseEndsAt);
        }
      } else {
        endRound(round, rounds, phaseEndsAt);
        session = startNextRound(session, rounds, intervals, phaseEndsAt);
      }
    }
    return session;
  }

  private FocusSession startNextRound(
      FocusSession session,
      List<FocusRound> rounds,
      List<FocusInterval> intervals,
      LocalDateTime startedAt) {
    int nextRoundNo = currentRound(rounds).getRoundNo() + 1;
    FocusRound nextRound =
        focusRoundRepository.saveAndFlush(
            new FocusRound(
                session.getId(),
                nextRoundNo,
                session.getFocusSeconds(),
                session.getBreakSeconds(),
                startedAt));
    rounds.add(nextRound);
    intervals.add(
        focusIntervalRepository.saveAndFlush(
            new FocusInterval(nextRound.getId(), FocusIntervalKind.FOCUS, startedAt)));
    return updateStatus(session, FocusSessionStatus.FOCUSING, startedAt);
  }

  private FocusSession applyAction(
      FocusSessionAction action,
      FocusSession session,
      List<FocusRound> rounds,
      List<FocusInterval> intervals,
      LocalDateTime changedAt) {
    FocusSessionStatus status = session.getStatus();
    switch (action) {
      case PAUSE -> {
        requireStatus(status, FocusSessionStatus.FOCUSING);
        closeOpenInterval(intervals, FocusIntervalKind.FOCUS, changedAt);
        saveOpenInterval(intervals, currentRound(rounds), FocusIntervalKind.PAUSE, changedAt);
        return updateStatus(session, FocusSessionStatus.PAUSED, changedAt);
      }
      case RESUME -> {
        requireStatus(status, FocusSessionStatus.PAUSED);
        closeOpenInterval(intervals, FocusIntervalKind.PAUSE, changedAt);
        saveOpenInterval(intervals, currentRound(rounds), FocusIntervalKind.FOCUS, changedAt);
        return updateStatus(session, FocusSessionStatus.FOCUSING, changedAt);
      }
      case STOP -> {
        if (status != FocusSessionStatus.FOCUSING
            && status != FocusSessionStatus.PAUSED
            && status != FocusSessionStatus.RESTING) {
          throw invalidState();
        }
        closeOpenInterval(intervals, null, changedAt);
        endRound(currentRound(rounds), rounds, changedAt);
        return updateStatus(session, FocusSessionStatus.STOPPED, changedAt);
      }
      case COMPLETE -> {
        requireStatus(status, FocusSessionStatus.AWAITING_EXTENSION);
        return updateStatus(session, FocusSessionStatus.COMPLETED, changedAt);
      }
    }
    throw new IllegalStateException("지원하지 않는 집중 세션 상태 변경 동작입니다.");
  }

  private void saveOpenInterval(
      List<FocusInterval> intervals,
      FocusRound round,
      FocusIntervalKind kind,
      LocalDateTime startedAt) {
    intervals.add(
        focusIntervalRepository.saveAndFlush(new FocusInterval(round.getId(), kind, startedAt)));
  }

  private FocusSession updateStatus(
      FocusSession session, FocusSessionStatus status, LocalDateTime changedAt) {
    int updated = focusSessionRepository.updateStatus(session.getId(), status, changedAt);
    if (updated != 1) {
      throw new IllegalStateException("집중 세션 상태를 갱신하지 못했습니다.");
    }
    return reloadSession(session.getId());
  }

  private FocusSession recordSuccessfulContact(FocusSession session, LocalDateTime seenAt) {
    int updated = focusSessionRepository.recordSuccessfulContact(session.getId(), seenAt);
    if (updated != 1) {
      throw new IllegalStateException("집중 세션 접속 정보를 갱신하지 못했습니다.");
    }
    return reloadSession(session.getId());
  }

  private FocusSession incrementEventVersion(FocusSession session) {
    int updated = focusSessionRepository.incrementEventVersion(session.getId());
    if (updated != 1) {
      throw new IllegalStateException("집중 세션 이벤트 버전을 갱신하지 못했습니다.");
    }
    return reloadSession(session.getId());
  }

  private FocusSession reloadSession(String sessionId) {
    return focusSessionRepository
        .findByIdForUpdate(sessionId)
        .orElseThrow(() -> new IllegalStateException("집중 세션을 다시 조회하지 못했습니다."));
  }

  private FocusRound completeRoundFocus(
      FocusRound round, List<FocusRound> rounds, LocalDateTime completedAt) {
    int updated = focusRoundRepository.markFocusCompleted(round.getId(), completedAt);
    if (updated != 1) {
      throw new IllegalStateException("집중 세션 회차 완료 시각을 기록하지 못했습니다.");
    }
    return replaceRound(round, rounds);
  }

  private void endRound(FocusRound round, List<FocusRound> rounds, LocalDateTime endedAt) {
    if (round.getEndedAt() != null) {
      return;
    }
    int updated = focusRoundRepository.markEnded(round.getId(), endedAt);
    if (updated != 1) {
      throw new IllegalStateException("집중 세션 회차 종료 시각을 기록하지 못했습니다.");
    }
    replaceRound(round, rounds);
  }

  private FocusRound replaceRound(FocusRound round, List<FocusRound> rounds) {
    FocusRound refreshed =
        focusRoundRepository
            .findById(round.getId())
            .orElseThrow(() -> new IllegalStateException("집중 세션 회차를 다시 조회하지 못했습니다."));
    int index = indexOfRound(round.getId(), rounds);
    rounds.set(index, refreshed);
    return refreshed;
  }

  private int indexOfRound(Long roundId, List<FocusRound> rounds) {
    for (int index = 0; index < rounds.size(); index++) {
      if (rounds.get(index).getId().equals(roundId)) {
        return index;
      }
    }
    throw new IllegalStateException("집중 세션 회차 목록에서 회차를 찾을 수 없습니다.");
  }

  private void closeInterval(
      FocusInterval interval, List<FocusInterval> intervals, LocalDateTime endedAt) {
    int updated = focusIntervalRepository.closeOpenInterval(interval.getId(), endedAt);
    if (updated != 1) {
      throw new IllegalStateException("집중 세션 시간 구간을 종료하지 못했습니다.");
    }
    FocusInterval refreshed =
        focusIntervalRepository
            .findById(interval.getId())
            .orElseThrow(() -> new IllegalStateException("집중 세션 시간 구간을 다시 조회하지 못했습니다."));
    for (int index = 0; index < intervals.size(); index++) {
      if (intervals.get(index).getId().equals(interval.getId())) {
        intervals.set(index, refreshed);
        return;
      }
    }
    throw new IllegalStateException("집중 세션 시간 구간 목록에서 구간을 찾을 수 없습니다.");
  }

  private void closeOpenInterval(
      List<FocusInterval> intervals, FocusIntervalKind expectedKind, LocalDateTime endedAt) {
    FocusInterval open = openInterval(intervals);
    if (expectedKind != null && open.getKind() != expectedKind) {
      throw new IllegalStateException("집중 세션 상태와 열린 시간 구간이 일치하지 않습니다.");
    }
    closeInterval(open, intervals, endedAt);
  }

  private Timer timer(
      FocusSession session, FocusRound round, List<FocusInterval> intervals, LocalDateTime now) {
    return switch (session.getStatus()) {
      case FOCUSING -> {
        FocusInterval open = openInterval(intervals);
        LocalDateTime endsAt = phaseEndsAt(round, intervals, FocusIntervalKind.FOCUS, open);
        yield new Timer(remainingSeconds(now, endsAt), endsAt);
      }
      case RESTING -> {
        FocusInterval open = openInterval(intervals);
        LocalDateTime endsAt = phaseEndsAt(round, intervals, FocusIntervalKind.BREAK, open);
        yield new Timer(remainingSeconds(now, endsAt), endsAt);
      }
      case PAUSED ->
          new Timer(remainingFromClosedIntervals(round, intervals, FocusIntervalKind.FOCUS), null);
      case AWAITING_EXTENSION -> new Timer(0, null);
      case COMPLETED, STOPPED -> new Timer(null, null);
    };
  }

  private static LocalDateTime phaseEndsAt(
      FocusRound round, List<FocusInterval> intervals, FocusIntervalKind kind, FocusInterval open) {
    int plannedSeconds = plannedSeconds(round, kind);
    return open.getStartedAt()
        .plusSeconds(plannedSeconds)
        .minus(closedDuration(round.getId(), intervals, kind));
  }

  private static int remainingFromClosedIntervals(
      FocusRound round, List<FocusInterval> intervals, FocusIntervalKind kind) {
    long remainingNanos =
        Duration.ofSeconds(plannedSeconds(round, kind))
            .minus(closedDuration(round.getId(), intervals, kind))
            .toNanos();
    if (remainingNanos <= 0) {
      return 0;
    }
    return (int) ((remainingNanos + 999_999_999L) / 1_000_000_000L);
  }

  private static Duration closedDuration(
      Long roundId, List<FocusInterval> intervals, FocusIntervalKind kind) {
    return intervals.stream()
        .filter(
            interval ->
                interval.getRoundId().equals(roundId)
                    && interval.getKind() == kind
                    && interval.getEndedAt() != null)
        .map(interval -> Duration.between(interval.getStartedAt(), interval.getEndedAt()))
        .reduce(Duration.ZERO, Duration::plus);
  }

  private static int plannedSeconds(FocusRound round, FocusIntervalKind kind) {
    return kind == FocusIntervalKind.FOCUS
        ? round.getPlannedFocusSeconds()
        : round.getPlannedBreakSeconds();
  }

  private static int remainingSeconds(LocalDateTime now, LocalDateTime endsAt) {
    if (!now.isBefore(endsAt)) {
      return 0;
    }
    long remainingNanos = Duration.between(now, endsAt).toNanos();
    return (int) ((remainingNanos + 999_999_999L) / 1_000_000_000L);
  }

  private static int remainingCycles(FocusSession session, FocusRound round) {
    if (session.getStatus() == FocusSessionStatus.COMPLETED
        || session.getStatus() == FocusSessionStatus.AWAITING_EXTENSION
        || (round.getRoundNo() == session.getRepeatCount()
            && round.getFocusCompletedAt() != null)) {
      return 0;
    }
    return Math.max(0, session.getRepeatCount() - round.getRoundNo() + 1);
  }

  private static FocusRound currentRound(List<FocusRound> rounds) {
    return rounds.get(rounds.size() - 1);
  }

  private static FocusInterval openInterval(List<FocusInterval> intervals) {
    List<FocusInterval> openIntervals =
        intervals.stream().filter(interval -> interval.getEndedAt() == null).toList();
    if (openIntervals.size() != 1) {
      throw new IllegalStateException("집중 세션에는 열린 시간 구간이 하나여야 합니다.");
    }
    return openIntervals.get(0);
  }

  private static boolean hasOpenInterval(List<FocusInterval> intervals) {
    return intervals.stream().anyMatch(interval -> interval.getEndedAt() == null);
  }

  private static void requireStatus(FocusSessionStatus actual, FocusSessionStatus expected) {
    if (actual != expected) {
      throw invalidState();
    }
  }

  private static BusinessException invalidState() {
    return new BusinessException(FocusErrorCode.INVALID_FOCUS_SESSION_STATE);
  }

  private static OffsetDateTime toUtcOffset(LocalDateTime dateTime) {
    return dateTime.atOffset(ZoneOffset.UTC);
  }

  private static void validate(ChangeFocusSessionStatusCommand command) {
    if (command == null
        || command.userId() == null
        || command.userId().isBlank()
        || command.sessionId() == null
        || command.sessionId().isBlank()
        || command.action() == null) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  private static void validateExtension(ExtendFocusSessionCommand command) {
    if (command == null
        || command.userId() == null
        || command.userId().isBlank()
        || command.sessionId() == null
        || command.sessionId().isBlank()
        || command.extensionMinute() == null
        || command.extensionMinute() <= 0
        || command.extensionMinute() > 35_791_394) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  private static int toExtensionSeconds(int extensionMinute) {
    try {
      return Math.multiplyExact(extensionMinute, 60);
    } catch (ArithmeticException exception) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  private static int addExtensionSeconds(int plannedFocusSeconds, int extensionSeconds) {
    try {
      return Math.addExact(plannedFocusSeconds, extensionSeconds);
    } catch (ArithmeticException exception) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  private record Timer(Integer remainingSeconds, LocalDateTime phaseEndsAt) {}

  private record FocusSessionTimeline(List<FocusRound> rounds, List<FocusInterval> intervals) {}
}
