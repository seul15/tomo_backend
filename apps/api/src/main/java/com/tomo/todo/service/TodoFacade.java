package com.tomo.todo.service;

import com.tomo.category.service.CategoryTodoQueryService;
import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.todo.service.command.CreateTodoCommand;
import com.tomo.todo.service.command.UpdateTodoCommand;
import com.tomo.todo.service.command.UpdateTodoCompletionCommand;
import com.tomo.todo.service.model.TodoCalendarItemResult;
import com.tomo.todo.service.model.TodoDetailResult;
import com.tomo.todo.service.model.TodoListResult;
import com.tomo.todo.service.query.TodoCalendarQuery;
import com.tomo.todo.service.query.TodoListQuery;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 사용자 인증 식별자 확인, 카테고리 존재 검증 및 To-do 업무 서비스를 조정한다. */
@Service
public class TodoFacade {
  private static final Logger LOG = LoggerFactory.getLogger(TodoFacade.class);

  private final TodoCommandService todoCommandService;
  private final TodoQueryService todoQueryService;
  private final CategoryTodoQueryService categoryTodoQueryService;
  private final ActiveUserWriteLock activeUserWriteLock;

  /**
   * To-do 생성·변경·조회 서비스와 카테고리 조회 인터페이스를 주입받는다.
   *
   * @param todoCommandService To-do 생성·변경 서비스
   * @param todoQueryService To-do 조회 서비스
   * @param categoryTodoQueryService 공부 카테고리 존재 조회 인터페이스
   * @param activeUserWriteLock 탈퇴와 쓰기 요청을 직렬화하는 사용자 잠금 계약
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Spring이 관리하는 서비스 빈을 공유 의존성으로 주입받는다.")
  public TodoFacade(
      TodoCommandService todoCommandService,
      TodoQueryService todoQueryService,
      CategoryTodoQueryService categoryTodoQueryService,
      ActiveUserWriteLock activeUserWriteLock) {
    this.todoCommandService = todoCommandService;
    this.todoQueryService = todoQueryService;
    this.categoryTodoQueryService = categoryTodoQueryService;
    this.activeUserWriteLock = activeUserWriteLock;
  }

  /**
   * 인증된 사용자의 To-do를 생성한다.
   *
   * @param command To-do 생성 입력 값
   * @throws BusinessException 인증 정보가 없거나, 입력값·카테고리가 유효하지 않거나, 동시 요청 충돌이 발생한 경우
   */
  @Transactional
  public void createTodo(CreateTodoCommand command) {
    if (command == null || command.userId() == null || command.userId().isBlank()) {
      LOG.debug("To-do 생성 거부. 인증 사용자 ID 없음");
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }

    TodoCommandService.validateCreateCommand(command);
    activeUserWriteLock.requireActiveUser(command.userId());

    if (!categoryTodoQueryService.existsUserCategory(command.userId(), command.category())) {
      LOG.debug("To-do 생성 거부. 사용자 소유 카테고리가 존재하지 않음");
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }

    todoCommandService.createTodo(command);
  }

  /**
   * 인증된 사용자의 To-do를 수정한다.
   *
   * @param command To-do 수정 입력 값
   * @throws BusinessException 인증 정보가 없거나, 입력값·카테고리가 유효하지 않거나, To-do가 존재하지 않거나, 수정 권한이 없거나, 동시 수정
   *     충돌이 발생한 경우
   */
  @Transactional
  public void updateTodo(UpdateTodoCommand command) {
    if (command == null || command.userId() == null || command.userId().isBlank()) {
      LOG.debug("To-do 수정 거부. 인증 사용자 ID 없음");
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }

    TodoCommandService.validateUpdateCommand(command);
    activeUserWriteLock.requireActiveUser(command.userId());

    if (command.category() != null
        && !categoryTodoQueryService.existsUserCategory(command.userId(), command.category())) {
      LOG.debug("To-do 수정 거부. 사용자 소유 카테고리가 존재하지 않음");
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }

    todoCommandService.updateTodo(command);
  }

  /**
   * 인증된 사용자의 To-do를 삭제한다.
   *
   * @param userId 인증된 사용자 ID
   * @param todoId 삭제할 To-do ID
   * @throws BusinessException 인증 정보가 없거나, todoId가 유효하지 않거나, 대상이 존재하지 않거나, 삭제 권한이 없거나, 동시 삭제 충돌이 발생한
   *     경우
   */
  @Transactional
  public void deleteTodo(String userId, Long todoId) {
    if (userId == null || userId.isBlank()) {
      LOG.debug("To-do 삭제 거부. 인증 사용자 ID 없음");
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }

    TodoCommandService.validateDeleteTodoId(todoId);
    activeUserWriteLock.requireActiveUser(userId);
    todoCommandService.deleteTodo(userId, todoId);
  }

  /**
   * 인증된 사용자의 To-do 완료 상태를 변경한다.
   *
   * @param command To-do 완료 상태 변경 입력 값
   * @throws BusinessException 인증 정보가 없거나, 입력값이 유효하지 않거나, 대상이 존재하지 않거나, 완료 상태 변경 권한이 없거나, 상태 충돌이 발생한
   *     경우
   */
  @Transactional
  public void updateTodoCompletion(UpdateTodoCompletionCommand command) {
    if (command == null || command.userId() == null || command.userId().isBlank()) {
      LOG.debug("To-do 완료 상태 변경 거부. 인증 사용자 ID 없음");
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }

    TodoCommandService.validateUpdateCompletionCommand(command);
    activeUserWriteLock.requireActiveUser(command.userId());
    todoCommandService.updateTodoCompletion(command);
  }

  /**
   * 인증된 사용자의 To-do 상세 정보를 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param todoId 조회할 To-do ID
   * @return To-do 상세 조회 결과
   * @throws BusinessException 인증 정보가 없거나, todoId가 유효하지 않거나, 대상이 존재하지 않거나, 조회 권한이 없는 경우
   */
  @Transactional(readOnly = true)
  public TodoDetailResult getTodoDetail(String userId, Long todoId) {
    if (userId == null || userId.isBlank()) {
      LOG.debug("To-do 상세 조회 거부. 인증 사용자 ID 없음");
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }

    return todoQueryService.getTodoDetail(userId, todoId);
  }

  /**
   * 인증된 사용자의 To-do 목록을 조회한다.
   *
   * @param query To-do 목록 조회 조건
   * @return To-do 목록 페이지 조회 결과
   * @throws BusinessException 인증 정보가 없거나 조회 조건이 유효하지 않은 경우
   */
  @Transactional(readOnly = true)
  public TodoListResult getTodoList(TodoListQuery query) {
    if (query == null || query.userId() == null || query.userId().isBlank()) {
      LOG.debug("To-do 목록 조회 거부. 인증 사용자 ID 없음");
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }

    return todoQueryService.getTodoList(query);
  }

  /**
   * 인증된 사용자의 캘린더 To-do 목록을 조회한다.
   *
   * @param query 캘린더 조회 조건
   * @return 기간 내 캘린더 To-do 목록
   * @throws BusinessException 인증 정보가 없거나 조회 조건이 유효하지 않은 경우
   */
  @Transactional(readOnly = true)
  public List<TodoCalendarItemResult> getCalendarTodos(TodoCalendarQuery query) {
    if (query == null || query.userId() == null || query.userId().isBlank()) {
      LOG.debug("캘린더 조회 거부. 인증 사용자 ID 없음");
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }

    return todoQueryService.getCalendarTodos(query);
  }
}
