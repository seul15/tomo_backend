package com.tomo.todo.service;

import com.tomo.category.service.CategoryTodoSyncPort;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.todo.entity.Todo;
import com.tomo.todo.entity.TodoPriority;
import com.tomo.todo.exception.TodoErrorCode;
import com.tomo.todo.repository.TodoRepository;
import com.tomo.todo.service.command.CreateTodoCommand;
import com.tomo.todo.service.command.UpdateTodoCommand;
import com.tomo.todo.service.command.UpdateTodoCompletionCommand;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** To-do 생성·수정·삭제·완료 상태 변경을 수행한다. */
@Service
public class TodoCommandService implements CategoryTodoSyncPort, TodoWithdrawalService {
  private static final Logger LOG = LoggerFactory.getLogger(TodoCommandService.class);

  /** To-do 제목 최대 길이. */
  public static final int MAX_TITLE_LENGTH = 200;

  /** 공부 카테고리 이름 최대 길이. */
  public static final int MAX_CATEGORY_NAME_LENGTH = 100;

  /** 삭제된 카테고리를 대체하는 빈 문자열. */
  public static final String EMPTY_CATEGORY_NAME = "";

  private final TodoRepository todoRepository;
  private final TodoAccessService todoAccessService;
  private final Clock clock;

  /**
   * To-do 저장소와 접근 검증 서비스를 주입받는다.
   *
   * @param todoRepository To-do 저장소
   * @param todoAccessService To-do 소유권 및 존재 검증 서비스
   * @param clock UTC 기준 시계
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public TodoCommandService(
      TodoRepository todoRepository, TodoAccessService todoAccessService, Clock clock) {
    this.todoRepository = todoRepository;
    this.todoAccessService = todoAccessService;
    this.clock = clock;
  }

  /**
   * 회원 탈퇴에 포함되는 일괄 물리 삭제. 기존 일반 삭제 API와 구분한다.
   *
   * @param userId 탈퇴 사용자 ID
   */
  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void deleteAllByUserId(String userId) {
    todoRepository.deleteAllByUserId(userId);
  }

  /**
   * 사용자 소유의 To-do를 생성한다.
   *
   * @param command To-do 생성 입력 값
   * @throws BusinessException 입력값이 유효하지 않은 경우
   */
  @Transactional
  public void createTodo(CreateTodoCommand command) {
    validateCreateCommand(command);

    LocalDateTime createdAt = now();
    LocalDateTime utcReminderAt = toUtcLocalDateTime(command.reminderAt());

    Todo todo =
        new Todo(
            command.userId(),
            command.title(),
            command.category(),
            command.priority(),
            command.dueDate(),
            command.estimatedMinutes(),
            utcReminderAt,
            activationTime(utcReminderAt, createdAt),
            createdAt);

    todoRepository.saveAndFlush(todo);
  }

