package com.tomo.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.focus.service.FocusQueryService;
import com.tomo.notification.entity.Notification;
import com.tomo.notification.entity.NotificationSettings;
import com.tomo.notification.entity.NotificationType;
import com.tomo.notification.repository.NotificationRepository;
import com.tomo.notification.repository.NotificationSettingsRepository;
import com.tomo.notification.service.NotificationFacade.PushRequest;
import com.tomo.todo.entity.Todo;
import com.tomo.todo.entity.TodoPriority;
import com.tomo.todo.repository.TodoRepository;
import com.tomo.todo.service.TodoAccessService;
import com.tomo.todo.service.TodoCommandService;
import com.tomo.todo.service.TodoQueryService;
import com.tomo.todo.service.TodoReminderQueryService.ReminderCandidate;
import com.tomo.todo.service.command.UpdateTodoCommand;
import com.tomo.todo.service.command.UpdateTodoCompletionCommand;
import com.tomo.user.entity.User;
import com.tomo.user.repository.UserRepository;
import com.tomo.user.service.UserFocusSessionLockServiceImpl;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@DataJpaTest
@Import({
  NotificationConcurrencyIntegrationTest.ClockConfig.class,
  NotificationFacade.class,
  NotificationService.class,
  NotificationSettingsService.class,
  TodoQueryService.class,
  TodoCommandService.class,
  TodoAccessService.class,
  FocusQueryService.class,
  UserFocusSessionLockServiceImpl.class
})
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class NotificationConcurrencyIntegrationTest {
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-05T10:30:00Z"), ZoneOffset.UTC);
  private static final LocalDateTime NOW = LocalDateTime.now(CLOCK);
  @Autowired private EntityManager entityManager;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private UserRepository userRepository;
  @Autowired private TodoRepository todoRepository;
  @Autowired private NotificationRepository notificationRepository;
  @Autowired private NotificationSettingsRepository settingsRepository;
  @Autowired private NotificationFacade notificationFacade;
  @Autowired private NotificationService notificationService;
  @Autowired private NotificationSettingsService settingsService;
  @Autowired private TodoCommandService todoCommandService;
  @Autowired private ActiveUserWriteLock activeUserWriteLock;
  private TransactionTemplate transactionTemplate;
  private String userId;
  private ReminderCandidate candidate;

  @BeforeEach
  void setUp() {
    transactionTemplate = new TransactionTemplate(transactionManager);
    candidate =
        Objects.requireNonNull(
            transactionTemplate.execute(
                status -> {
                  User user = userRepository.saveAndFlush(new User(NOW.minusDays(1)));
                  userId = user.getId();
                  entityManager
                      .createNativeQuery(
                          "update users set nickname = :nickname, account_status = 'ACTIVE' where users_id = :userId")
                      .setParameter("nickname", "test-" + userId)
                      .setParameter("userId", userId)
                      .executeUpdate();
                  entityManager.clear();
                  LocalDateTime reminderAt = NOW.minusMinutes(1);
                  LocalDateTime activatedAt = NOW.minusHours(1);
                  settingsRepository.saveAndFlush(
                      new NotificationSettings(userId, "1", NOW.minusHours(2)));
                  Todo todo =
                      todoRepository.saveAndFlush(
                          new Todo(
                              userId,
                              "학습",
                              "전공",
                              TodoPriority.HIGH,
                              NOW.toLocalDate(),
                              60,
                              reminderAt,
                              activatedAt,
                              NOW.minusHours(2)));
                  return new ReminderCandidate(
                      todo.getId(), userId, todo.getTitle(), reminderAt, activatedAt);
                }));
  }

  @AfterEach
  void cleanUp() {
    if (userId == null) {
      return;
    }
    transactionTemplate.executeWithoutResult(
        status -> {
          if (userRepository.existsById(userId)) {
            activeUserWriteLock.lockExistingUser(userId);
            notificationFacade.deleteAllByUserId(userId);
            todoRepository.deleteAllByUserId(userId);
            userRepository.deleteById(userId);
          }
        });
  }

  @Test
  @DisplayName("동일 예약을 두 트랜잭션에서 처리해도 실제 MySQL에는 알림이 하나만 생성된다")
  void createsOnlyOneReminder() throws Exception {
    // given
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      // when
      Future<?> first =
          executor.submit(
              () -> {
                await(start);
                notificationFacade.createReminder(candidate);
              });
      Future<?> second =
          executor.submit(
              () -> {
                await(start);
                notificationFacade.createReminder(candidate);
              });
      start.countDown();
      first.get(15, TimeUnit.SECONDS);
      second.get(15, TimeUnit.SECONDS);

      // then
      assertThat(
              notificationRepository
                  .findNotifications(userId, null, null, NOW, PageRequest.of(0, 20))
                  .getTotalElements())
          .isEqualTo(1);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("수신 OFF가 먼저 회원 잠금을 얻으면 동시에 처리되는 예약은 생성되지 않는다")
  void settingChangeWinsBeforeReminder() throws Exception {
    // when
    runWithLockedUser(
        () -> settingsService.updateSettings(userId, false, null),
        () -> notificationFacade.createReminder(candidate));

    // then
    assertThat(
            notificationRepository
                .findNotifications(userId, null, null, NOW, PageRequest.of(0, 20))
                .getTotalElements())
        .isZero();
    assertThat(settingsRepository.findById(userId).orElseThrow().getTodoEnabledYn()).isEqualTo("0");
  }

  @Test
  @DisplayName("전체 읽음이 먼저 완료되면 그 뒤 생성된 예약 알림은 미확인 상태로 유지된다")
  void readAllDoesNotConsumeLaterReminder() throws Exception {
    // given
    notificationRepository.saveAndFlush(
        new Notification(
            userId,
            NotificationType.SYSTEM,
            "공지",
            "안내",
            null,
            null,
            NOW.minusMinutes(2),
            NOW.plusDays(1)));

    // when
    runWithLockedUser(
        () -> notificationService.markAllRead(userId),
        () -> notificationFacade.createReminder(candidate));

    // then
    assertThat(
            notificationRepository
                .findNotifications(userId, null, false, NOW, PageRequest.of(0, 20))
                .getContent())
        .singleElement()
        .satisfies(
            notification ->
                assertThat(notification.getType()).isEqualTo(NotificationType.TODO_REMINDER));
  }

  @Test
  @DisplayName("탈퇴 트랜잭션이 먼저 끝나면 이전 예약 후보를 처리해도 알림과 설정을 재생성하지 않는다")
  void withdrawalPreventsReminderRecreation() throws Exception {
    // given
    Runnable withdrawal =
        () -> {
          notificationFacade.deleteAllByUserId(userId);
          todoRepository.deleteAllByUserId(userId);
          entityManager
              .createNativeQuery(
                  "update users set nickname = null, account_status = 'DELETE' where users_id = :userId")
              .setParameter("userId", userId)
              .executeUpdate();
          entityManager.clear();
        };

    // when
    runWithLockedUser(withdrawal, () -> notificationFacade.createReminder(candidate));

    // then
    assertThat(settingsRepository.findById(userId)).isEmpty();
    assertThat(todoRepository.findById(candidate.todoId())).isEmpty();
    assertThat(
            notificationRepository
                .findNotifications(userId, null, null, NOW, PageRequest.of(0, 20))
                .getTotalElements())
        .isZero();
  }

  @Test
  @DisplayName("예약 시각 변경이 먼저 완료되면 이전 예약 알림을 생성하지 않는다")
  void reschedulePreventsPreviousReminder() throws Exception {
    // given
    LocalDateTime newReminderAt = NOW.plusHours(1);
    UpdateTodoCommand command =
        new UpdateTodoCommand(
            userId,
            candidate.todoId(),
            null,
            null,
            null,
            null,
            null,
            newReminderAt.atOffset(ZoneOffset.UTC),
            Set.of(UpdateTodoCommand.Field.REMINDER_AT));

    // when
    runWithLockedUser(
        () -> todoCommandService.updateTodo(command),
        () -> notificationFacade.createReminder(candidate));

    // then
    assertThat(todoRepository.findById(candidate.todoId()).orElseThrow().getReminderAt())
        .isEqualTo(newReminderAt);
    assertThat(
            notificationService.existsReminder(userId, candidate.todoId(), candidate.reminderAt()))
        .isFalse();
  }

  @Test
  @DisplayName("예약 취소가 먼저 완료되면 이전 예약 알림을 생성하지 않는다")
  void cancellationPreventsReminder() throws Exception {
    // given
    UpdateTodoCommand command =
        new UpdateTodoCommand(
            userId,
            candidate.todoId(),
            null,
            null,
            null,
            null,
            null,
            null,
            Set.of(UpdateTodoCommand.Field.REMINDER_AT));

    // when
    runWithLockedUser(
        () -> todoCommandService.updateTodo(command),
        () -> notificationFacade.createReminder(candidate));

    // then
    assertThat(todoRepository.findById(candidate.todoId()).orElseThrow().getReminderAt()).isNull();
    assertThat(
            notificationService.existsReminder(userId, candidate.todoId(), candidate.reminderAt()))
        .isFalse();
  }

  @Test
  @DisplayName("To-do 삭제가 먼저 완료되면 이전 예약 알림을 생성하지 않는다")
  void deletionPreventsReminder() throws Exception {
    // when
    runWithLockedUser(
        () -> todoCommandService.deleteTodo(userId, candidate.todoId()),
        () -> notificationFacade.createReminder(candidate));

    // then
    assertThat(todoRepository.findById(candidate.todoId()).orElseThrow().getDeletedAt())
        .isNotNull();
    assertThat(
            notificationService.existsReminder(userId, candidate.todoId(), candidate.reminderAt()))
        .isFalse();
  }

  @Test
  @DisplayName("To-do 완료 처리가 먼저 끝나면 이전 예약 알림을 생성하지 않는다")
  void completionPreventsReminder() throws Exception {
    // given
    UpdateTodoCompletionCommand command =
        new UpdateTodoCompletionCommand(userId, candidate.todoId(), true);

    // when
    runWithLockedUser(
        () -> todoCommandService.updateTodoCompletion(command),
        () -> notificationFacade.createReminder(candidate));

    // then
    assertThat(todoRepository.findById(candidate.todoId()).orElseThrow().getCompletedAt())
        .isNotNull();
    assertThat(
            notificationService.existsReminder(userId, candidate.todoId(), candidate.reminderAt()))
        .isFalse();
  }

  @Test
  @DisplayName("실제 MySQL에서 신규 알림 한 건만 푸시 작업을 생성하고 롤백된 알림은 남기지 않는다")
  void returnsPushOnlyForNewCommittedReminder() {
    // given
    transactionTemplate.executeWithoutResult(
        status -> settingsRepository.updatePushEnabledAt(userId, NOW.minusHours(2)));
    transactionTemplate.executeWithoutResult(
        status -> {
          assertThat(notificationFacade.createReminder(candidate)).isPresent();
          status.setRollbackOnly();
        });
    assertThat(
            notificationRepository
                .findNotifications(userId, null, null, NOW, PageRequest.of(0, 20))
                .getTotalElements())
        .isZero();

    // when
    Optional<PushRequest> first = notificationFacade.createReminder(candidate);
    Optional<PushRequest> duplicate = notificationFacade.createReminder(candidate);

    // then
    assertThat(first).isPresent();
    assertThat(duplicate).isEmpty();
    assertThat(notificationRepository.findById(first.orElseThrow().notificationId())).isPresent();
    assertThat(notificationFacade.isPushEligible(first.orElseThrow())).isTrue();
    notificationService.markRead(userId, first.orElseThrow().notificationId());
    assertThat(notificationFacade.isPushEligible(first.orElseThrow())).isFalse();
  }

  private void runWithLockedUser(Runnable firstAction, Runnable competingAction) throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch competingStarted = new CountDownLatch(1);
    try {
      Future<?> first =
          executor.submit(
              () ->
                  transactionTemplate.executeWithoutResult(
                      status -> {
                        activeUserWriteLock.requireActiveUser(userId);
                        firstAction.run();
                        locked.countDown();
                        await(release);
                      }));
      await(locked);
      Future<?> second =
          executor.submit(
              () -> {
                competingStarted.countDown();
                competingAction.run();
              });
      await(competingStarted);
      release.countDown();
      first.get(15, TimeUnit.SECONDS);
      second.get(15, TimeUnit.SECONDS);
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(15, TimeUnit.SECONDS)) {
        throw new IllegalStateException("동시성 테스트의 대기 시간이 초과되었습니다.");
      }
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("동시성 테스트가 중단되었습니다.", exception);
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class ClockConfig {
    @Bean
    Clock clock() {
      return CLOCK;
    }
  }
}
