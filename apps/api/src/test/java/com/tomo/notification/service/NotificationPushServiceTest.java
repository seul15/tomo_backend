package com.tomo.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.common.auth.session.PushRegistrationAccessService;
import com.tomo.common.auth.session.PushRegistrationAccessService.Registration;
import com.tomo.integration.messaging.FcmClient;
import com.tomo.integration.messaging.FcmClient.Outcome;
import com.tomo.integration.messaging.FcmClient.Target;
import com.tomo.notification.service.NotificationFacade.PushRequest;
import com.tomo.todo.service.TodoReminderQueryService.ReminderCandidate;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;

@ExtendWith(MockitoExtension.class)
class NotificationPushServiceTest {
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-05T10:30:00Z"), ZoneOffset.UTC);
  private static final LocalDateTime NOW = LocalDateTime.now(CLOCK);
  private static final String USER_ID = "user-id";
  private static final PushRequest REQUEST =
      new PushRequest(
          50L,
          new ReminderCandidate(1L, USER_ID, "개인 학습 내용", NOW.minusMinutes(1), NOW.minusHours(1)),
          NOW.plusMinutes(4));
  private static final Registration FIRST =
      new Registration(10L, "c123456789012345678901", NOW.minusHours(1));
  private static final Registration SECOND =
      new Registration(11L, "d123456789012345678901", NOW.minusHours(1));
  @Mock private NotificationFacade notificationFacade;
  @Mock private PushRegistrationAccessService registrationAccessService;
  @Mock private FcmClient fcmClient;
  @Mock private TaskExecutor executor;
  private NotificationPushService service;

  @BeforeEach
  void setUp() {
    service =
        new NotificationPushService(
            notificationFacade, registrationAccessService, fcmClient, executor, CLOCK);
  }

  @Test
  @DisplayName("유효한 모든 기기에 남은 TTL과 개인정보 없는 메시지를 전달하고 무효 설치만 정리한다")
  void sendsToAllValidInstallations() {
    // given
    when(registrationAccessService.findActiveRegistrations(USER_ID))
        .thenReturn(List.of(FIRST, SECOND));
    when(notificationFacade.isPushEligible(REQUEST)).thenReturn(true);
    when(fcmClient.sendEach(any(), eq(240L)))
        .thenAnswer(
            invocation -> {
              List<Target> targets = invocation.getArgument(0);
              assertThat(targets)
                  .extracting(Target::fid)
                  .containsExactly(FIRST.fid(), SECOND.fid());
              assertThat(targets.getFirst().data())
                  .containsEntry("notificationId", "50")
                  .containsEntry("type", "TODO")
                  .containsEntry("todoId", "1")
                  .containsEntry("sessionId", "10")
                  .containsEntry("revision", FIRST.version())
                  .doesNotContainKeys("title", "body", "userId", "email");
              assertThat(targets.getLast().data()).containsEntry("sessionId", "11");
              return List.of(Outcome.UNREGISTERED, Outcome.ACCEPTED);
            });

    // when
    service.send(REQUEST);

    // then
    verify(registrationAccessService).clearInvalidRegistration(FIRST);
    verify(registrationAccessService, never()).clearInvalidRegistration(SECOND);
  }

  @Test
  @DisplayName("예약이 만료되면 등록 조회와 FCM 호출을 하지 않는다")
  void skipsExpiredPush() {
    // when
    service.send(new PushRequest(50L, REQUEST.candidate(), NOW));

    // then
    verifyNoInteractions(registrationAccessService, notificationFacade, fcmClient);
  }

  @Test
  @DisplayName("최신 상태에서 집중·읽음·수신 조건을 충족하지 않으면 외부 발송하지 않는다")
  void skipsIneligiblePush() {
    // given
    when(registrationAccessService.findActiveRegistrations(USER_ID)).thenReturn(List.of(FIRST));

    // when
    service.send(REQUEST);

    // then
    verify(notificationFacade).isPushEligible(REQUEST);
    verifyNoInteractions(fcmClient);
  }

  @Test
  @DisplayName("일시 실패나 결과 불확실은 등록 해제 또는 재시도하지 않는다")
  void keepsRegistrationOnTemporaryFailure() {
    // given
    when(registrationAccessService.findActiveRegistrations(USER_ID)).thenReturn(List.of(FIRST));
    when(notificationFacade.isPushEligible(REQUEST)).thenReturn(true);
    when(fcmClient.sendEach(any(), eq(240L))).thenReturn(List.of(Outcome.FAILED));

    // when
    service.send(REQUEST);

    // then
    verify(fcmClient).sendEach(any(), eq(240L));
    verify(registrationAccessService, never()).clearInvalidRegistration(any());
  }

  @Test
  @DisplayName("Firebase가 비활성화된 환경에서는 푸시 작업을 제출하지 않는다")
  void skipsDisabledFirebase() {
    // when
    service.submit(REQUEST);

    // then
    verifyNoInteractions(executor, notificationFacade, registrationAccessService);
  }

  @Test
  @DisplayName("실행 풀 포화는 알림 저장 흐름에 예외를 전파하지 않는다")
  void isolatesRejectedTask() {
    // given
    when(fcmClient.isAvailable()).thenReturn(true);
    doThrow(new TaskRejectedException("queue full")).when(executor).execute(any());

    // when
    service.submit(REQUEST);

    // then
    verifyNoInteractions(notificationFacade, registrationAccessService);
  }
}