  /**
   * 사용자 소유의 삭제되지 않은 To-do를 수정한다.
   *
   * @param command To-do 수정 입력 값
   * @throws BusinessException 입력값이 유효하지 않거나, To-do가 존재하지 않거나, 수정 권한이 없거나, 동시 수정 충돌이 발생한 경우
   */
  @Transactional
  public void updateTodo(UpdateTodoCommand command) {
    validateUpdateCommand(command);

    Todo existing = todoAccessService.getOwnedTodoForUpdate(command.userId(), command.todoId());

    String nextTitle =
        command.providedFields().contains(UpdateTodoCommand.Field.TITLE)
            ? command.title()
            : existing.getTitle();
    String nextCategory =
        command.providedFields().contains(UpdateTodoCommand.Field.CATEGORY)
            ? command.category()
            : existing.getCategoryName();
    TodoPriority nextPriority =
        command.providedFields().contains(UpdateTodoCommand.Field.PRIORITY)
            ? command.priority()
            : existing.getPriority();
    LocalDate nextDueDate =
        command.providedFields().contains(UpdateTodoCommand.Field.DUE_DATE)
            ? command.dueDate()
            : existing.getDueDate();
    int nextEstimatedMinutes =
        command.providedFields().contains(UpdateTodoCommand.Field.ESTIMATED_MINUTES)
            ? command.estimatedMinutes()
            : existing.getEstimatedMinutes();
    LocalDateTime nextReminderAt =
        command.providedFields().contains(UpdateTodoCommand.Field.REMINDER_AT)
            ? toUtcLocalDateTime(command.reminderAt())
            : existing.getReminderAt();
    LocalDateTime nextUpdatedAt = nextUpdatedAt(existing.getUpdatedAt());

    // 일반 정보 수정 또는 동일 시각 재입력은 기존 예약 활성화 상태를 유지한다.
    LocalDateTime nextReminderActivatedAt =
        Objects.equals(existing.getReminderAt(), nextReminderAt)
            ? existing.getReminderActivatedAt()
            : existing.getCompletedAt() == null ? activationTime(nextReminderAt, now()) : null;

    int updatedCount;
    try {
      updatedCount =
          todoRepository.updateTodo(
              command.todoId(),
              command.userId(),
              existing.getUpdatedAt(),
              nextTitle,
              nextCategory,
              nextPriority,
              nextDueDate,
              nextEstimatedMinutes,
              nextReminderAt,
              nextReminderActivatedAt,
              nextUpdatedAt);
    } catch (DataIntegrityViolationException exception) {
      LOG.debug("To-do 수정 동시 요청 제약 조건 충돌 발생");
      throw new BusinessException(TodoErrorCode.TODO_UPDATE_CONFLICT);
    }

    if (updatedCount != 1) {
      LOG.debug("To-do 수정 동시 요청 상태 충돌 발생");
      throw new BusinessException(TodoErrorCode.TODO_UPDATE_CONFLICT);
    }
  }

  /**
   * 사용자 소유의 삭제되지 않은 To-do를 소프트 삭제(`deleted_at` 기록)한다.
   *
   * <p>기존 집중 세션과 순공시간 기록 및 과거 집중 기록 확인에 필요한 To-do 제목 등 최소 정보를 보존하기 위해 물리 삭제 대신 `deleted_at`을 기록한다.
   *
   * @param userId 인증된 사용자 ID
   * @param todoId 삭제할 To-do ID
   * @throws BusinessException todoId가 유효하지 않거나, To-do가 존재하지 않거나, 삭제 권한이 없거나, 동시 삭제 충돌이 발생한 경우
   */
  @Transactional
  public void deleteTodo(String userId, Long todoId) {
    validateDeleteTodoId(todoId);

    Todo existing = todoAccessService.getOwnedTodoForDelete(userId, todoId);
    LocalDateTime deletedAt = nextUpdatedAt(existing.getUpdatedAt());

    int deletedCount =
        todoRepository.softDeleteTodo(
            todoId, userId, existing.getUpdatedAt(), deletedAt, deletedAt);
    if (deletedCount != 1) {
      LOG.debug("To-do 삭제 동시 요청 충돌 발생");
      throw new BusinessException(TodoErrorCode.TODO_DELETE_CONFLICT);
    }
  }

