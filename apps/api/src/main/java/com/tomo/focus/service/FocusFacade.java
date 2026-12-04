package com.tomo.focus.service;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.focus.exception.FocusErrorCode;
import com.tomo.focus.service.command.ChangeFocusSessionStatusCommand;
import com.tomo.focus.service.command.ExtendFocusSessionCommand;
import com.tomo.focus.service.command.LinkFocusSessionTodoCommand;
import com.tomo.focus.service.command.StartFocusSessionCommand;
import com.tomo.focus.service.model.ActiveFocusSessionResult;
import com.tomo.focus.service.model.FocusSessionDetailResult;
import com.tomo.focus.service.model.FocusSessionDetailSummary;
import com.tomo.focus.service.model.FocusSessionListItemResult;
import com.tomo.focus.service.model.FocusSessionListResult;
import com.tomo.focus.service.model.FocusSessionResult;
import com.tomo.focus.service.model.FocusSessionStatusChangeOutcome;
import com.tomo.focus.service.model.FocusSessionStatusChangeResult;
import com.tomo.focus.service.model.FocusSessionSummaryItem;
import com.tomo.focus.service.model.FocusSessionSummaryPage;
import com.tomo.focus.service.model.FocusSessionTodoLinkResult;
import com.tomo.focus.service.query.FocusSessionListQuery;
import com.tomo.todo.service.TodoFocusQueryService;
import com.tomo.todo.service.model.TodoFocusAccess;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 집중 세션 생성·조회·상태 변경과 관련 도메인 검증을 조정한다. */
@Service
public class FocusFacade {
  private final FocusCommandService focusCommandService;
  private final FocusStatusCommandService focusStatusCommandService;
  private final FocusQueryService focusQueryService;
  private final TodoFocusQueryService todoFocusQueryService;
  private final ActiveUserWriteLock userFocusSessionLockService;

  /**
   * 집중 세션, To-do 검증 및 사용자 잠금 서비스를 주입받는다.
   *
   * @param focusCommandService 집중 세션 생성 서비스
   * @param focusStatusCommandService 집중 세션 상태 변경 서비스
   * @param focusQueryService 집중 세션 목록·기록 조회 서비스
   * @param todoFocusQueryService 집중 세션 연결용 To-do 조회 계약
   * @param userFocusSessionLockService 사용자별 집중 세션 요청 잠금 서비스
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Spring이 관리하는 집중 세션 조회·상태 변경 서비스를 주입받는다.")
  public FocusFacade(
      FocusCommandService focusCommandService,
      FocusStatusCommandService focusStatusCommandService,
      FocusQueryService focusQueryService,
      TodoFocusQueryService todoFocusQueryService,
      ActiveUserWriteLock userFocusSessionLockService) {
    this.focusCommandService = focusCommandService;
    this.focusStatusCommandService = focusStatusCommandService;
    this.focusQueryService = focusQueryService;
    this.todoFocusQueryService = todoFocusQueryService;
    this.userFocusSessionLockService = userFocusSessionLockService;
  }

  /**
   * 인증된 사용자의 활성 집중 세션을 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @return 활성 집중 세션과 서버 시각. 활성 세션이 없으면 session이 null인 결과
   * @throws BusinessException 인증 정보가 없거나 활성 세션 조회 권한이 없는 경우
   */
  public ActiveFocusSessionResult findActiveSession(String userId) {
    if (userId == null || userId.isBlank()) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
    return focusStatusCommandService.findActiveSession(userId);
  }

  /**
   * 인증된 사용자의 기간 내 종료된 집중 세션 목록을 조회한다.
   *
   * @param query 집중 세션 목록 조회 조건
   * @return To-do 제목이 결합된 집중 세션 목록 페이지 결과
   * @throws BusinessException 인증 정보가 없거나 조회 조건·페이지 파라미터가 유효하지 않은 경우
   */
  @Transactional(readOnly = true)
  public FocusSessionListResult getSessionList(FocusSessionListQuery query) {
    if (query == null) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    if (query.userId() == null || query.userId().isBlank()) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }

    FocusSessionSummaryPage summaryPage = focusQueryService.getSessionList(query);
    List<Long> todoIds =
        summaryPage.items().stream()
            .map(FocusSessionSummaryItem::todoId)
            .filter(Objects::nonNull)
            .distinct()
            .toList();
    Map<Long, String> todoTitleById =
        todoIds.isEmpty()
            ? Map.of()
            : todoFocusQueryService.findTodoTitlesByIds(query.userId(), todoIds);

    List<FocusSessionListItemResult> items =
        summaryPage.items().stream()
            .map(
                item ->
                    new FocusSessionListItemResult(
                        item.sessionId(),
                        item.status(),
                        item.focusMinutes(),
                        item.breakMinutes(),
                        item.repeatCount(),
                        item.totalFocusMinutes(),
                        item.todoId() == null ? null : todoTitleById.get(item.todoId()),
                        item.recordId(),
                        item.reflection(),
                        item.startedAt(),
                        item.endedAt()))
            .toList();

