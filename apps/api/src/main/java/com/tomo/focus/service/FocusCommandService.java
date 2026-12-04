package com.tomo.focus.service;

import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.focus.entity.FocusInterval;
import com.tomo.focus.entity.FocusIntervalKind;
import com.tomo.focus.entity.FocusRound;
import com.tomo.focus.entity.FocusSession;
import com.tomo.focus.entity.FocusSessionStatus;
import com.tomo.focus.exception.FocusErrorCode;
import com.tomo.focus.repository.FocusIntervalRepository;
import com.tomo.focus.repository.FocusRoundRepository;
import com.tomo.focus.repository.FocusSessionRepository;
import com.tomo.focus.service.command.LinkFocusSessionTodoCommand;
import com.tomo.focus.service.command.StartFocusSessionCommand;
import com.tomo.focus.service.model.FocusSessionResult;
import com.tomo.focus.service.model.FocusSessionTodoLinkResult;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 집중 세션 생성·To-do 연결 및 회원 탈퇴에 따른 집중 기록 삭제를 수행한다. */
@Service
public class FocusCommandService implements FocusWithdrawalService {
  private static final Logger LOG = LoggerFactory.getLogger(FocusCommandService.class);
  private static final List<FocusSessionStatus> ACTIVE_STATUSES =
      List.of(
          FocusSessionStatus.FOCUSING,
          FocusSessionStatus.RESTING,
          FocusSessionStatus.PAUSED,
          FocusSessionStatus.AWAITING_EXTENSION);
  private static final List<FocusSessionStatus> TERMINAL_STATUSES =
      List.of(FocusSessionStatus.COMPLETED, FocusSessionStatus.STOPPED);
  private static final int MAX_MINUTES = Integer.MAX_VALUE / 60;

  private final FocusSessionRepository focusSessionRepository;
  private final FocusRoundRepository focusRoundRepository;
  private final FocusIntervalRepository focusIntervalRepository;
  private final FocusSessionOutboxPublisher outboxPublisher;
  private final Clock clock;

  /**
   * 집중 세션과 회차·구간 저장소 및 기준 시각을 주입받는다.
   *
   * @param focusSessionRepository 집중 세션 저장소
   * @param focusRoundRepository 집중 세션 회차 저장소
   * @param focusIntervalRepository 집중 세션 시간 구간 저장소
   * @param outboxPublisher Redis 동기화 Outbox 기록기
   * @param clock UTC 기준 시계
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public FocusCommandService(
      FocusSessionRepository focusSessionRepository,
      FocusRoundRepository focusRoundRepository,
      FocusIntervalRepository focusIntervalRepository,
      FocusSessionOutboxPublisher outboxPublisher,
      Clock clock) {
    this.focusSessionRepository = focusSessionRepository;
    this.focusRoundRepository = focusRoundRepository;
    this.focusIntervalRepository = focusIntervalRepository;
    this.outboxPublisher = outboxPublisher;
    this.clock = clock;
  }

  /**
   * 인증된 사용자의 집중 세션을 시작한다.
   *
   * @param command 집중 세션 시작 입력 값
   * @return 생성된 집중 세션의 문자열 기본 키
   * @throws BusinessException 요청 값이 유효하지 않거나 활성 집중 세션이 이미 있는 경우
   * @throws IllegalStateException 생성 후 세션을 다시 조회하거나 접속 정보를 기록하지 못한 경우
   */
  @Transactional
  public FocusSessionResult startSession(StartFocusSessionCommand command) {
    validateStartCommand(command);
    if (focusSessionRepository.existsByUserIdAndStatusIn(command.userId(), ACTIVE_STATUSES)) {
      LOG.debug("집중 세션 생성 거부. 사용자에게 활성 세션이 이미 존재함");
      throw new BusinessException(FocusErrorCode.FOCUS_SESSION_ALREADY_ACTIVE);
    }

    String sessionId = "session_" + UUID.randomUUID().toString().replace("-", "");
    LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
    FocusSession session =
        new FocusSession(
            sessionId,
            command.userId(),
            command.todoId(),
            command.repeatCount(),
            Math.multiplyExact(command.focusMinutes(), 60),
            Math.multiplyExact(command.breakMinutes(), 60),
            now);
    FocusSession saved = focusSessionRepository.saveAndFlush(session);
    int contactUpdated = focusSessionRepository.recordSuccessfulContact(saved.getId(), now);
    if (contactUpdated != 1) {
      throw new IllegalStateException("집중 세션 접속 정보를 기록하지 못했습니다.");
    }
    saved =
        focusSessionRepository
            .findById(saved.getId())
            .orElseThrow(() -> new IllegalStateException("생성한 집중 세션을 찾을 수 없습니다."));
    FocusRound firstRound =
        focusRoundRepository.saveAndFlush(
            new FocusRound(
                saved.getId(), 1, saved.getFocusSeconds(), saved.getBreakSeconds(), now));
    focusIntervalRepository.saveAndFlush(
        new FocusInterval(firstRound.getId(), FocusIntervalKind.FOCUS, now));
    outboxPublisher.publish(saved, now);
    return new FocusSessionResult(saved.getId());
  }

