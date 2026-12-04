package com.tomo.focus.service;

import com.tomo.focus.repository.FocusSessionOutboxRepository;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Redis 동기화 Outbox 작업을 짧은 lease로 선점한다. */
@Service
public class FocusSessionOutboxClaimService {
  private static final int BATCH_SIZE = 50;
  private static final int LEASE_SECONDS = 30;

  private final FocusSessionOutboxRepository outboxRepository;
  private final Clock clock;

  /**
   * Outbox 저장소와 기준 시각을 주입받는다.
   *
   * @param outboxRepository 집중 세션 Outbox 저장소
   * @param clock UTC 기준 시계
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public FocusSessionOutboxClaimService(
      FocusSessionOutboxRepository outboxRepository, Clock clock) {
    this.outboxRepository = outboxRepository;
    this.clock = clock;
  }

  /**
   * 처리 가능한 작업을 조회해 조건부 갱신으로 원자 선점한다.
   *
   * @return 성공적으로 선점한 작업과 claim token
   */
  @Transactional
  public List<FocusSessionOutboxClaim> claimBatch() {
    LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
    List<Long> candidates = outboxRepository.findClaimableIds(now, PageRequest.of(0, BATCH_SIZE));
    List<FocusSessionOutboxClaim> claims = new ArrayList<>();
    for (Long id : candidates) {
      String claimToken = UUID.randomUUID().toString();
      int claimed = outboxRepository.claim(id, claimToken, now.plusSeconds(LEASE_SECONDS), now);
      if (claimed == 1) {
        claims.add(new FocusSessionOutboxClaim(id, claimToken));
      }
    }
    return claims;
  }

  /**
   * 선점한 Outbox 작업 식별자와 소유권 토큰.
   *
   * @param outboxId Outbox 작업 ID
   * @param claimToken 작업 소유권 토큰
   */
  public record FocusSessionOutboxClaim(Long outboxId, String claimToken) {}
}
