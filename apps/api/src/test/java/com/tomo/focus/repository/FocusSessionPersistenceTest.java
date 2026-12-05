package com.tomo.focus.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomo.common.exception.BusinessException;
import com.tomo.focus.entity.FocusInterval;
import com.tomo.focus.entity.FocusIntervalKind;
import com.tomo.focus.entity.FocusRound;
import com.tomo.focus.entity.FocusSession;
import com.tomo.focus.entity.FocusSessionOutbox;
import com.tomo.focus.entity.FocusSessionOutboxEventType;
import com.tomo.focus.entity.FocusSessionStatus;
import com.tomo.focus.exception.FocusErrorCode;
import com.tomo.focus.service.FocusCommandService;
import com.tomo.focus.service.FocusQueryService;
import com.tomo.focus.service.FocusSessionOutboxPublisher;
import com.tomo.focus.service.FocusStatusCommandService;
import com.tomo.focus.service.command.StartFocusSessionCommand;
import com.tomo.focus.service.model.ActiveFocusSessionResult;
import com.tomo.focus.service.model.FocusSessionDetailSummary;
import com.tomo.focus.service.model.FocusSessionPeriod;
import com.tomo.focus.service.model.FocusSessionSummaryItem;
import com.tomo.focus.service.model.FocusSessionSummaryPage;
import com.tomo.focus.service.query.FocusSessionListQuery;
import com.tomo.todo.entity.Todo;
import com.tomo.todo.entity.TodoPriority;
import com.tomo.todo.repository.TodoRepository;
import com.tomo.todo.service.TodoAccessService;
import com.tomo.todo.service.TodoQueryService;
import com.tomo.user.entity.User;
import com.tomo.user.repository.UserRepository;
import com.tomo.user.service.UserFocusSessionLockServiceImpl;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;

