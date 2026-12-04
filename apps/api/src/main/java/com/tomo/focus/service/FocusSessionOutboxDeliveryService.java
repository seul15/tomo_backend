package com.tomo.focus.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.focus.entity.FocusSession;
import com.tomo.focus.entity.FocusSessionOutbox;
import com.tomo.focus.entity.FocusSessionOutboxEventType;
import com.tomo.focus.repository.FocusSessionOutboxRepository;
import com.tomo.focus.repository.FocusSessionRepository;
import com.tomo.integration.redis.FocusSessionRedisClient;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 최신 MySQL 상태를 검증한 Outbox 이벤트만 Redis에 반영한다. */
@Service
public class FocusSessionOutboxDeliveryService {
  private final FocusSessionOutboxRepository outboxRepository;
  private final ActiveUserWriteLock activeUserWriteLock;
  private final FocusSessionRepository focusSessionRepository;
  private final FocusSessionRedisClient redisClient;
  private final ObjectMapper objectMapper;
  private final Clock clock;

  /**
   * Outbox, 원본 저장소 및 Redis 클라이언트를 주입받는다.
   *
   * @param outboxRepository Outbox 저장소
   * @param activeUserWriteLock 사용자 행 잠금 계약
   * @param focusSessionRepository 집중 세션 저장소
   * @param redisClient 집중 세션 Redis 클라이언트
   * @param objectMapper Outbox JSON 변환기
   * @param clock UTC 기준 시계
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Spring이 관리하는 Redis 클라이언트와 ObjectMapper를 주입받는다.")
  public FocusSessionOutboxDeliveryService(
      FocusSessionOutboxRepository outboxRepository,
      ActiveUserWriteLock activeUserWriteLock,
      FocusSessionRepository focusSessionRepository,
      FocusSessionRedisClient redisClient,
      ObjectMapper objectMapper,
      Clock clock) {
    this.outboxRepository = outboxRepository;
    this.activeUserWriteLock = activeUserWriteLock;
    this.focusSessionRepository = focusSessionRepository;
    this.redisClient = redisClient;
    this.objectMapper = objectMapper;
    this.clock = clock;
  }

  /**
   * 사용자 → Outbox → 세션 순서로 잠금을 획득해 최신 상태를 확인하고 Redis 동기화 및 완료 기록을 수행한다.
   *
   * @param claim 선점된 Outbox 정보
   * @throws IllegalStateException Outbox 또는 연결된 사용자 데이터가 유효하지 않은 경우
   */
  @Transactional
  public void deliver(FocusSessionOutboxClaimService.FocusSessionOutboxClaim claim) {
    LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
    String initialPayload = outboxRepository.findPayloadById(claim.outboxId()).orElse(null);
    if (initialPayload == null) {
      return;
    }
    // 탈퇴와 동일하게 사용자 행을 먼저 잠근다. Outbox 행을 먼저 잠그면 교착할 수 있다.
    FocusSessionOutboxPayload initial = parsePayload(initialPayload);
    boolean active = activeUserWriteLock.lockExistingUser(initial.usersId());
    FocusSessionOutbox outbox = outboxRepository.findByIdForUpdate(claim.outboxId()).orElse(null);
    if (outbox == null || !claim.claimToken().equals(outbox.getClaimToken())) {
      return;
    }
    FocusSessionOutboxPayload payload = parsePayload(outbox.getPayload());
    if (!initial.usersId().equals(payload.usersId())) {
      throw new IllegalStateException("Outbox 소유자가 일치하지 않습니다.");
    }
    FocusSession session =
        focusSessionRepository.findByIdForUpdate(outbox.getSessionId()).orElse(null);
    if (session == null) {
      redisClient.deleteSession(outbox.getSessionId(), Long.toString(outbox.getEventVersion()));
      // 탈퇴로 생성된 삭제 이벤트만 정리하고 정상 이벤트의 완료 기록은 유지한다.
      if (!active && outbox.getEventType() == FocusSessionOutboxEventType.DELETE_SESSION) {
        outboxRepository.delete(outbox);
        return;
      }
    } else if (session.getEventVersion() == outbox.getEventVersion()) {
      if (!payload.eventVersion().equals(Long.toString(session.getEventVersion()))
          || payload.lastSeenAtEpochMillis()
              != session.getLastSeenAt().toInstant(ZoneOffset.UTC).toEpochMilli()) {
        throw new IllegalStateException("Outbox payload와 최신 세션 접속 정보가 일치하지 않습니다.");
      }
      if (outbox.getEventType() == FocusSessionOutboxEventType.DELETE_SESSION) {
        redisClient.deleteSession(session.getId(), Long.toString(session.getEventVersion()));
      } else {
        redisClient.syncSession(
            session.getId(),
            session.getUserId(),
            session.getLastSeenAt().toInstant(ZoneOffset.UTC).toEpochMilli(),
            Long.toString(session.getEventVersion()));
      }
    }
    int completed = outboxRepository.markCompleted(outbox.getId(), claim.claimToken(), now);
    if (completed != 1) {
      throw new IllegalStateException("집중 세션 Outbox 완료 상태를 갱신하지 못했습니다.");
    }
  }

  private FocusSessionOutboxPayload parsePayload(String payload) {
    try {
      return objectMapper.readValue(payload, FocusSessionOutboxPayload.class);
    } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
      throw new IllegalStateException("집중 세션 Outbox payload를 읽을 수 없습니다.", exception);
    }
  }

  private record FocusSessionOutboxPayload(
      String usersId, long lastSeenAtEpochMillis, String eventVersion) {}
}
