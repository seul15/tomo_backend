package com.tomo.focus.service;

import com.tomo.focus.entity.FocusSession;
import com.tomo.focus.entity.FocusSessionStatus;
import com.tomo.focus.repository.FocusSessionRepository;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** MySQL의 마지막 접속 시각을 기준으로 복구 기한이 지난 집중 세션을 정산한다. */
@Component
public class FocusSessionRecoveryScheduler {
  private static final Logger LOG = LoggerFactory.getLogger(FocusSessionRecoveryScheduler.class);
  private static final int BATCH_SIZE = 100;
  private static final List<FocusSessionStatus> ACTIVE_STATUSES =
      List.of(
          FocusSessionStatus.FOCUSING,
          FocusSessionStatus.RESTING,
          FocusSessionStatus.PAUSED,
          FocusSessionStatus.AWAITING_EXTENSION);

  private final FocusSessionRepository focusSessionRepository;
  private final FocusStatusCommandService focusStatusCommandService;
  private final Clock clock;

  /**
   * 복구 후보 저장소와 상태 정산 서비스를 주입받는다.
   *
   * @param focusSessionRepository 집중 세션 저장소
   * @param focusStatusCommandService 집중 세션 정산 서비스
   * @param clock UTC 기준 시계
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Spring이 관리하는 집중 세션 상태 변경 서비스를 주입받는다.")
  public FocusSessionRecoveryScheduler(
      FocusSessionRepository focusSessionRepository,
      FocusStatusCommandService focusStatusCommandService,
      Clock clock) {
    this.focusSessionRepository = focusSessionRepository;
    this.focusStatusCommandService = focusStatusCommandService;
    this.clock = clock;
  }

  /** 5초마다 MySQL 기준 만료 후보를 조회하고 세션별로 재검증한다. */
  @Scheduled(fixedDelay = 5000)
  public void settleExpiredSessions() {
    LocalDateTime cutoff =
        LocalDateTime.now(clock)
            .truncatedTo(ChronoUnit.MILLIS)
            .minusSeconds(FocusStatusCommandService.RECOVERY_TIMEOUT_SECONDS);
    List<FocusSession> candidates =
        focusSessionRepository.findAllByStatusInAndLastSeenAtLessThanEqualOrderByLastSeenAtAsc(
            ACTIVE_STATUSES, cutoff, PageRequest.of(0, BATCH_SIZE));
    for (FocusSession candidate : candidates) {
      try {
        focusStatusCommandService.expireIfRecoveryDeadlinePassed(
            candidate.getUserId(), candidate.getId());
      } catch (RuntimeException exception) {
        LOG.error("집중 세션 복구 기한 정산 실패. sessionId={}", candidate.getId(), exception);
      }
    }
  }
}