  /**
   * 사용자 소유의 삭제되지 않은 To-do의 완료 여부(`completed_at`)를 변경한다.
   *
   * @param command To-do 완료 상태 변경 입력 값
   * @throws BusinessException 입력값이 유효하지 않거나, To-do가 존재하지 않거나, 완료 상태 변경 권한이 없거나, 이미 동일한 완료 상태이거나, 동시
   *     요청 상태 충돌이 발생한 경우
   */
  @Transactional
  public void updateTodoCompletion(UpdateTodoCompletionCommand command) {
    validateUpdateCompletionCommand(command);

    Todo existing = todoAccessService.getOwnedTodoForCompletion(command.userId(), command.todoId());
    boolean currentlyCompleted = existing.getCompletedAt() != null;
    if (currentlyCompleted == command.isCompleted().booleanValue()) {
      LOG.debug("To-do 완료 상태 변경 거부. 현재 상태와 동일한 완료 상태 요청");
      throw new BusinessException(TodoErrorCode.TODO_STATE_CONFLICT);
    }

    LocalDateTime nextUpdatedAt = nextUpdatedAt(existing.getUpdatedAt());
    LocalDateTime nextCompletedAt = command.isCompleted().booleanValue() ? nextUpdatedAt : null;
    // 완료 취소 후 과거 예약은 소급 발송하지 않는다.
    LocalDateTime nextReminderActivatedAt =
        nextCompletedAt == null ? activationTime(existing.getReminderAt(), now()) : null;

    int updatedCount =
        todoRepository.updateTodoCompletion(
            command.todoId(),
            command.userId(),
            existing.getUpdatedAt(),
            nextCompletedAt,
            nextReminderActivatedAt,
            nextUpdatedAt);
    if (updatedCount != 1) {
      LOG.debug("To-do 완료 상태 변경 동시 요청 상태 충돌 발생");
      throw new BusinessException(TodoErrorCode.TODO_STATE_CONFLICT);
    }
  }

  /**
   * 사용자의 기존 카테고리 이름이 기록된 삭제되지 않은 To-do들의 카테고리 이름을 새 이름으로 일괄 갱신한다.
   *
   * @param userId 사용자 식별자
   * @param previousCategoryName 변경 전 카테고리 이름
   * @param newCategoryName 변경할 카테고리 이름
   */
  @Override
  @Transactional
  public void syncUpdatedCategoryName(
      String userId, String previousCategoryName, String newCategoryName) {
    LocalDateTime updatedAt = now();
    todoRepository.updateCategoryNameByUserIdAndCategoryName(
        userId, previousCategoryName, newCategoryName, updatedAt);
  }

  /**
   * 사용자의 삭제된 카테고리 이름이 기록된 삭제되지 않은 To-do들의 카테고리 이름을 빈 문자열로 초기화한다.
   *
   * @param userId 사용자 식별자
   * @param deletedCategoryName 삭제된 카테고리 이름
   */
  @Override
  @Transactional
  public void clearDeletedCategoryName(String userId, String deletedCategoryName) {
    LocalDateTime updatedAt = now();
    todoRepository.updateCategoryNameByUserIdAndCategoryName(
        userId, deletedCategoryName, EMPTY_CATEGORY_NAME, updatedAt);
  }

