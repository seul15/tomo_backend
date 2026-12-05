package com.tomo.notification.service;

import com.tomo.common.auth.session.PushRegistrationAccessService;
import com.tomo.common.auth.session.PushRegistrationAccessService.Registration;
import com.tomo.integration.messaging.FcmClient;
import com.tomo.integration.messaging.FcmClient.Outcome;
import com.tomo.integration.messaging.FcmClient.Target;
import com.tomo.notification.entity.NotificationType;
import com.tomo.notification.service.NotificationFacade.PushRequest;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Service;

/** DB 커밋 이후에만 유효한 등록 대상으로 푸시를 시도한다. */
@Service
public class NotificationPushService {
  private static final Logger LOG = LoggerFactory.getLogger(NotificationPushService.class);
  private static final int BATCH_SIZE = 25;
  private final NotificationFacade notificationFacade;
  private final PushRegistrationAccessService registrationAccessService;
  private final FcmClient fcmClient;
  private final TaskExecutor executor;
  private final Clock clock;

  /**
   * 발송 조건 조회, 등록 정리, FCM 연결 및 전용 실행 풀을 주입받는다.
   *
   * @param notificationFacade 최신 발송 조건 조회 Facade
   * @param registrationAccessService 로그인 세션 등록 계약
   * @param fcmClient FCM 외부 클라이언트
   * @param executor 제한된 푸시 작업 실행 풀
   * @param clock UTC 기준 시계
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public NotificationPushService(
      NotificationFacade notificationFacade,
      PushRegistrationAccessService registrationAccessService,
      FcmClient fcmClient,
      @Qualifier("notificationPushExecutor") TaskExecutor executor,
      Clock clock) {
    this.notificationFacade = notificationFacade;
    this.registrationAccessService = registrationAccessService;
    this.fcmClient = fcmClient;
    this.executor = executor;
    this.clock = clock;
  }

  /**
   * 커밋된 알림의 푸시를 비동기 실행한다. 대기열이 가득 차면 DB 알림만 유지한다.
   *
   * @param request 커밋된 신규 예약 알림 정보
   */
  public void submit(PushRequest request) {
    if (!fcmClient.isAvailable()) {
      return;
    }
    try {
      executor.execute(
          () -> {
            try {
              send(request);
            } catch (RuntimeException exception) {
              LOG.error(
                  "푸시 처리 실패. notificationId={}, type={}",
                  request.notificationId(),
                  exception.getClass().getSimpleName());
            }
          });
    } catch (TaskRejectedException exception) {
      LOG.warn("푸시 작업 대기열 포화 또는 종료. notificationId={}", request.notificationId());
    }
  }

  /**
   * 커밋된 예약 알림을 유효한 로그인 세션의 브라우저 설치에 배치 단위로 발송한다.
   *
   * <p>외부 호출 동안 DB 트랜잭션을 유지하지 않으며, 각 배치의 발송 전에 최신 등록 정보와 수신 설정, 읽음 상태, 집중 상태 및 남은 유효 시간을 다시 확인한다.
   *
   * <p>동일 작업에서 이미 발송을 시도한 세션은 제외한다. Firebase가 무효 등록으로 판정한 경우에만 발송 당시 등록 버전을 기준으로 해제를 시도하며, 일반 발송
   * 실패는 재시도하지 않는다.
   *
   * @param request 커밋된 예약 알림의 푸시 작업
   */
  void send(PushRequest request) {
    Set<Long> attemptedSessions = new HashSet<>();
    while (remainingSeconds(request) > 0) {
      List<Registration> registrations =
          registrationAccessService.findActiveRegistrations(request.candidate().userId()).stream()
              .filter(registration -> !attemptedSessions.contains(registration.sessionId()))
              .limit(BATCH_SIZE)
              .toList();
      if (registrations.isEmpty() || !notificationFacade.isPushEligible(request)) {
        return;
      }
      long ttl = remainingSeconds(request);
      if (ttl <= 0) {
        return;
      }
      List<Target> targets =
          registrations.stream()
              .map(
                  registration ->
                      new Target(
                          registration.fid(),
                          Map.of(
                              "notificationId",
                              request.notificationId().toString(),
                              "type",
                              NotificationType.TODO_REMINDER.getApiName(),
                              "todoId",
                              request.candidate().todoId().toString(),
                              "sessionId",
                              Long.toString(registration.sessionId()),
                              "revision",
                              registration.version(),
                              "validUntil",
                              request.validUntil().atOffset(ZoneOffset.UTC).toString())))
              .toList();
      List<Outcome> outcomes = fcmClient.sendEach(targets, ttl);
      for (int i = 0; i < registrations.size(); i++) {
        Registration registration = registrations.get(i);
        attemptedSessions.add(registration.sessionId());
        if (outcomes.get(i) == Outcome.UNREGISTERED) {
          try {
            registrationAccessService.clearInvalidRegistration(registration);
          } catch (RuntimeException exception) {
            LOG.warn(
                "무효 푸시 등록 정보 정리 실패. sessionId={}, type={}",
                registration.sessionId(),
                exception.getClass().getSimpleName());
          }
        }
      }
      if (registrations.size() < BATCH_SIZE) {
        return;
      }
    }
  }

  /**
   * 만료된 로그인 세션의 등록 정보를 작은 단위로 정리한다.
   *
   * @param limit 최대 해제 건수
   * @return 해제된 건수
   */
  public int clearExpiredRegistrations(int limit) {
    return registrationAccessService.clearExpiredRegistrations(limit);
  }

  /**
   * 대기 및 배치 처리 시간을 반영하여 남은 푸시 TTL을 계산한다. 예약 유예 시간을 초과하지 않도록 제한한다.
   *
   * @param request 원래 예약 시각을 기준으로 유효기간이 정해진 푸시 작업
   * @return 남은 유효 시간(초). 0 이하이면 발송하지 않음
   */
  private long remainingSeconds(PushRequest request) {
    return Math.min(
        Duration.ofMinutes(NotificationFacade.GRACE_MINUTES).toSeconds(),
        Duration.between(clock.instant(), request.validUntil().toInstant(ZoneOffset.UTC))
            .toSeconds());
  }
}