    return new FocusSessionListResult(
        items, summaryPage.page(), summaryPage.size(), summaryPage.totalElements());
  }

  /**
   * 인증된 사용자의 종료된 집중 세션 상세 정보를 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param sessionId 조회할 집중 세션 ID
   * @return To-do 제목이 결합된 집중 세션 상세 조회 결과
   * @throws BusinessException 인증 정보가 없거나 sessionId·권한·종료 상태 검증에 실패한 경우
   */
  @Transactional(readOnly = true)
  public FocusSessionDetailResult getSessionDetail(String userId, String sessionId) {
    if (userId == null || userId.isBlank()) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }

    FocusSessionDetailSummary summary = focusQueryService.getSessionDetail(userId, sessionId);
    String todoTitle =
        summary.todoId() == null
            ? null
            : todoFocusQueryService
                .findTodoTitlesByIds(userId, List.of(summary.todoId()))
                .get(summary.todoId());

    return new FocusSessionDetailResult(
        summary.sessionId(),
        summary.status(),
        summary.focusMinutes(),
        summary.breakMinutes(),
        summary.repeatCount(),
        summary.currentCount(),
        summary.totalFocusMinutes(),
        summary.totalPausedMinutes(),
        summary.totalBreakMinutes(),
        todoTitle,
        summary.startedAt(),
        summary.endedAt());
  }

  /**
   * 인증된 사용자의 집중 세션을 시작한다.
   *
   * @param command 집중 세션 시작 입력 값
   * @return 생성된 집중 세션의 문자열 기본 키
   * @throws BusinessException 인증 정보가 없거나 To-do 접근 권한 또는 입력값이 유효하지 않은 경우
   */
  @Transactional
  public FocusSessionResult startSession(StartFocusSessionCommand command) {
    if (command == null) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    if (command.userId() == null || command.userId().isBlank()) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
    FocusCommandService.validateStartCommand(command);

    if (!userFocusSessionLockService.lockUser(command.userId())) {
      throw new BusinessException(FocusErrorCode.FOCUS_SESSION_CREATE_FORBIDDEN);
    }
    if (command.todoId() != null) {
      TodoFocusAccess todoFocusAccess =
          todoFocusQueryService.getTodoFocusAccess(command.userId(), command.todoId());
      if (todoFocusAccess == TodoFocusAccess.FORBIDDEN) {
        throw new BusinessException(FocusErrorCode.TODO_ACCESS_FORBIDDEN);
      }
    }
    return focusCommandService.startSession(command);
  }

  /**
   * 인증된 사용자의 집중 세션에 소유한 To-do를 연결한다.
   *
   * @param command 집중 세션과 연결할 To-do 입력 값
   * @return To-do 연결 후 집중 세션 정보
   * @throws BusinessException 세션이 없거나 권한이 없거나 To-do 접근이 불가능하거나 세션이 종료된 경우
   */
  @Transactional
  public FocusSessionTodoLinkResult linkTodo(LinkFocusSessionTodoCommand command) {
    if (command == null) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    if (command.userId() == null || command.userId().isBlank()) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
    FocusSessionTodoLinkResult sessionResult = focusCommandService.getSessionForTodoLink(command);
    TodoFocusAccess todoFocusAccess =
        todoFocusQueryService.getTodoFocusAccess(command.userId(), command.todoId());
    if (todoFocusAccess == TodoFocusAccess.FORBIDDEN) {
      throw new BusinessException(FocusErrorCode.FOCUS_SESSION_TODO_LINK_FORBIDDEN);
    }
    focusCommandService.linkTodo(command);
    return sessionResult;
  }

  /**
   * 인증된 사용자의 집중 세션 상태를 변경한다.
   *
   * @param command 세션 소유자, 세션 ID와 요청 동작
   * @return 변경된 상태와 타이머 정보
   * @throws BusinessException 인증 정보, 접근 권한 또는 상태 전이가 유효하지 않은 경우
   */
  public FocusSessionStatusChangeResult changeStatus(ChangeFocusSessionStatusCommand command) {
    if (command == null) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    if (command.userId() == null || command.userId().isBlank()) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
    FocusSessionStatusChangeOutcome outcome = focusStatusCommandService.changeStatus(command);
    if (outcome.recoveryExpired()) {
      throw new BusinessException(FocusErrorCode.INVALID_FOCUS_SESSION_STATE);
    }
    return outcome.result();
  }

  /**
   * 인증된 사용자의 마지막 기본 회차 집중시간을 연장한다.
   *
   * @param command 세션 소유자, 세션 ID와 연장 시간
   * @throws BusinessException 인증 정보, 접근 권한, 세션 상태 또는 연장 시간이 유효하지 않은 경우
   */
  public void extendSession(ExtendFocusSessionCommand command) {
    if (command == null) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    if (command.userId() == null || command.userId().isBlank()) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
    boolean recoveryExpired = focusStatusCommandService.extendSession(command);
    if (recoveryExpired) {
      throw new BusinessException(FocusErrorCode.FOCUS_SESSION_EXTENSION_CONFLICT);
    }
  }
}