  /**
   * To-do 생성 요청 값이 유효성 검증 조건을 충족하는지 확인한다.
   *
   * @param command 검증할 To-do 생성 Command
   * @throws BusinessException 필수 필드가 누락되었거나 형식·도메인 조건을 위반한 경우
   */
  public static void validateCreateCommand(CreateTodoCommand command) {
    if (command == null
        || !isValidText(command.title(), MAX_TITLE_LENGTH)
        || !isValidText(command.category(), MAX_CATEGORY_NAME_LENGTH)
        || command.priority() == null
        || command.dueDate() == null
        || command.estimatedMinutes() == null
        || command.estimatedMinutes() <= 0) {
      LOG.debug("To-do 생성 요청 유효성 검증 실패");
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  /**
   * To-do 수정 요청 값이 유효성 검증 조건을 충족하는지 확인한다.
   *
   * @param command 검증할 To-do 수정 Command
   * @throws BusinessException todoId가 유효하지 않거나, 변경할 필드가 하나도 없거나, 전달된 필드가 형식·도메인 조건을 위반한 경우
   */
  public static void validateUpdateCommand(UpdateTodoCommand command) {
    if (command == null
        || command.todoId() == null
        || command.todoId() <= 0
        || !hasAnyUpdatableField(command)
        || (command.providedFields().contains(UpdateTodoCommand.Field.TITLE)
            && !isValidText(command.title(), MAX_TITLE_LENGTH))
        || (command.providedFields().contains(UpdateTodoCommand.Field.CATEGORY)
            && !isValidText(command.category(), MAX_CATEGORY_NAME_LENGTH))
        || (command.providedFields().contains(UpdateTodoCommand.Field.PRIORITY)
            && command.priority() == null)
        || (command.providedFields().contains(UpdateTodoCommand.Field.DUE_DATE)
            && command.dueDate() == null)
        || (command.providedFields().contains(UpdateTodoCommand.Field.ESTIMATED_MINUTES)
            && (command.estimatedMinutes() == null || command.estimatedMinutes() <= 0))) {
      LOG.debug("To-do 수정 요청 유효성 검증 실패");
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  /**
   * To-do 삭제 요청의 ID가 유효성 검증 조건을 충족하는지 확인한다.
   *
   * @param todoId 검증할 To-do ID
   * @throws BusinessException todoId가 유효하지 않은 경우
   */
  public static void validateDeleteTodoId(Long todoId) {
    if (todoId == null || todoId <= 0) {
      LOG.debug("To-do 삭제 ID 유효성 검증 실패");
      throw new BusinessException(TodoErrorCode.INVALID_TODO_ID);
    }
  }

  /**
   * To-do 완료 상태 변경 요청 값이 유효성 검증 조건을 충족하는지 확인한다.
   *
   * @param command 검증할 To-do 완료 상태 변경 Command
   * @throws BusinessException todoId가 유효하지 않거나 isCompleted가 null인 경우
   */
  public static void validateUpdateCompletionCommand(UpdateTodoCompletionCommand command) {
    if (command == null
        || command.todoId() == null
        || command.todoId() <= 0
        || command.isCompleted() == null) {
      LOG.debug("To-do 완료 상태 변경 요청 유효성 검증 실패");
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  private static boolean hasAnyUpdatableField(UpdateTodoCommand command) {
    return !command.providedFields().isEmpty();
  }

  private static LocalDateTime toUtcLocalDateTime(OffsetDateTime dateTime) {
    return dateTime == null
        ? null
        : dateTime
            .withOffsetSameInstant(ZoneOffset.UTC)
            .toLocalDateTime()
            .truncatedTo(ChronoUnit.MICROS);
  }

  /**
   * DB의 마이크로초 정밀도와 일치하도록 현재 시각을 절삭한다.
   *
   * @return 마이크로초 단위의 UTC 기준 시각
   */
  private LocalDateTime now() {
    return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
  }

  /**
   * 미래에 설정한 예약에만 활성화 시각을 기록하여 과거 예약의 소급 생성을 막는다.
   *
   * @param reminderAt UTC 예약 시각. 예약 미설정 시 null
   * @param now UTC 변경 기준 시각
   * @return 미래 예약이면 현재 시각, 그 외에는 null
   */
  private static LocalDateTime activationTime(LocalDateTime reminderAt, LocalDateTime now) {
    return reminderAt != null && reminderAt.isAfter(now) ? now : null;
  }

  /**
   * 낙관적 갱신에 사용할 변경 시각이 이전 값보다 증가하도록 보장한다.
   *
   * @param previousUpdatedAt 이전 변경 시각
   * @return 이전 값보다 증가한 마이크로초 단위 UTC 변경 시각
   */
  private LocalDateTime nextUpdatedAt(LocalDateTime previousUpdatedAt) {
    LocalDateTime now = now();
    if (previousUpdatedAt != null && !now.isAfter(previousUpdatedAt)) {
      return previousUpdatedAt.plusNanos(1000L);
    }
    return now;
  }

  private static boolean isValidText(String text, int maxLength) {
    if (text == null
        || text.isBlank()
        || !text.equals(text.strip())
        || text.codePointCount(0, text.length()) > maxLength) {
      return false;
    }

    int firstCodePoint = text.codePointAt(0);
    int lastCodePoint = text.codePointBefore(text.length());
    return !isWhitespaceOrSpaceSeparator(firstCodePoint)
        && !isWhitespaceOrSpaceSeparator(lastCodePoint)
        && text.codePoints().anyMatch(codePoint -> !isWhitespaceOrSpaceSeparator(codePoint));
  }

  private static boolean isWhitespaceOrSpaceSeparator(int codePoint) {
    return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint);
  }
}
