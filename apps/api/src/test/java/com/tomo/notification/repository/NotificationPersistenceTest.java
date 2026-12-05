package com.tomo.notification.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;

import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.notification.entity.Notification;
import com.tomo.notification.entity.NotificationSettings;
import com.tomo.notification.entity.NotificationType;
import com.tomo.notification.service.NotificationService;
import com.tomo.notification.service.NotificationSettingsService;
import com.tomo.todo.entity.Todo;
import com.tomo.todo.entity.TodoPriority;
import com.tomo.todo.repository.TodoRepository;
import com.tomo.todo.service.TodoAccessService;
import com.tomo.todo.service.TodoQueryService;
import com.tomo.todo.service.TodoReminderQueryService.ReminderCandidate;
import com.tomo.user.entity.User;
import com.tomo.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;

@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class NotificationPersistenceTest {
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-05T10:30:00Z"), ZoneOffset.UTC);
  private static final LocalDateTime NOW = LocalDateTime.now(CLOCK);
  @Autowired private NotificationRepository notificationRepository;
  @Autowired private NotificationSettingsRepository settingsRepository;
  @Autowired private TodoRepository todoRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private EntityManager entityManager;

  @Test
  @DisplayName("본인 알림만 필터링하고 만료 경계·최신순·전체 개수를 검증한다")
  void filtersAndSortsOwnNotifications() {
    // given
    String owner = createUser();
    String other = createUser();
    Todo todo = createTodo(owner, NOW.minusMinutes(1), NOW.minusHours(1));
    Notification first =
        notificationRepository.saveAndFlush(
            reminder(owner, todo.getId(), NOW.minusMinutes(1), NOW.plusDays(30)));
    Notification latest = notificationRepository.saveAndFlush(system(owner, NOW.plusDays(3)));
    notificationRepository.saveAndFlush(
        new Notification(
            owner, NotificationType.SYSTEM, "만료", "종료", null, null, NOW.minusDays(1), NOW));
    notificationRepository.saveAndFlush(system(other, NOW.plusDays(3)));
    notificationRepository.markRead(first.getId(), owner, NOW);
    entityManager.clear();

    // when
    Page<Notification> all =
        notificationRepository.findNotifications(owner, null, null, NOW, PageRequest.of(0, 1));
    Page<Notification> unread =
        notificationRepository.findNotifications(owner, null, false, NOW, PageRequest.of(0, 20));
    Page<Notification> todoOnly =
        notificationRepository.findNotifications(
            owner, NotificationType.TODO_REMINDER, true, NOW, PageRequest.of(0, 20));

    // then
    assertThat(all.getTotalElements()).isEqualTo(2);
    assertThat(all.getContent()).extracting(Notification::getId).containsExactly(latest.getId());
    assertThat(unread.getContent()).extracting(Notification::getId).containsExactly(latest.getId());
    assertThat(todoOnly.getContent())
        .extracting(Notification::getId)
        .containsExactly(first.getId());
  }

  @Test
  @DisplayName("동일 예약 UNIQUE는 중복 생성에 대한 최종 DB 안전장치다")
  void rejectsDuplicateSchedule() {
    // given
    String owner = createUser();
    Todo todo = createTodo(owner, NOW, NOW.minusHours(1));
    notificationRepository.saveAndFlush(reminder(owner, todo.getId(), NOW, NOW.plusDays(30)));

    // when
    Throwable thrown =
        catchThrowable(
            () ->
                notificationRepository.saveAndFlush(
                    reminder(owner, todo.getId(), NOW, NOW.plusDays(30))));

    // then
    assertThat(thrown).isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  @DisplayName("읽음 반복·전체 읽음은 최초 읽음 시각과 만료 시각을 보존한다")
  void preservesReadAndExpiry() {
    // given
    String owner = createUser();
    Notification first = notificationRepository.saveAndFlush(system(owner, NOW.plusDays(30)));
    Notification second = notificationRepository.saveAndFlush(system(owner, NOW.plusDays(30)));
    NotificationService service =
        new NotificationService(notificationRepository, mock(ActiveUserWriteLock.class), CLOCK);

    // when
    service.markRead(owner, first.getId());
    service.markRead(owner, first.getId());
    notificationRepository.markAllRead(owner, NOW.plusMinutes(1));

    // then
    Notification readFirst = notificationRepository.findById(first.getId()).orElseThrow();
    Notification readSecond = notificationRepository.findById(second.getId()).orElseThrow();
    assertThat(readFirst.getReadAt()).isEqualTo(NOW);
    assertThat(readSecond.getReadAt()).isEqualTo(NOW.plusMinutes(1));
    assertThat(readFirst.getExpiresAt()).isEqualTo(NOW.plusDays(30));
  }

  @Test
  @DisplayName("읽음 여부와 관계없이 만료된 데이터만 배치 삭제한다")
  void deletesExpiredOnly() {
    // given
    String owner = createUser();
    Notification expired =
        notificationRepository.saveAndFlush(
            new Notification(
                owner, NotificationType.SYSTEM, "만료", "종료", null, null, NOW.minusDays(1), NOW));
    Notification retained = notificationRepository.saveAndFlush(system(owner, NOW.plusSeconds(1)));

    // when
    int deleted = notificationRepository.deleteExpiredBatch(NOW, 100);

    // then
    assertThat(deleted).isGreaterThanOrEqualTo(1);
    assertThat(notificationRepository.findById(expired.getId())).isEmpty();
    assertThat(notificationRepository.findById(retained.getId())).isPresent();
  }

  @Test
  @DisplayName("수신 설정 DB 값과 동일 요청의 수정 시각을 검증한다")
  void preservesSettingsTimestamp() {
    // given
    String owner = createUser();
    LocalDateTime original = NOW.minusMinutes(1);
    settingsRepository.saveAndFlush(new NotificationSettings(owner, "1", original));
    NotificationSettingsService service =
        new NotificationSettingsService(settingsRepository, mock(ActiveUserWriteLock.class), CLOCK);

    // when
    service.updateSettings(owner, true, null);
    assertThat(settingsRepository.findById(owner).orElseThrow().getUpdatedAt()).isEqualTo(original);
    service.updateSettings(owner, null, true);
    assertThat(settingsRepository.findById(owner).orElseThrow().getUpdatedAt()).isEqualTo(original);
    assertThat(settingsRepository.findById(owner).orElseThrow().getPushEnabledAt()).isEqualTo(NOW);
    service.updateSettings(owner, false, null);

    // then
    NotificationSettings settings = settingsRepository.findById(owner).orElseThrow();
    assertThat(settings.getTodoEnabledYn()).isEqualTo("0");
    assertThat(settings.getUpdatedAt()).isEqualTo(NOW);
    assertThat(settings.getPushEnabledAt()).isEqualTo(NOW);
  }

  @Test
  @DisplayName("유효한 예약만 조회하고 과거 입력·복구 허용 범위 초과 예약은 제외한다")
  void selectsOnlyEligibleReminderCandidates() {
    // given
    String owner = createUser();
    Todo eligible = createTodo(owner, NOW.minusMinutes(5), NOW.minusHours(1));
    Todo invalid = createTodo(owner, NOW.minusMinutes(1), null);
    Todo expired = createTodo(owner, NOW.minusMinutes(5).minusNanos(1000), NOW.minusHours(1));
    Todo future = createTodo(owner, NOW.plusMinutes(1), NOW.minusHours(1));
    TodoQueryService service =
        new TodoQueryService(todoRepository, new TodoAccessService(todoRepository));

    // when
    List<ReminderCandidate> result =
        service.findReminderCandidates(NOW.minusMinutes(5), NOW, null, null, 100);

    // then
    assertThat(
            result.stream()
                .filter(item -> owner.equals(item.userId()))
                .map(item -> item.todoId())
                .toList())
        .containsExactly(eligible.getId());
    assertThat(service.findEligibleReminder(owner, invalid.getId(), NOW.minusMinutes(5), NOW))
        .isEmpty();
    assertThat(service.findEligibleReminder(owner, expired.getId(), NOW.minusMinutes(5), NOW))
        .isEmpty();
    assertThat(service.findEligibleReminder(owner, future.getId(), NOW.minusMinutes(5), NOW))
        .isEmpty();
  }

  private String createUser() {
    return userRepository.saveAndFlush(new User(NOW.minusDays(1))).getId();
  }

  private Todo createTodo(String userId, LocalDateTime reminderAt, LocalDateTime activatedAt) {
    return todoRepository.saveAndFlush(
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
  }

  private static Notification reminder(
      String userId, Long todoId, LocalDateTime scheduledFor, LocalDateTime expiresAt) {
    return new Notification(
        userId,
        NotificationType.TODO_REMINDER,
        "To-do 알림",
        "학습 예정 시간입니다.",
        todoId,
        scheduledFor,
        NOW,
        expiresAt);
  }

  private static Notification system(String userId, LocalDateTime expiresAt) {
    return new Notification(
        userId, NotificationType.SYSTEM, "공지", "안내", null, null, NOW, expiresAt);
  }
}
