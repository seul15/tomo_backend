package com.tomo.integration.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.api.client.json.GenericJson;
import com.google.api.client.json.gson.GsonFactory;
import com.google.firebase.messaging.BatchResponse;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;
import com.google.firebase.messaging.SendResponse;
import com.tomo.integration.messaging.FcmClient.Outcome;
import com.tomo.integration.messaging.FcmClient.Target;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class FcmClientTest {
  private static final Target FIRST =
      new Target("c123456789012345678901", Map.of("notificationId", "50"));
  private static final Target SECOND =
      new Target("d123456789012345678901", Map.of("notificationId", "50"));

  @Test
  @DisplayName("FCM의 접수 결과와 UNREGISTERED 오류만 구분하여 원래 순서대로 반환한다")
  void distinguishesUnregisteredFromOtherFailures() throws FirebaseMessagingException {
    // given
    FirebaseMessaging messaging = mock(FirebaseMessaging.class);
    BatchResponse batch = mock(BatchResponse.class);
    SendResponse accepted = mock(SendResponse.class);
    SendResponse rejected = mock(SendResponse.class);
    FirebaseMessagingException exception = mock(FirebaseMessagingException.class);
    when(accepted.isSuccessful()).thenReturn(true);
    when(rejected.getException()).thenReturn(exception);
    when(exception.getMessagingErrorCode()).thenReturn(MessagingErrorCode.UNREGISTERED);
    when(batch.getResponses()).thenReturn(List.of(accepted, rejected));
    when(messaging.sendEach(anyList())).thenReturn(batch);
    try (FcmClient client = new FcmClient(messaging, () -> {})) {
      // when
      List<Outcome> outcomes = client.sendEach(List.of(FIRST, SECOND), 240);

      // then
      assertThat(outcomes).containsExactly(Outcome.ACCEPTED, Outcome.UNREGISTERED);
      verify(messaging).sendEach(anyList());
    }
  }

  @Test
  @DisplayName("INVALID_ARGUMENT 및 배치 전체 장애는 무효 설치로 판단하지 않는다")
  void keepsRegistrationOnMessageOrBatchError() throws FirebaseMessagingException {
    // given
    FirebaseMessaging messaging = mock(FirebaseMessaging.class);
    BatchResponse batch = mock(BatchResponse.class);
    SendResponse rejected = mock(SendResponse.class);
    FirebaseMessagingException exception = mock(FirebaseMessagingException.class);
    when(rejected.getException()).thenReturn(exception);
    when(exception.getMessagingErrorCode()).thenReturn(MessagingErrorCode.INVALID_ARGUMENT);
    when(batch.getResponses()).thenReturn(List.of(rejected));
    when(messaging.sendEach(anyList())).thenReturn(batch).thenThrow(exception);
    try (FcmClient client = new FcmClient(messaging, () -> {})) {
      // when
      List<Outcome> messageFailure = client.sendEach(List.of(FIRST), 240);
      List<Outcome> batchFailure = client.sendEach(List.of(FIRST), 240);

      // then
      assertThat(messageFailure).containsExactly(Outcome.FAILED);
      assertThat(batchFailure).containsExactly(Outcome.FAILED);
    }
  }

  @Test
  @DisplayName("BE-29-5: FCM SDK 메시지는 data-only 데이터와 Web Push TTL만 전달한다")
  void buildsDataOnlySdkMessage() throws Exception {
    // given
    Map<String, String> data =
        Map.of(
            "notificationId", "50",
            "type", "TODO",
            "todoId", "15",
            "sessionId", "10",
            "revision", "2026-12-05T10:00:00Z",
            "validUntil", "2026-12-05T10:05:00Z");
    Target target = new Target(FIRST.fid(), data);
    FirebaseMessaging messaging = mock(FirebaseMessaging.class);
    BatchResponse batch = mock(BatchResponse.class);
    SendResponse accepted = mock(SendResponse.class);
    when(accepted.isSuccessful()).thenReturn(true);
    when(batch.getResponses()).thenReturn(List.of(accepted));
    when(messaging.sendEach(anyList())).thenReturn(batch);
    try (FcmClient client = new FcmClient(messaging, () -> {})) {
      // when
      assertThat(client.sendEach(List.of(target), 240)).containsExactly(Outcome.ACCEPTED);

      // then
      ArgumentCaptor<List<Message>> captor = ArgumentCaptor.captor();
      verify(messaging).sendEach(captor.capture());
      assertThat(captor.getValue()).hasSize(1);
      GsonFactory factory = GsonFactory.getDefaultInstance();
      GenericJson payload =
          factory.fromString(factory.toString(captor.getValue().getFirst()), GenericJson.class);
      assertThat(payload.get("data")).isEqualTo(data);
      assertThat(payload.get("fid")).isEqualTo(target.fid());
      assertThat(payload.get("notification")).isNull();
      assertThat(payload.get("webpush")).isEqualTo(Map.of("headers", Map.of("TTL", "240")));
    }
  }

  @ParameterizedTest
  @ValueSource(longs = {0L, 301L, 2_419_200L})
  @DisplayName("업무 예약 유예 시간과 관계없이 FCM이 허용하는 TTL은 발송 요청에 사용할 수 있다")
  void acceptsFcmTtlRange(long ttlSeconds) throws FirebaseMessagingException {
    // given
    FirebaseMessaging messaging = mock(FirebaseMessaging.class);
    BatchResponse batch = mock(BatchResponse.class);
    SendResponse accepted = mock(SendResponse.class);
    when(accepted.isSuccessful()).thenReturn(true);
    when(batch.getResponses()).thenReturn(List.of(accepted));
    when(messaging.sendEach(anyList())).thenReturn(batch);
    try (FcmClient client = new FcmClient(messaging, () -> {})) {
      // when
      List<Outcome> outcomes = client.sendEach(List.of(FIRST), ttlSeconds);

      // then
      assertThat(outcomes).containsExactly(Outcome.ACCEPTED);
      verify(messaging).sendEach(anyList());
    }
  }

  @ParameterizedTest
  @ValueSource(longs = {-1L, 2_419_201L})
  @DisplayName("FCM의 기술적 TTL 범위를 벗어나면 SDK를 호출하지 않는다")
  void rejectsInvalidFcmTtl(long ttlSeconds) {
    // given
    FirebaseMessaging messaging = mock(FirebaseMessaging.class);
    try (FcmClient client = new FcmClient(messaging, () -> {})) {
      // then
      assertThatIllegalArgumentException()
          .isThrownBy(() -> client.sendEach(List.of(FIRST), ttlSeconds));
      verifyNoInteractions(messaging);
    }
  }

  @Test
  @DisplayName("전송 대상이 없으면 SDK를 호출하지 않는다")
  void skipsEmptyBatch() {
    // given
    FirebaseMessaging messaging = mock(FirebaseMessaging.class);
    try (FcmClient client = new FcmClient(messaging, () -> {})) {
      // when
      List<Outcome> outcomes = client.sendEach(List.of(), 240);

      // then
      assertThat(outcomes).isEmpty();
      verifyNoInteractions(messaging);
    }
  }

  @Test
  @DisplayName("프로젝트 설정이 없으면 Firebase 없이 동작한다")
  void disablesUnconfiguredFirebase() {
    // when
    try (FcmClient client = new FcmConfiguration().fcmClient("")) {
      // then
      assertThat(client.isAvailable()).isFalse();
      assertThat(client.sendEach(List.of(FIRST), 240)).containsExactly(Outcome.FAILED);
    }
  }
}