@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class FocusSessionPersistenceTest {
  @Autowired private EntityManager entityManager;
  @Autowired private UserRepository userRepository;
  @Autowired private FocusSessionRepository focusSessionRepository;
  @Autowired private FocusRoundRepository focusRoundRepository;
  @Autowired private FocusIntervalRepository focusIntervalRepository;
  @Autowired private FocusSessionOutboxRepository focusSessionOutboxRepository;
  @Autowired private TodoRepository todoRepository;

  @Test
  @DisplayName("문자열 기본 키로 집중 세션을 저장하고 활성 상태를 조회한다")
  void savesSessionWithStringIdAndFindsActiveState() {
    // given
    User user = new User(LocalDateTime.now(ZoneOffset.UTC));
    entityManager.persist(user);
    entityManager.flush();
    FocusSession session =
        new FocusSession(
            "session_01J9ABCDEF",
            user.getId(),
            null,
            4,
            1500,
            300,
            LocalDateTime.now(ZoneOffset.UTC));

    // when
    FocusSession saved = focusSessionRepository.saveAndFlush(session);

    // then
    assertThat(saved.getId()).isEqualTo("session_01J9ABCDEF");
    assertThat(
            focusSessionRepository.existsByUserIdAndStatusIn(
                user.getId(),
                List.of(
                    FocusSessionStatus.FOCUSING,
                    FocusSessionStatus.RESTING,
                    FocusSessionStatus.PAUSED,
                    FocusSessionStatus.AWAITING_EXTENSION)))
        .isTrue();
  }

  @Test
  @DisplayName("단순 활성 세션 조회는 updated_at을 유지하면서 last_seen_at·event_version과 Outbox를 갱신한다")
  void pollsActiveSessionPreservingUpdatedAt() {
    // given
    LocalDateTime startedAt = LocalDateTime.of(2026, 10, 13, 1, 0, 0);
    LocalDateTime pollTime = startedAt.plusSeconds(30);
    User user = persistActiveUser(startedAt);
    FocusCommandService startService = focusCommandService(startedAt);
    String sessionId =
        startService
            .startSession(new StartFocusSessionCommand(user.getId(), 25, 5, 4, null))
            .sessionId();
    entityManager.clear();

    FocusStatusCommandService statusService = focusStatusCommandService(pollTime);

    // when
    ActiveFocusSessionResult result = statusService.findActiveSession(user.getId());
    entityManager.flush();
    entityManager.clear();

    // then
    FocusSession reloaded = focusSessionRepository.findById(sessionId).orElseThrow();
    List<FocusSessionOutbox> outboxes = focusSessionOutboxRepository.findAll();
    assertThat(result.session()).isNotNull();
    assertThat(result.session().sessionId()).isEqualTo(sessionId);
    assertThat(result.session().status()).isEqualTo(FocusSessionStatus.FOCUSING);
    assertThat(result.session().currentCycle()).isEqualTo(1);
    assertThat(result.session().totalCycles()).isEqualTo(4);
    assertThat(result.session().remainingCycles()).isEqualTo(4);
    assertThat(result.session().phaseRemainingSeconds()).isEqualTo(1470);
    assertThat(result.session().phaseEndsAt())
        .isEqualTo(OffsetDateTime.of(startedAt.plusSeconds(1500), ZoneOffset.UTC));
    assertThat(result.serverTime()).isEqualTo(OffsetDateTime.of(pollTime, ZoneOffset.UTC));
    assertThat(reloaded.getUpdatedAt()).isEqualTo(startedAt);
    assertThat(reloaded.getLastSeenAt()).isEqualTo(pollTime);
    assertThat(reloaded.getEventVersion()).isEqualTo(2);
    assertThat(outboxes).hasSize(2);
    assertThat(outboxes.get(1).getEventType()).isEqualTo(FocusSessionOutboxEventType.SYNC_SESSION);
    assertThat(outboxes.get(1).getEventVersion()).isEqualTo(2);
  }

  @Test
  @DisplayName("여러 단계가 경과한 뒤 활성 세션 조회 시 예정 경계 시각 기준으로 회차와 구간을 순차 전환한다")
  void advancesMultipleElapsedPhasesOnActiveSessionQuery() {
    // given
    LocalDateTime startedAt = LocalDateTime.of(2026, 10, 13, 1, 0, 0);
    LocalDateTime pollTime = startedAt.plusSeconds(150);
    User user = persistActiveUser(startedAt);
    FocusCommandService startService = focusCommandService(startedAt);
    String sessionId =
        startService
            .startSession(new StartFocusSessionCommand(user.getId(), 1, 1, 2, null))
            .sessionId();
    entityManager.clear();

    FocusStatusCommandService statusService = focusStatusCommandService(pollTime);

    // when
    ActiveFocusSessionResult result = statusService.findActiveSession(user.getId());
    entityManager.flush();
    entityManager.clear();

    // then
    List<FocusRound> rounds = focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc(sessionId);
    List<FocusInterval> intervals =
        focusIntervalRepository.findAllByRoundIdInOrderByStartedAtAsc(
            rounds.stream().map(FocusRound::getId).toList());
    assertThat(result.session()).isNotNull();
    assertThat(result.session().status()).isEqualTo(FocusSessionStatus.FOCUSING);
    assertThat(result.session().currentCycle()).isEqualTo(2);
    assertThat(result.session().totalCycles()).isEqualTo(2);
    assertThat(result.session().remainingCycles()).isEqualTo(1);
    assertThat(result.session().phaseRemainingSeconds()).isEqualTo(30);
    assertThat(result.session().phaseEndsAt())
        .isEqualTo(OffsetDateTime.of(startedAt.plusSeconds(180), ZoneOffset.UTC));
    assertThat(rounds).hasSize(2);
    assertThat(rounds.get(0).getFocusCompletedAt()).isEqualTo(startedAt.plusSeconds(60));
    assertThat(rounds.get(0).getEndedAt()).isEqualTo(startedAt.plusSeconds(120));
    assertThat(rounds.get(1).getStartedAt()).isEqualTo(startedAt.plusSeconds(120));
    assertThat(intervals).hasSize(3);
    assertThat(intervals.get(0).getKind()).isEqualTo(FocusIntervalKind.FOCUS);
    assertThat(intervals.get(0).getEndedAt()).isEqualTo(startedAt.plusSeconds(60));
    assertThat(intervals.get(1).getKind()).isEqualTo(FocusIntervalKind.BREAK);
    assertThat(intervals.get(1).getStartedAt()).isEqualTo(startedAt.plusSeconds(60));
    assertThat(intervals.get(1).getEndedAt()).isEqualTo(startedAt.plusSeconds(120));
    assertThat(intervals.get(2).getKind()).isEqualTo(FocusIntervalKind.FOCUS);
    assertThat(intervals.get(2).getStartedAt()).isEqualTo(startedAt.plusSeconds(120));
    assertThat(intervals.get(2).getEndedAt()).isNull();
  }

  @Test
  @DisplayName("복구 기한이 지난 활성 세션 조회는 마지막 정상 확인 시각까지 정산하고 DELETE Outbox를 기록한 뒤 null을 반환한다")
  void settlesExpiredSessionAndReturnsNullOnPersistenceActiveQuery() {
    // given
    LocalDateTime startedAt = LocalDateTime.of(2026, 10, 13, 1, 0, 0);
    LocalDateTime expiredAt = startedAt.plusSeconds(300);
    User user = persistActiveUser(startedAt);
    FocusCommandService startService = focusCommandService(startedAt);
    String sessionId =
        startService
            .startSession(new StartFocusSessionCommand(user.getId(), 25, 5, 2, null))
            .sessionId();
    entityManager.clear();

    FocusStatusCommandService statusService = focusStatusCommandService(expiredAt);

    // when
    ActiveFocusSessionResult result = statusService.findActiveSession(user.getId());
    entityManager.flush();
    entityManager.clear();

    // then
    FocusSession settled = focusSessionRepository.findById(sessionId).orElseThrow();
    List<FocusSessionOutbox> outboxes = focusSessionOutboxRepository.findAll();
    assertThat(result.session()).isNull();
    assertThat(result.serverTime()).isNull();
    assertThat(settled.getStatus()).isEqualTo(FocusSessionStatus.STOPPED);
    assertThat(settled.getLastSeenAt()).isEqualTo(startedAt);
    assertThat(settled.getEventVersion()).isEqualTo(2);
    assertThat(outboxes).hasSize(2);
    assertThat(outboxes.get(1).getEventType())
        .isEqualTo(FocusSessionOutboxEventType.DELETE_SESSION);
    assertThat(outboxes.get(1).getEventVersion()).isEqualTo(2);
  }

  @Test
  @DisplayName("종료되지 않은 세션의 To-do를 갱신한다")
  void updatesTodoForNonTerminalSession() {
    // given
    User user = new User(LocalDateTime.now(ZoneOffset.UTC));
    entityManager.persist(user);
    Todo todo =
        new Todo(
            user.getId(),
            "집중할 일",
            "학습",
            TodoPriority.MEDIUM,
            LocalDate.now(),
            30,
            null,
            null,
            LocalDateTime.now(ZoneOffset.UTC));
    entityManager.persist(todo);
    FocusSession session =
        new FocusSession(
            "session_todo_link",
            user.getId(),
            null,
            4,
            1500,
            300,
            LocalDateTime.now(ZoneOffset.UTC));
    entityManager.persist(session);
    entityManager.flush();

    // when
    int updatedCount =
        focusSessionRepository.updateTodoId(
            session.getId(),
            user.getId(),
            todo.getId(),
            LocalDateTime.now(ZoneOffset.UTC),
            List.of(FocusSessionStatus.COMPLETED, FocusSessionStatus.STOPPED));

    // then
    assertThat(updatedCount).isEqualTo(1);
    assertThat(focusSessionRepository.findById(session.getId()).orElseThrow().getTodoId())
        .isEqualTo(todo.getId());
  }

  @Test
  @DisplayName("종료 세션의 To-do 갱신은 적용하지 않는다")
  void doesNotUpdateTodoForTerminalSession() {
    // given
    User user = new User(LocalDateTime.now(ZoneOffset.UTC));
    entityManager.persist(user);
    Todo todo =
        new Todo(
            user.getId(),
            "집중할 일",
            "학습",
            TodoPriority.MEDIUM,
            LocalDate.now(),
            30,
            null,
            null,
            LocalDateTime.now(ZoneOffset.UTC));
    entityManager.persist(todo);
    FocusSession session =
        new FocusSession(
            "session_terminal_link",
            user.getId(),
            null,
            4,
            1500,
            300,
            LocalDateTime.now(ZoneOffset.UTC));
    entityManager.persist(session);
    entityManager.flush();
    entityManager
        .createNativeQuery(
            "UPDATE focus_sessions SET status = 'STOPPED' WHERE session_id = :sessionId")
        .setParameter("sessionId", session.getId())
        .executeUpdate();

    // when
    int updatedCount =
        focusSessionRepository.updateTodoId(
            session.getId(),
            user.getId(),
            todo.getId(),
            LocalDateTime.now(ZoneOffset.UTC),
            List.of(FocusSessionStatus.COMPLETED, FocusSessionStatus.STOPPED));

    // then
    assertThat(updatedCount).isZero();
    assertThat(focusSessionRepository.findById(session.getId()).orElseThrow().getTodoId()).isNull();
  }

  @Test
  @DisplayName("세션을 시작하면 첫 회차와 FOCUS 구간을 함께 저장한다")
  void startsSessionWithInitialRoundAndFocusInterval() {
    // given
    User user = new User(LocalDateTime.now(ZoneOffset.UTC));
    entityManager.persist(user);
    entityManager.flush();
    Clock clock = Clock.fixed(Instant.parse("2026-10-06T01:00:00Z"), ZoneOffset.UTC);
    FocusCommandService focusCommandService =
        new FocusCommandService(
            focusSessionRepository,
            focusRoundRepository,
            focusIntervalRepository,
            new FocusSessionOutboxPublisher(focusSessionOutboxRepository, new ObjectMapper()),
            clock);

    // when
    String sessionId =
        focusCommandService
            .startSession(new StartFocusSessionCommand(user.getId(), 25, 5, 3, null))
            .sessionId();

    // then
    FocusSession session = focusSessionRepository.findById(sessionId).orElseThrow();
    FocusRound firstRound = focusRoundRepository.findAll().get(0);
    FocusInterval firstInterval = focusIntervalRepository.findAll().get(0);
    assertThat(firstRound.getSessionId()).isEqualTo(sessionId);
    assertThat(firstRound.getRoundNo()).isEqualTo(1);
    assertThat(firstRound.getPlannedFocusSeconds()).isEqualTo(1500);
    assertThat(firstRound.getPlannedBreakSeconds()).isEqualTo(300);
    assertThat(firstRound.getStartedAt()).isEqualTo(session.getStartedAt());
    assertThat(firstInterval.getRoundId()).isEqualTo(firstRound.getId());
    assertThat(firstInterval.getKind()).isEqualTo(FocusIntervalKind.FOCUS);
    assertThat(firstInterval.getStartedAt()).isEqualTo(firstRound.getStartedAt());
    assertThat(firstInterval.getEndedAt()).isNull();
    assertThat(focusSessionOutboxRepository.findAll()).hasSize(1);
    assertThat(focusSessionOutboxRepository.findAll().get(0).getEventVersion()).isEqualTo(1);
  }

  @Test
  @DisplayName("완료된 마지막 회차의 집중시간을 연장하고 회차 종료 시각을 초기화한다")
  void extendsCompletedRoundFocusTime() {
    // given
    LocalDateTime startedAt = LocalDateTime.of(2026, 10, 6, 1, 0);
    User user = new User(startedAt);
    entityManager.persist(user);
    FocusSession session =
        new FocusSession("session_extension_query", user.getId(), null, 1, 1500, 300, startedAt);
    entityManager.persist(session);
    FocusRound round = new FocusRound(session.getId(), 1, 1500, 300, startedAt);
    entityManager.persist(round);
    entityManager.flush();
    entityManager
        .createNativeQuery(
            "UPDATE focus_rounds SET focus_completed_at = :completedAt, ended_at = :endedAt "
                + "WHERE round_id = :roundId")
        .setParameter("completedAt", startedAt)
        .setParameter("endedAt", startedAt)
        .setParameter("roundId", round.getId())
        .executeUpdate();

    // when
    int updatedCount = focusRoundRepository.extendCompletedFocus(round.getId(), 1500, 1800);
    entityManager.clear();

    // then
    FocusRound extendedRound = focusRoundRepository.findById(round.getId()).orElseThrow();
    assertThat(updatedCount).isEqualTo(1);
    assertThat(extendedRound.getPlannedFocusSeconds()).isEqualTo(1800);
    assertThat(extendedRound.getFocusCompletedAt()).isEqualTo(startedAt);
    assertThat(extendedRound.getEndedAt()).isNull();
  }

  @Test
  @DisplayName("집중 세션 목록 조회는 KST 기간·종료 상태·최신순 페이지네이션·회고·연장 집중시간·삭제된 To-do 제목을 정확히 조회한다")
  void queriesTerminalSessionListWithReflectionsAndSoftDeletedTodoTitle() {
    // given
    LocalDateTime baseUtc = LocalDateTime.of(2026, 10, 13, 0, 0, 0);
    User owner = persistActiveUser(baseUtc);
    User otherUser = persistActiveUser(baseUtc);

    Todo activeTodo =
        new Todo(
            owner.getId(),
            "API 명세서 작성",
            "개발",
            TodoPriority.HIGH,
            LocalDate.of(2026, 10, 13),
            60,
            null,
            null,
            baseUtc);
    Todo deletedTodo =
        new Todo(
            owner.getId(),
            "삭제된 학습 할 일",
            "개발",
            TodoPriority.MEDIUM,
            LocalDate.of(2026, 10, 13),
            30,
            null,
            null,
            baseUtc);
    entityManager.persist(activeTodo);
    entityManager.persist(deletedTodo);
    entityManager.flush();
    entityManager
        .createNativeQuery("UPDATE todos SET deleted_at = :deletedAt WHERE todo_id = :todoId")
        .setParameter("deletedAt", baseUtc.plusHours(5))
        .setParameter("todoId", deletedTodo.getId())
        .executeUpdate();

    LocalDateTime newestStart = LocalDateTime.of(2026, 10, 13, 14, 30, 0);
    LocalDateTime olderStart = LocalDateTime.of(2026, 10, 12, 15, 0, 0);
    LocalDateTime outOfDayStart = LocalDateTime.of(2026, 10, 12, 14, 59, 59);

    FocusSession newestSession =
        persistTerminalSession(
            "session_list_newest",
            owner.getId(),
            activeTodo.getId(),
            FocusSessionStatus.COMPLETED,
            2,
            1500,
            300,
            newestStart,
            newestStart.plusMinutes(70));
    FocusRound newestRound1 =
        persistRound(newestSession.getId(), 1, 1500, 300, newestStart, newestStart.plusMinutes(30));
    FocusRound newestRound2 =
        persistRound(
            newestSession.getId(),
            2,
            2100,
            300,
            newestStart.plusMinutes(30),
            newestStart.plusMinutes(66));
    persistInterval(
        newestRound1.getId(), FocusIntervalKind.FOCUS, newestStart, newestStart.plusMinutes(25));
    persistInterval(
        newestRound1.getId(),
        FocusIntervalKind.BREAK,
        newestStart.plusMinutes(25),
        newestStart.plusMinutes(30));
    persistInterval(
        newestRound2.getId(),
        FocusIntervalKind.FOCUS,
        newestStart.plusMinutes(30),
        newestStart.plusMinutes(55));
    persistInterval(
        newestRound2.getId(),
        FocusIntervalKind.PAUSE,
        newestStart.plusMinutes(55),
        newestStart.plusMinutes(56));
    persistInterval(
        newestRound2.getId(),
        FocusIntervalKind.FOCUS,
        newestStart.plusMinutes(56),
        newestStart.plusMinutes(66).plusSeconds(45));
    persistReflection(newestSession.getId(), "집중이 잘 되었음", newestStart.plusMinutes(70));

    FocusSession olderSession =
        persistTerminalSession(
            "session_list_older",
            owner.getId(),
            deletedTodo.getId(),
            FocusSessionStatus.STOPPED,
            4,
            1500,
            300,
            olderStart,
            olderStart.plusMinutes(15));
    FocusRound olderRound =
        persistRound(olderSession.getId(), 1, 1500, 300, olderStart, olderStart.plusMinutes(12));
    persistInterval(
        olderRound.getId(),
        FocusIntervalKind.FOCUS,
        olderStart,
        olderStart.plusMinutes(12).plusSeconds(30));

    persistTerminalSession(
        "session_list_outside",
        owner.getId(),
        null,
        FocusSessionStatus.COMPLETED,
        1,
        1500,
        300,
        outOfDayStart,
        outOfDayStart.plusMinutes(25));
    persistTerminalSession(
        "session_list_other_user",
        otherUser.getId(),
        null,
        FocusSessionStatus.COMPLETED,
        1,
        1500,
        300,
        newestStart,
        newestStart.plusMinutes(25));
    entityManager.persist(
        new FocusSession(
            "session_list_active", owner.getId(), null, 1, 1500, 300, newestStart.plusMinutes(1)));
    entityManager.flush();
    entityManager.clear();

    FocusQueryService focusQueryService =
        new FocusQueryService(
            focusSessionRepository,
            focusRoundRepository,
            focusIntervalRepository,
            Clock.fixed(Instant.parse("2026-10-13T15:00:00Z"), ZoneOffset.UTC));
    TodoQueryService todoQueryService =
        new TodoQueryService(todoRepository, new TodoAccessService(todoRepository));

    // when
    FocusSessionSummaryPage page0 =
        focusQueryService.getSessionList(
            new FocusSessionListQuery(
                owner.getId(), FocusSessionPeriod.DAY, LocalDate.of(2026, 10, 13), 0, 1));
    FocusSessionSummaryPage page1 =
        focusQueryService.getSessionList(
            new FocusSessionListQuery(
                owner.getId(), FocusSessionPeriod.DAY, LocalDate.of(2026, 10, 13), 1, 1));
    Map<Long, String> todoTitles =
        todoQueryService.findTodoTitlesByIds(
            owner.getId(), List.of(activeTodo.getId(), deletedTodo.getId()));

    // then
    assertThat(page0.totalElements()).isEqualTo(2);
    assertThat(page0.items()).hasSize(1);
    FocusSessionSummaryItem first = page0.items().get(0);
    assertThat(first.sessionId()).isEqualTo("session_list_newest");
    assertThat(first.status()).isEqualTo(FocusSessionStatus.COMPLETED);
    assertThat(first.focusMinutes()).isEqualTo(25);
    assertThat(first.breakMinutes()).isEqualTo(5);
    assertThat(first.repeatCount()).isEqualTo(2);
    assertThat(first.totalFocusMinutes()).isEqualTo(60);
    assertThat(first.todoId()).isEqualTo(activeTodo.getId());
    assertThat(first.recordId()).isNotNull().isPositive();
    assertThat(first.reflection()).isEqualTo("집중이 잘 되었음");
    assertThat(first.startedAt()).isEqualTo(OffsetDateTime.of(newestStart, ZoneOffset.UTC));
    assertThat(first.endedAt())
        .isEqualTo(OffsetDateTime.of(newestStart.plusMinutes(70), ZoneOffset.UTC));

    assertThat(page1.totalElements()).isEqualTo(2);
    assertThat(page1.items()).hasSize(1);
    FocusSessionSummaryItem second = page1.items().get(0);
    assertThat(second.sessionId()).isEqualTo("session_list_older");
    assertThat(second.status()).isEqualTo(FocusSessionStatus.STOPPED);
    assertThat(second.totalFocusMinutes()).isEqualTo(12);
    assertThat(second.todoId()).isEqualTo(deletedTodo.getId());
    assertThat(second.recordId()).isNull();
    assertThat(second.reflection()).isNull();
    assertThat(second.startedAt()).isEqualTo(OffsetDateTime.of(olderStart, ZoneOffset.UTC));
    assertThat(second.endedAt())
        .isEqualTo(OffsetDateTime.of(olderStart.plusMinutes(15), ZoneOffset.UTC));

    assertThat(todoTitles)
        .containsEntry(activeTodo.getId(), "API 명세서 작성")
        .containsEntry(deletedTodo.getId(), "삭제된 학습 할 일");
  }

  @Test
  @DisplayName("집중 세션 상세 조회는 완료 회차 수와 집중·일시정지·휴식 합계를 계산하고 미종료 세션은 거부한다")
  void queriesSessionDetailAndRejectsNonTerminalSession() {
    // given
    LocalDateTime startedAt = LocalDateTime.of(2026, 10, 6, 1, 0, 0);
    User owner = persistActiveUser(startedAt);
    Todo todo =
        new Todo(
            owner.getId(),
            "API 명세서 작성",
            "개발",
            TodoPriority.HIGH,
            LocalDate.of(2026, 10, 6),
            60,
            null,
            null,
            startedAt);
    entityManager.persist(todo);
    entityManager.flush();

    LocalDateTime stoppedAt = startedAt.plusMinutes(45);
    FocusSession stoppedSession =
        persistTerminalSession(
            "session_detail_stopped",
            owner.getId(),
            todo.getId(),
            FocusSessionStatus.STOPPED,
            4,
            1500,
            300,
            startedAt,
            stoppedAt);
    FocusRound completedRound =
        persistRoundWithFocusCompletion(
            stoppedSession.getId(),
            1,
            1500,
            300,
            startedAt,
            startedAt.plusMinutes(25),
            startedAt.plusMinutes(30));
    FocusRound incompleteRound =
        persistRoundWithFocusCompletion(
            stoppedSession.getId(), 2, 1500, 300, startedAt.plusMinutes(30), null, stoppedAt);
    persistInterval(
        completedRound.getId(), FocusIntervalKind.FOCUS, startedAt, startedAt.plusMinutes(25));
    persistInterval(
        completedRound.getId(),
        FocusIntervalKind.BREAK,
        startedAt.plusMinutes(25),
        startedAt.plusMinutes(30));
    persistInterval(
        incompleteRound.getId(),
        FocusIntervalKind.FOCUS,
        startedAt.plusMinutes(30),
        startedAt.plusMinutes(40));
    persistInterval(
        incompleteRound.getId(),
        FocusIntervalKind.PAUSE,
        startedAt.plusMinutes(40),
        startedAt.plusMinutes(45));

    entityManager.persist(
        new FocusSession(
            "session_detail_active", owner.getId(), null, 4, 1500, 300, startedAt.plusHours(1)));
    entityManager.flush();
    entityManager.clear();

    FocusQueryService focusQueryService =
        new FocusQueryService(
            focusSessionRepository,
            focusRoundRepository,
            focusIntervalRepository,
            Clock.fixed(Instant.parse("2026-10-06T03:00:00Z"), ZoneOffset.UTC));

    // when
    FocusSessionDetailSummary detail =
        focusQueryService.getSessionDetail(owner.getId(), "session_detail_stopped");
    Throwable activeThrown =
        catchThrowable(
            () -> focusQueryService.getSessionDetail(owner.getId(), "session_detail_active"));

    // then
    assertThat(detail.sessionId()).isEqualTo("session_detail_stopped");
    assertThat(detail.status()).isEqualTo(FocusSessionStatus.STOPPED);
    assertThat(detail.focusMinutes()).isEqualTo(25);
    assertThat(detail.breakMinutes()).isEqualTo(5);
    assertThat(detail.repeatCount()).isEqualTo(4);
    assertThat(detail.currentCount()).isEqualTo(1);
    assertThat(detail.totalFocusMinutes()).isEqualTo(35);
    assertThat(detail.totalPausedMinutes()).isEqualTo(5);
    assertThat(detail.totalBreakMinutes()).isEqualTo(5);
    assertThat(detail.todoId()).isEqualTo(todo.getId());
    assertThat(detail.startedAt()).isEqualTo(OffsetDateTime.of(startedAt, ZoneOffset.UTC));
    assertThat(detail.endedAt()).isEqualTo(OffsetDateTime.of(stoppedAt, ZoneOffset.UTC));
    assertThat(activeThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusErrorCode.FOCUS_SESSION_RECORD_NOT_READY));
  }

  private FocusRound persistRoundWithFocusCompletion(
      String sessionId,
      int roundNo,
      int plannedFocusSeconds,
      int plannedBreakSeconds,
      LocalDateTime startedAt,
      LocalDateTime focusCompletedAt,
      LocalDateTime endedAt) {
    FocusRound round =
        persistRound(
            sessionId, roundNo, plannedFocusSeconds, plannedBreakSeconds, startedAt, endedAt);
    if (focusCompletedAt != null) {
      entityManager
          .createNativeQuery(
              "UPDATE focus_rounds SET focus_completed_at = :completedAt WHERE round_id = :roundId")
          .setParameter("completedAt", focusCompletedAt)
          .setParameter("roundId", round.getId())
          .executeUpdate();
    }
    return round;
  }

  private FocusSession persistTerminalSession(
      String sessionId,
      String userId,
      Long todoId,
      FocusSessionStatus status,
      int repeatCount,
      int focusSeconds,
      int breakSeconds,
      LocalDateTime startedAt,
      LocalDateTime updatedAt) {
    FocusSession session =
        new FocusSession(
            sessionId, userId, todoId, repeatCount, focusSeconds, breakSeconds, startedAt);
    entityManager.persist(session);
    entityManager.flush();
    entityManager
        .createNativeQuery(
            "UPDATE focus_sessions SET status = :status, updated_at = :updatedAt "
                + "WHERE session_id = :sessionId")
        .setParameter("status", status.name())
        .setParameter("updatedAt", updatedAt)
        .setParameter("sessionId", sessionId)
        .executeUpdate();
    return session;
  }

  private FocusRound persistRound(
      String sessionId,
      int roundNo,
      int plannedFocusSeconds,
      int plannedBreakSeconds,
      LocalDateTime startedAt,
      LocalDateTime endedAt) {
    FocusRound round =
        new FocusRound(sessionId, roundNo, plannedFocusSeconds, plannedBreakSeconds, startedAt);
    entityManager.persist(round);
    entityManager.flush();
    if (endedAt != null) {
      entityManager
          .createNativeQuery(
              "UPDATE focus_rounds SET ended_at = :endedAt WHERE round_id = :roundId")
          .setParameter("endedAt", endedAt)
          .setParameter("roundId", round.getId())
          .executeUpdate();
    }
    return round;
  }

  private void persistInterval(
      Long roundId, FocusIntervalKind kind, LocalDateTime startedAt, LocalDateTime endedAt) {
    FocusInterval interval = new FocusInterval(roundId, kind, startedAt);
    entityManager.persist(interval);
    entityManager.flush();
    if (endedAt != null) {
      entityManager
          .createNativeQuery(
              "UPDATE focus_intervals SET ended_at = :endedAt WHERE interval_id = :intervalId")
          .setParameter("endedAt", endedAt)
          .setParameter("intervalId", interval.getId())
          .executeUpdate();
    }
  }

  private void persistReflection(String sessionId, String note, LocalDateTime createdAt) {
    entityManager
        .createNativeQuery(
            "INSERT INTO focus_reflections (session_id, note, focus_score, created_at, updated_at) "
                + "VALUES (:sessionId, :note, 5, :createdAt, :updatedAt)")
        .setParameter("sessionId", sessionId)
        .setParameter("note", note)
        .setParameter("createdAt", createdAt)
        .setParameter("updatedAt", createdAt)
        .executeUpdate();
  }

  private User persistActiveUser(LocalDateTime createdAt) {
    User user = new User(createdAt);
    entityManager.persist(user);
    entityManager.flush();
    entityManager
        .createNativeQuery(
            "UPDATE users SET account_status = 'ACTIVE', nickname = :nickname WHERE users_id = :userId")
        .setParameter("nickname", "user_" + user.getId().substring(0, 8))
        .setParameter("userId", user.getId())
        .executeUpdate();
    entityManager.flush();
    return user;
  }

  private FocusCommandService focusCommandService(LocalDateTime now) {
    return new FocusCommandService(
        focusSessionRepository,
        focusRoundRepository,
        focusIntervalRepository,
        new FocusSessionOutboxPublisher(focusSessionOutboxRepository, new ObjectMapper()),
        Clock.fixed(now.toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
  }

  private FocusStatusCommandService focusStatusCommandService(LocalDateTime now) {
    return new FocusStatusCommandService(
        focusSessionRepository,
        focusRoundRepository,
        focusIntervalRepository,
        new FocusSessionOutboxPublisher(focusSessionOutboxRepository, new ObjectMapper()),
        new UserFocusSessionLockServiceImpl(userRepository),
        Clock.fixed(now.toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
  }
}
