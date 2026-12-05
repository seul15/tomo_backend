package com.tomo.focus.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomo.focus.entity.FocusSession;
import com.tomo.focus.entity.FocusSessionOutbox;
import com.tomo.focus.entity.FocusSessionOutboxEventType;
import com.tomo.focus.repository.FocusSessionOutboxRepository;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.stereotype.Component;

/** 집중 세션 접속 정보의 Transactional Outbox 이벤트를 기록한다. */
@Component
public class FocusSessionOutboxPublisher {
  private final FocusSessionOutboxRepository outboxRepository;
  private final ObjectMapper objectMapper;

  /**
   * Outbox 저장소와 JSON 변환기를 주입받는다.
   *
   * @param outboxRepository 집중 세션 Outbox 저장소
   * @param objectMapper JSON 변환기
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Spring이 관리하는 JPA Repository와 ObjectMapper를 주입받는다.")
  public FocusSessionOutboxPublisher(
      FocusSessionOutboxRepository outboxRepository, ObjectMapper objectMapper) {
    this.outboxRepository = outboxRepository;
    this.objectMapper = objectMapper;
  }

  /**
   * 세션 상태와 접속 정보가 포함된 동기화 이벤트를 저장한다.
   *
   * @param session 변경된 집중 세션
   * @param now 이벤트 생성 시각(UTC)
   */
  public void publish(FocusSession session, LocalDateTime now) {
    FocusSessionOutboxEventType eventType =
        session.getStatus().isTerminal()
            ? FocusSessionOutboxEventType.DELETE_SESSION
            : FocusSessionOutboxEventType.SYNC_SESSION;
    publishEvent(session, eventType, session.getEventVersion(), now);
  }

  /**
   * 탈퇴 세션의 기존 이벤트를 제거하고 마지막 버전 이후의 Redis 삭제 이벤트를 기록한다.
   *
   * @param sessions 삭제 대상 집중 세션
   * @param now 이벤트 생성 시각(UTC)
   */
  public void replaceWithAccountDeletionEvents(List<FocusSession> sessions, LocalDateTime now) {
    if (sessions.isEmpty()) {
      return;
    }
    outboxRepository.deleteAllBySessionIds(sessions.stream().map(FocusSession::getId).toList());
    for (FocusSession session : sessions) {
      publishEvent(
          session,
          FocusSessionOutboxEventType.DELETE_SESSION,
          Math.addExact(session.getEventVersion(), 1L),
          now);
    }
  }

  /**
   * 집중 세션의 접속 정보와 이벤트 버전을 포함한 Outbox 이벤트를 저장한다.
   *
   * @param session 대상 집중 세션
   * @param eventType Outbox 이벤트 유형
   * @param eventVersion 이벤트 버전
   * @param now 이벤트 생성 시각(UTC)
   */
  private void publishEvent(
      FocusSession session,
      FocusSessionOutboxEventType eventType,
      long eventVersion,
      LocalDateTime now) {
    String payload =
        serialize(
            new FocusSessionOutboxPayload(
                session.getUserId(),
                session.getLastSeenAt().toInstant(ZoneOffset.UTC).toEpochMilli(),
                Long.toString(eventVersion)));
    outboxRepository.save(
        new FocusSessionOutbox(session.getId(), eventType, eventVersion, payload, now));
  }

  /**
   * 집중 세션 Outbox 이벤트의 payload를 JSON 문자열로 변환한다.
   *
   * @param payload 변환할 Outbox 이벤트 데이터
   * @return JSON 형식의 payload 문자열
   * @throws IllegalStateException JSON 변환에 실패한 경우
   */
  private String serialize(FocusSessionOutboxPayload payload) {
    try {
      return objectMapper.writeValueAsString(payload);
    } catch (JsonProcessingException exception) {
      throw new IllegalStateException("집중 세션 Outbox payload를 JSON으로 변환할 수 없습니다.", exception);
    }
  }

  /**
   * 집중 세션 Outbox 이벤트에 저장할 접속 정보와 이벤트 버전.
   *
   * @param usersId 사용자 식별자
   * @param lastSeenAtEpochMillis 마지막 접속 시각(Epoch 밀리초)
   * @param eventVersion 이벤트 버전
   */
  private record FocusSessionOutboxPayload(
      String usersId, long lastSeenAtEpochMillis, String eventVersion) {}
}