  /**
   * 집중 세션의 To-do 연결 대상 세션을 조회하고 접근 가능 여부를 확인한다.
   *
   * @param command 세션 소유자, 세션 ID와 연결할 To-do ID
   * @return 변경 후 응답에 사용할 집중 세션 정보
   * @throws BusinessException 세션 ID가 잘못되었거나 세션이 없거나 소유자가 아니거나 세션이 종료된 경우
   */
  public FocusSessionTodoLinkResult getSessionForTodoLink(LinkFocusSessionTodoCommand command) {
    validateTodoLinkCommand(command);
    FocusSession session =
        focusSessionRepository
            .findById(command.sessionId())
            .orElseThrow(() -> new BusinessException(FocusErrorCode.FOCUS_SESSION_NOT_FOUND));
    if (!session.getUserId().equals(command.userId())) {
      throw new BusinessException(FocusErrorCode.FOCUS_SESSION_TODO_LINK_FORBIDDEN);
    }
    if (TERMINAL_STATUSES.contains(session.getStatus())) {
      throw new BusinessException(FocusErrorCode.FOCUS_SESSION_TODO_LINK_CONFLICT);
    }
    return FocusSessionTodoLinkResult.from(session);
  }

  /**
   * To-do 연결을 종료 상태 전이와 경합하지 않도록 조건부 갱신한다.
   *
   * @param command 세션 소유자, 세션 ID와 연결할 To-do ID
   * @throws BusinessException 세션이 조회 후 종료 상태로 전이된 경우
   */
  public void linkTodo(LinkFocusSessionTodoCommand command) {
    int updatedCount =
        focusSessionRepository.updateTodoId(
            command.sessionId(),
            command.userId(),
            command.todoId(),
            LocalDateTime.now(clock),
            TERMINAL_STATUSES);
    if (updatedCount != 1) {
      throw new BusinessException(FocusErrorCode.FOCUS_SESSION_TODO_LINK_CONFLICT);
    }
  }

  private static void validateTodoLinkCommand(LinkFocusSessionTodoCommand command) {
    if (command == null
        || command.userId() == null
        || command.userId().isBlank()
        || command.sessionId() == null
        || command.sessionId().isBlank()
        || command.todoId() == null
        || command.todoId() <= 0) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  /**
   * 집중 세션 시작 요청 값을 검증한다.
   *
   * @param command 검증할 입력 값
   * @throws BusinessException 사용자 ID 또는 분 단위 설정값이 유효하지 않은 경우
   */
  public static void validateStartCommand(StartFocusSessionCommand command) {
    if (command == null
        || command.userId() == null
        || command.userId().isBlank()
        || command.focusMinutes() == null
        || command.focusMinutes() <= 0
        || command.focusMinutes() > MAX_MINUTES
        || command.breakMinutes() == null
        || command.breakMinutes() < 0
        || command.breakMinutes() > MAX_MINUTES
        || command.repeatCount() == null
        || command.repeatCount() <= 0
        || (command.todoId() != null && command.todoId() <= 0)) {
      LOG.debug("집중 세션 시작 요청 유효성 검증 실패");
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  /**
   * 탈퇴 회원이 소유한 모든 집중 세션의 ID를 조회한다.
   *
   * <p>집중 세션에 연결된 회고를 먼저 삭제하기 위해 사용한다. 호출자는 회원 탈퇴 트랜잭션에서 사용자 행 잠금을 확보해야 한다.
   *
   * @param userId 탈퇴 사용자 ID
   * @return 삭제 대상 집중 세션 ID 목록
   */
  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public List<String> findSessionIdsForWithdrawal(String userId) {
    return focusSessionRepository.findSessionIdsByUserId(userId);
  }

  /**
   * 탈퇴 회원의 모든 집중 세션과 하위 학습 기록을 물리 삭제한다.
   *
   * <p>사용자 행 잠금과 회고 삭제가 선행된 회원 탈퇴 트랜잭션에서 수행한다. 삭제 대상 집중 세션을 배타 잠금으로 조회하고 기존 Outbox 이벤트를 Redis 삭제
   * 이벤트로 교체한다.
   *
   * <p>외래 키 제약에 따라 시간 구간, 회차, 집중 세션 순으로 삭제한다. 삭제 대상 집중 세션이 없으면 추가 작업을 수행하지 않는다.
   *
   * @param userId 탈퇴 사용자 ID
   */
  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void deleteAllByUserId(String userId) {
    List<FocusSession> sessions = focusSessionRepository.findAllByUserIdForUpdate(userId);
    if (sessions.isEmpty()) {
      return;
    }

    List<String> sessionIds = sessions.stream().map(FocusSession::getId).toList();
    LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);

    outboxPublisher.replaceWithAccountDeletionEvents(sessions, now);

    focusIntervalRepository.deleteAllBySessionIds(sessionIds);
    focusRoundRepository.deleteAllBySessionIds(sessionIds);
    focusSessionRepository.deleteAllByUserId(userId);
  }
}
