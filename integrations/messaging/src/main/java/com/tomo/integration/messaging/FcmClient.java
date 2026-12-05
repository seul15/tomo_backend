package com.tomo.integration.messaging;

import com.google.firebase.messaging.BatchResponse;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;
import com.google.firebase.messaging.SendResponse;
import com.google.firebase.messaging.WebpushConfig;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** FID 대상 FCM data-only 메시지 전송과 기술 오류 변환을 담당한다. */
public final class FcmClient implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(FcmClient.class);
  private static final int MAX_BATCH_SIZE = 500;
  private static final long MAX_TTL_SECONDS = Duration.ofDays(28).toSeconds();
  private final FirebaseMessaging messaging;
  private final Runnable shutdown;

  /**
   * Firebase 메시징 연결과 연결 종료에 사용할 콜백을 전달받는다.
   *
   * <p>Firebase가 설정되지 않았거나 초기화에 실패한 환경에서는 메시징 연결 없이 생성하여 일반 알림 기능에 영향을 주지 않도록 한다.
   *
   * @param messaging Firebase 메시징 연결. 푸시 비활성화 상태이면 null
   * @param shutdown Firebase 연결 종료 콜백. 비활성화 상태에서는 빈 콜백
   */
  FcmClient(FirebaseMessaging messaging, Runnable shutdown) {
    this.messaging = messaging;
    this.shutdown = shutdown;
  }

  /**
   * Firebase 연결이 초기화되었는지 확인한다.
   *
   * @return 푸시 발송 시도가 가능하면 true
   */
  public boolean isAvailable() {
    return messaging != null;
  }

  /**
   * 입력 순서와 같은 순서로 각 설치에 대한 FCM 접수 결과를 반환한다. FCM 접수 성공은 실제 브라우저에 표시되었다는 뜻이 아니다.
   *
   * <p>FCM의 기술적 TTL 범위만 검증하며 개별 업무의 만료 정책은 호출자가 결정한다. TTL 0은 즉시 전달할 수 없는 메시지를 보관하지 않는 FCM의 정상적인
   * 요청이다.
   *
   * @param targets 발송 대상과 data-only 메시지(최대 500건)
   * @param ttlSeconds 메시지 최대 보관 시간(초, 0~2,419,200)
   * @return 입력 순서와 동일한 발송 결과
   * @throws IllegalArgumentException 배치 크기나 TTL이 허용 범위를 벗어난 경우
   */
  public List<Outcome> sendEach(List<Target> targets, long ttlSeconds) {
    if (targets.isEmpty()) {
      return List.of();
    }
    if (targets.size() > MAX_BATCH_SIZE || ttlSeconds < 0 || ttlSeconds > MAX_TTL_SECONDS) {
      throw new IllegalArgumentException("푸시 배치 또는 TTL이 유효하지 않습니다.");
    }
    if (messaging == null) {
      return failed(targets.size());
    }
    try {
      List<Message> messages =
          targets.stream()
              .map(
                  target ->
                      Message.builder()
                          .setFid(target.fid())
                          .putAllData(target.data())
                          .setWebpushConfig(
                              WebpushConfig.builder()
                                  .putHeader("TTL", Long.toString(ttlSeconds))
                                  .build())
                          .build())
              .toList();
      BatchResponse response = messaging.sendEach(messages);
      List<SendResponse> responses = response.getResponses();
      if (responses.size() != targets.size()) {
        LOG.error("FCM 배치 결과 수 불일치. expected={}, actual={}", targets.size(), responses.size());
        return failed(targets.size());
      }
      List<Outcome> results = new ArrayList<>(responses.size());
      for (SendResponse item : responses) {
        if (item.isSuccessful()) {
          results.add(Outcome.ACCEPTED);
        } else {
          FirebaseMessagingException exception = item.getException();
          MessagingErrorCode code = exception == null ? null : exception.getMessagingErrorCode();
          LOG.warn("FCM 개별 발송 실패. code={}", code);
          // INVALID_ARGUMENT는 payload 자체의 오류일 수 있으므로 등록을 삭제하지 않는다.
          results.add(
              code == MessagingErrorCode.UNREGISTERED ? Outcome.UNREGISTERED : Outcome.FAILED);
        }
      }
      return List.copyOf(results);
    } catch (FirebaseMessagingException exception) {
      LOG.warn("FCM 배치 발송 실패. code={}", exception.getMessagingErrorCode());
      return failed(targets.size());
    } catch (RuntimeException exception) {
      LOG.error("FCM 배치 처리 실패. type={}", exception.getClass().getSimpleName());
      return failed(targets.size());
    }
  }

  /**
   * 배치 전체가 실패했거나 결과를 확정할 수 없을 때 입력 대상 수만큼 실패 결과를 반환한다.
   *
   * @param count 발송 대상 수
   * @return 입력 대상 수와 동일한 불변 실패 결과 목록
   */
  private static List<Outcome> failed(int count) {
    return Collections.nCopies(count, Outcome.FAILED);
  }

  /** Firebase 연결을 종료한다. */
  @Override
  public void close() {
    shutdown.run();
  }

  /**
   * Firebase 설치별 메시지. 민감한 등록 정보는 로그에 출력하지 않는다.
   *
   * @param fid Firebase 설치 ID
   * @param data 클라이언트 전달 데이터
   */
  public record Target(String fid, Map<String, String> data) {
    /**
     * 전달 데이터의 불변 스냅샷을 생성한다.
     *
     * @param fid Firebase 설치 ID
     * @param data 클라이언트 전달 데이터
     */
    public Target {
      data = Map.copyOf(data);
    }

    /** 발송 대상의 민감한 설치 ID를 마스킹한다. */
    @Override
    public String toString() {
      return "Target[fid=******]";
    }
  }

  /** FCM 접수 및 등록 정보 정리 여부를 구분하는 기술 결과. */
  public enum Outcome {
    /** Firebase가 메시지를 접수했다. */
    ACCEPTED,
    /** Firebase가 설치 등록을 무효로 판정했다. */
    UNREGISTERED,
    /** 발송 실패 또는 결과 불확실. */
    FAILED
  }
}
