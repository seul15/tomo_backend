package com.tomo.focus.service;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.focus.entity.FocusSession;
import com.tomo.focus.repository.FocusIntervalRepository;
import com.tomo.focus.repository.FocusRoundRepository;
import com.tomo.focus.repository.FocusSessionRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class FocusWithdrawalTest {
  @Mock private FocusSessionRepository sessionRepository;
  @Mock private FocusRoundRepository roundRepository;
  @Mock private FocusIntervalRepository intervalRepository;
  @Mock private FocusSessionOutboxPublisher outboxPublisher;
  @Mock private FocusSession session;
  private FocusCommandService service;

  @BeforeEach
  void setUp() {
    service =
        new FocusCommandService(
            sessionRepository,
            roundRepository,
            intervalRepository,
            outboxPublisher,
            Clock.fixed(Instant.parse("2026-12-04T00:00:00Z"), ZoneOffset.UTC));
  }

  @Test
  @DisplayName("세션 버전을 확보하고 기존 Outbox를 교체한 뒤 구간·회차·세션 순서로 삭제한다")
  void deletesInForeignKeyOrder() {
    // given
    when(sessionRepository.findAllByUserIdForUpdate("user-id")).thenReturn(List.of(session));
    when(session.getId()).thenReturn("session_1");

    // when
    service.deleteAllByUserId("user-id");

    // then
    InOrder order =
        inOrder(sessionRepository, outboxPublisher, intervalRepository, roundRepository);
    order.verify(sessionRepository).findAllByUserIdForUpdate("user-id");
    order
        .verify(outboxPublisher)
        .replaceWithAccountDeletionEvents(List.of(session), LocalDateTime.of(2026, 12, 4, 0, 0));
    order.verify(intervalRepository).deleteAllBySessionIds(List.of("session_1"));
    order.verify(roundRepository).deleteAllBySessionIds(List.of("session_1"));
    order.verify(sessionRepository).deleteAllByUserId("user-id");
  }

  @Test
  @DisplayName("집중 기록이 없는 회원은 불필요한 IN 쿼리와 Outbox를 생성하지 않는다")
  void skipsEmptySessionList() {
    // given
    when(sessionRepository.findAllByUserIdForUpdate("user-id")).thenReturn(List.of());

    // when
    service.deleteAllByUserId("user-id");

    // then
    verifyNoInteractions(outboxPublisher, intervalRepository, roundRepository);
  }
}
