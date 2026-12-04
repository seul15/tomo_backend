package com.tomo.retrospective.service;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;

import com.tomo.retrospective.repository.FocusReflectionRepository;
import com.tomo.retrospective.repository.ReflectionDistractionRepository;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RetrospectiveWithdrawalTest {
  @Mock private FocusReflectionRepository reflectionRepository;
  @Mock private ReflectionDistractionRepository distractionRepository;

  @Test
  @DisplayName("회고 방해요소를 먼저 삭제하고 회고를 삭제한다")
  void deletesInForeignKeyOrder() {
    // given
    RetrospectiveCommandService service =
        new RetrospectiveCommandService(
            reflectionRepository, distractionRepository, Clock.system(ZoneOffset.UTC));
    List<String> sessionIds = List.of("session_1", "session_2");

    // when
    service.deleteBySessionIds(sessionIds);

    // then
    InOrder order = inOrder(distractionRepository, reflectionRepository);
    order.verify(distractionRepository).deleteAllBySessionIds(sessionIds);
    order.verify(reflectionRepository).deleteAllBySessionIds(sessionIds);
  }

  @Test
  @DisplayName("집중 세션이 없는 탈퇴 회원의 회고 삭제 쿼리를 호출하지 않는다")
  void skipsEmptySessions() {
    // given
    RetrospectiveCommandService service =
        new RetrospectiveCommandService(
            reflectionRepository, distractionRepository, Clock.system(ZoneOffset.UTC));

    // when
    service.deleteBySessionIds(List.of());

    // then
    verifyNoInteractions(distractionRepository, reflectionRepository);
  }
}
