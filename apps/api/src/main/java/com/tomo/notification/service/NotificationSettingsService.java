package com.tomo.notification.service;

import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.notification.entity.NotificationSettings;
import com.tomo.notification.repository.NotificationSettingsRepository;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** To-do 알림 수신 설정을 관리한다. */
@Service
public class NotificationSettingsService implements NotificationSettingsAccessService {
  private static final String ENABLED = "1";
  private static final String DISABLED = "0";
  private final NotificationSettingsRepository repository;
  private final ActiveUserWriteLock activeUserWriteLock;
  private final Clock clock;

  /**
   * 설정 저장소, 공통 회원 잠금 및 UTC 시계를 주입받는다.
   *
   * @param repository 수신 설정 저장소
   * @param activeUserWriteLock 사용자 행 잠금 계약
   * @param clock UTC 기준 시계
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public NotificationSettingsService(
      NotificationSettingsRepository repository,
      ActiveUserWriteLock activeUserWriteLock,
      Clock clock) {
    this.repository = repository;
    this.activeUserWriteLock = activeUserWriteLock;
    this.clock = clock;
  }

  /**
   * 기존 가입 트랜잭션에서 누락된 설정만 기본 ON으로 초기화한다.
   *
   * @param userId 사용자 ID
   */
  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void initialize(String userId) {
    if (!repository.existsById(userId)) {
      repository.saveAndFlush(new NotificationSettings(userId, ENABLED, now()));
    }
  }

  /**
   * 저장된 To-do 수신 설정을 조회한다.
   *
   * @param userId 사용자 ID
   * @return 수신 여부
   * @throws BusinessException 필수 설정 행이 누락된 경우
   */
  @Override
  @Transactional(readOnly = true)
  public boolean isEnabled(String userId) {
    return ENABLED.equals(requireSettings(userId).getTodoEnabledYn());
  }

  /**
   * 알림 예약 시각 이전부터 수신 ON이 유지되고 있는지 확인한다.
   *
   * @param userId 사용자 ID
   * @param scheduledFor UTC 예약 시각
   * @return 현재 수신 ON이며 예약 시각 이전부터 유지된 경우 true
   * @throws BusinessException 필수 설정 행이 누락된 경우
   */
  @Transactional(readOnly = true)
  public boolean isEnabledForReminder(String userId, LocalDateTime scheduledFor) {
    NotificationSettings settings = requireSettings(userId);
    return ENABLED.equals(settings.getTodoEnabledYn())
        && settings.getUpdatedAt().isBefore(scheduledFor);
  }

  /**
   * 회원 잠금 아래 설정을 변경한다. 같은 값 요청은 변경 시각을 보존한다.
   *
   * @param userId 인증된 사용자 ID
   * @param enabled 수신 여부
   * @throws BusinessException 회원이 비활성이거나 설정 데이터가 유효하지 않은 경우
   */
  @Override
  @Transactional
  public void updateEnabled(String userId, boolean enabled) {
    activeUserWriteLock.requireActiveUser(userId);
    NotificationSettings settings = requireSettings(userId);
    String next = enabled ? ENABLED : DISABLED;
    if (!next.equals(settings.getTodoEnabledYn())) {
      LocalDateTime changedAt = now();
      // 서버 시간 오차로 실제 변경 순서가 역전되지 않도록 기존 시각을 보존한다.
      if (changedAt.isBefore(settings.getUpdatedAt())) {
        changedAt = settings.getUpdatedAt();
      }
      if (repository.updateEnabled(userId, next, changedAt) != 1) {
        throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
      }
    }
  }

  /**
   * 탈퇴 트랜잭션에서 해당 회원의 설정을 삭제한다.
   *
   * @param userId 사용자 ID
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void deleteAllByUserId(String userId) {
    repository.deleteAllByUserId(userId);
  }

  private NotificationSettings requireSettings(String userId) {
    NotificationSettings settings =
        repository
            .findById(userId)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR));
    if (!ENABLED.equals(settings.getTodoEnabledYn())
        && !DISABLED.equals(settings.getTodoEnabledYn())) {
      throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
    }
    return settings;
  }

  private LocalDateTime now() {
    return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
  }
}
