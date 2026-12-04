package com.tomo.focus.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.focus.entity.FocusSessionOutbox;
import com.tomo.focus.entity.FocusSessionOutboxEventType;
import com.tomo.focus.repository.FocusSessionOutboxRepository;
import com.tomo.focus.repository.FocusSessionRepository;
import com.tomo.integration.redis.FocusSessionRedisClient;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class FocusWithdrawalOutboxTest {
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-04T00:00:00Z"), ZoneOffset.UTC);
  private static final LocalDateTime NOW = LocalDateTime.ofInstant(CLOCK.instant(), ZoneOffset.UTC);
  private static final String PAYLOAD =
      "{\"usersId\":\"user-id\",\"lastSeenAtEpochMillis\":0,\"eventVersion\":\"7\"}";
  private static final FocusSessionOutboxClaimService.FocusSessionOutboxClaim CLAIM =
      new FocusSessionOutboxClaimService.FocusSessionOutboxClaim(10L, "claim-token");

  @Mock private FocusSessionOutboxRepository outboxRepository;
  @Mock private ActiveUserWriteLock activeUserWriteLock;
  @Mock private FocusSessionRepository sessionRepository;
  @Mock private FocusSessionRedisClient redisClient;
  private FocusSessionOutboxDeliveryService deliveryService;

  @BeforeEach
  void setUp() {
    deliveryService =
        new FocusSessionOutboxDeliveryService(
            outboxRepository,
            activeUserWriteLock,
            sessionRepository,
            redisClient,
            new ObjectMapper(),
            CLOCK);
  }

  @Test
  @DisplayName("탈퇴로 삭제된 세션도 사용자 행을 먼저 잠그고 Redis 삭제 성공 후 Outbox를 제거한다")
  void deletesWithdrawalEventAfterRedisCleanup() {
    // given
    FocusSessionOutbox event = event();
    when(outboxRepository.findPayloadById(10L)).thenReturn(Optional.of(PAYLOAD));
    when(activeUserWriteLock.lockExistingUser("user-id")).thenReturn(false);
    when(outboxRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(event));
    when(sessionRepository.findByIdForUpdate("session_1")).thenReturn(Optional.empty());
    when(redisClient.deleteSession("session_1", "7")).thenReturn(true);

    // when
    deliveryService.deliver(CLAIM);

    // then
    InOrder order = inOrder(activeUserWriteLock, outboxRepository, sessionRepository, redisClient);
    order.verify(outboxRepository).findPayloadById(10L);
    order.verify(activeUserWriteLock).lockExistingUser("user-id");
    order.verify(outboxRepository).findByIdForUpdate(10L);
    order.verify(sessionRepository).findByIdForUpdate("session_1");
    order.verify(redisClient).deleteSession("session_1", "7");
    order.verify(outboxRepository).delete(event);
    verify(outboxRepository, never()).markCompleted(10L, "claim-token", NOW);
  }

  @Test
  @DisplayName("사용자 잠금 대기 중 삭제된 이전 Outbox 이벤트는 Redis 작업 없이 종료한다")
  void skipsEventRemovedByWithdrawal() {
    // given
    when(outboxRepository.findPayloadById(10L)).thenReturn(Optional.of(PAYLOAD));
    when(activeUserWriteLock.lockExistingUser("user-id")).thenReturn(false);
    when(outboxRepository.findByIdForUpdate(10L)).thenReturn(Optional.empty());

    // when
    deliveryService.deliver(CLAIM);

    // then
    verifyNoInteractions(redisClient, sessionRepository);
  }

  @Test
  @DisplayName("일반 삭제 이벤트의 기존 완료 기록 동작을 유지한다")
  void preservesNormalCompletion() {
    // given
    FocusSessionOutbox event = event();
    when(outboxRepository.findPayloadById(10L)).thenReturn(Optional.of(PAYLOAD));
    when(activeUserWriteLock.lockExistingUser("user-id")).thenReturn(true);
    when(outboxRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(event));
    when(sessionRepository.findByIdForUpdate("session_1")).thenReturn(Optional.empty());
    when(redisClient.deleteSession("session_1", "7")).thenReturn(true);
    when(outboxRepository.markCompleted(10L, "claim-token", NOW)).thenReturn(1);

    // when
    deliveryService.deliver(CLAIM);

    // then
    verify(redisClient).deleteSession("session_1", "7");
    verify(outboxRepository).markCompleted(10L, "claim-token", NOW);
    verify(outboxRepository, never()).delete(event);
  }

  @Test
  @DisplayName("Redis 삭제 중 예외가 발생하면 탈퇴 Outbox를 제거하거나 완료하지 않는다")
  void preservesWithdrawalEventWhenRedisFails() {
    // given
    FocusSessionOutbox event = event();
    when(outboxRepository.findPayloadById(10L)).thenReturn(Optional.of(PAYLOAD));
    when(activeUserWriteLock.lockExistingUser("user-id")).thenReturn(false);
    when(outboxRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(event));
    when(sessionRepository.findByIdForUpdate("session_1")).thenReturn(Optional.empty());
    when(redisClient.deleteSession("session_1", "7"))
        .thenThrow(new IllegalStateException("Redis unavailable"));

    // when
    Throwable thrown = catchThrowable(() -> deliveryService.deliver(CLAIM));

    // then
    assertThat(thrown).isInstanceOf(IllegalStateException.class);
    verify(outboxRepository, never()).delete(event);
    verify(outboxRepository, never()).markCompleted(10L, "claim-token", NOW);
  }

  private FocusSessionOutbox event() {
    FocusSessionOutbox event =
        new FocusSessionOutbox(
            "session_1", FocusSessionOutboxEventType.DELETE_SESSION, 7L, PAYLOAD, NOW);
    ReflectionTestUtils.setField(event, "id", 10L);
    ReflectionTestUtils.setField(event, "claimToken", "claim-token");
    return event;
  }
}
