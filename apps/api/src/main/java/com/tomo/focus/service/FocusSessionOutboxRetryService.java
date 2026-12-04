package com.tomo.focus.service;

import com.tomo.focus.entity.FocusSessionOutbox;
import com.tomo.focus.entity.FocusSessionOutboxStatus;
import com.tomo.focus.repository.FocusSessionOutboxRepository;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 실패한 Outbox 작업의 재시도 및 보류 상태를 기록한다. */
@Service
public class FocusSessionOutboxRetryService {
  private static final long[] RETRY_DELAYS_SECONDS = {5, 10, 20, 40, 80};

  private final FocusSessionOutboxRepository outboxRepository;
  private final Clock clock;

  /**
   * Outbox 저장소와 기준 시각을 주입받는다.
   *
   * @param outboxRepository 집중 세션 Outbox 저장소
   * @param clock UTC 기준 시계
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public FocusSessionOutboxRetryService(
      FocusSessionOutboxRepository outboxRepository, Clock clock) {
    this.outboxRepository = outboxRepository;
    this.clock = clock;
  }

  /**
   * 현재 claim 소유 작업을 지수형 간격으로 재시도하거나 FAILED로 보존한다.
   *
   * @param claim 선점된 Outbox 정보
   * @param error 예외 유형명
   * @throws IllegalStateException 실패한 Outbox 작업을 갱신하지 못한 경우
   */
  @Transactional
  public void recordFailure(
      FocusSessionOutboxClaimService.FocusSessionOutboxClaim claim, String error) {
    LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
    FocusSessionOutbox outbox = outboxRepository.findByIdForUpdate(claim.outboxId()).orElse(null);
    if (outbox == null || !claim.claimToken().equals(outbox.getClaimToken())) {
      return;
    }
    int retryCount = outbox.getRetryCount() + 1;
    boolean exhausted = retryCount > RETRY_DELAYS_SECONDS.length;
    long delaySeconds =
        RETRY_DELAYS_SECONDS[Math.min(retryCount - 1, RETRY_DELAYS_SECONDS.length - 1)];
    int updated =
        outboxRepository.recordFailure(
            claim.outboxId(),
            claim.claimToken(),
            retryCount,
            exhausted
                ? FocusSessionOutboxStatus.FAILED.name()
                : FocusSessionOutboxStatus.PENDING.name(),
            now.plusSeconds(delaySeconds),
            error,
            now);
    if (updated != 1) {
      throw new IllegalStateException("집중 세션 Outbox 실패 기록을 갱신하지 못했습니다.");
    }
  }
}
