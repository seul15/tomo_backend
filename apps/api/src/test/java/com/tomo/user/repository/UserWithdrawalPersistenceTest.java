package com.tomo.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomo.category.entity.Category;
import com.tomo.category.repository.CategoryRepository;
import com.tomo.category.service.CategoryCommandService;
import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.common.exception.BusinessException;
import com.tomo.focus.entity.FocusSessionOutbox;
import com.tomo.focus.entity.FocusSessionOutboxEventType;
import com.tomo.focus.repository.FocusIntervalRepository;
import com.tomo.focus.repository.FocusRoundRepository;
import com.tomo.focus.repository.FocusSessionOutboxRepository;
import com.tomo.focus.repository.FocusSessionRepository;
import com.tomo.focus.service.FocusCommandService;
import com.tomo.focus.service.FocusSessionOutboxPublisher;
import com.tomo.focus.service.command.StartFocusSessionCommand;
import com.tomo.notification.entity.Notification;
import com.tomo.notification.entity.NotificationSettings;
import com.tomo.notification.entity.NotificationType;
import com.tomo.notification.repository.NotificationRepository;
import com.tomo.notification.repository.NotificationSettingsRepository;
import com.tomo.notification.service.NotificationService;
import com.tomo.notification.service.NotificationSettingsService;
import com.tomo.retrospective.entity.FocusDistractionCode;
import com.tomo.retrospective.entity.FocusReflection;
import com.tomo.retrospective.entity.ReflectionDistraction;
import com.tomo.retrospective.repository.FocusReflectionRepository;
import com.tomo.retrospective.repository.ReflectionDistractionRepository;
import com.tomo.retrospective.service.RetrospectiveCommandService;
import com.tomo.todo.entity.Todo;
import com.tomo.todo.entity.TodoPriority;
import com.tomo.todo.repository.TodoRepository;
import com.tomo.todo.service.TodoAccessService;
import com.tomo.todo.service.TodoCommandService;
import com.tomo.user.client.SocialProviderClient;
import com.tomo.user.entity.AccountStatus;
import com.tomo.user.entity.DocumentVersion;
import com.tomo.user.entity.LoginSession;
import com.tomo.user.entity.SocialIdentity;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.entity.User;
import com.tomo.user.entity.UserAgreement;
import com.tomo.user.service.LoginSessionService;
import com.tomo.user.service.NicknameService;
import com.tomo.user.service.ProfileImageService;
import com.tomo.user.service.SocialAccountService;
import com.tomo.user.service.UserCommandService;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;

@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class UserWithdrawalPersistenceTest {
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-04T00:00:00Z"), ZoneOffset.UTC);
  private static final LocalDateTime NOW = LocalDateTime.ofInstant(CLOCK.instant(), ZoneOffset.UTC);

  @Autowired private EntityManager entityManager;
  @Autowired private UserRepository userRepository;
  @Autowired private SocialIdentityRepository socialIdentityRepository;
  @Autowired private LoginSessionRepository loginSessionRepository;
  @Autowired private UserAgreementRepository userAgreementRepository;
  @Autowired private DocumentVersionRepository documentVersionRepository;
  @Autowired private CategoryRepository categoryRepository;
  @Autowired private TodoRepository todoRepository;
  @Autowired private NotificationRepository notificationRepository;
  @Autowired private NotificationSettingsRepository notificationSettingsRepository;
  @Autowired private FocusSessionRepository focusSessionRepository;
  @Autowired private FocusRoundRepository focusRoundRepository;
  @Autowired private FocusIntervalRepository focusIntervalRepository;
  @Autowired private FocusSessionOutboxRepository outboxRepository;
  @Autowired private FocusReflectionRepository reflectionRepository;
  @Autowired private ReflectionDistractionRepository distractionRepository;

  @Test
  @DisplayName("MySQL FK 순서에 따라 탈퇴자의 MVP 데이터만 삭제하고 다른 계정과 약관 문서는 유지한다")
  void deletesOnlyOwnedData() {
    // given
    String userId = createUser("탈퇴검증", "withdraw-subject");
    String otherId = createUser("유지검증", "keep-subject");
    LoginSession session =
        loginSessionRepository.saveAndFlush(new LoginSession(userId, NOW, NOW.plusDays(7)));
    long sessionId = session.getId();
    LoginSession additionalSession =
        loginSessionRepository.saveAndFlush(new LoginSession(userId, NOW, NOW.plusDays(7)));
    LoginSession otherSession =
        loginSessionRepository.saveAndFlush(new LoginSession(otherId, NOW, NOW.plusDays(7)));
    loginSessionRepository.updatePushRegistration(session.getId(), "c123456789012345678901", NOW);
    loginSessionRepository.updatePushRegistration(
        additionalSession.getId(), "d123456789012345678901", NOW);
    loginSessionRepository.updatePushRegistration(
        otherSession.getId(), "e123456789012345678901", NOW);
    Category ownedCategory = categoryRepository.saveAndFlush(new Category(userId, "전공"));
    Category otherCategory = categoryRepository.saveAndFlush(new Category(otherId, "전공"));
    Todo todo =
        todoRepository.saveAndFlush(
            new Todo(
                userId, "학습", "전공", TodoPriority.HIGH, NOW.toLocalDate(), 60, null, null, NOW));
    Todo deleted =
        new Todo(userId, "삭제한 학습", "전공", TodoPriority.HIGH, NOW.toLocalDate(), 60, null, null, NOW);
    ReflectionTestUtils.setField(deleted, "deletedAt", NOW);
    todoRepository.saveAndFlush(deleted);
    Todo otherTodo =
        todoRepository.saveAndFlush(
            new Todo(
                otherId, "유지 학습", "전공", TodoPriority.HIGH, NOW.toLocalDate(), 60, null, null, NOW));
    Notification ownedNotification =
        notificationRepository.saveAndFlush(
            new Notification(
                userId,
                NotificationType.TODO_REMINDER,
                "To-do 알림",
                "학습 예정 시간입니다.",
                todo.getId(),
                NOW,
                NOW,
                NOW.plusDays(30)));
    Notification otherNotification =
        notificationRepository.saveAndFlush(
            new Notification(
                otherId,
                NotificationType.TODO_REMINDER,
                "To-do 알림",
                "유지 학습 예정 시간입니다.",
                otherTodo.getId(),
                NOW,
                NOW,
                NOW.plusDays(30)));
    notificationSettingsRepository.saveAndFlush(new NotificationSettings(userId, "1", NOW));
    notificationSettingsRepository.saveAndFlush(new NotificationSettings(otherId, "0", NOW));
    DocumentVersion document = documentVersionRepository.findAll().getFirst();
    long documentId = document.getId();
    userAgreementRepository.saveAndFlush(
        new UserAgreement(userId, document.getDocumentType(), documentId, true, NOW));
    userAgreementRepository.saveAndFlush(
        new UserAgreement(otherId, document.getDocumentType(), documentId, true, NOW));
    FocusCommandService focusService =
        new FocusCommandService(
            focusSessionRepository,
            focusRoundRepository,
            focusIntervalRepository,
            new FocusSessionOutboxPublisher(outboxRepository, new ObjectMapper()),
            CLOCK);
    String focusId =
        focusService
            .startSession(new StartFocusSessionCommand(userId, 25, 5, 1, todo.getId()))
            .sessionId();
    String otherFocusId =
        focusService
            .startSession(new StartFocusSessionCommand(otherId, 25, 5, 1, otherTodo.getId()))
            .sessionId();
    FocusReflection reflection =
        reflectionRepository.saveAndFlush(new FocusReflection(focusId, 4, null, "회고", NOW));
    long reflectionId = reflection.getId();
    distractionRepository.saveAndFlush(
        new ReflectionDistraction(reflectionId, FocusDistractionCode.FATIGUE));
    FocusReflection otherReflection =
        reflectionRepository.saveAndFlush(new FocusReflection(otherFocusId, 4, null, "유지", NOW));
    long otherReflectionId = otherReflection.getId();
    distractionRepository.saveAndFlush(
        new ReflectionDistraction(otherReflectionId, FocusDistractionCode.FATIGUE));
    long originalVersion = focusSessionRepository.findById(focusId).orElseThrow().getEventVersion();
    entityManager.clear();

    UserCommandService userService =
        new UserCommandService(
            userRepository,
            socialIdentityRepository,
            userAgreementRepository,
            mock(NicknameService.class),
            mock(ProfileImageService.class),
            CLOCK);
    LoginSessionService sessionService =
        new LoginSessionService(userRepository, loginSessionRepository, CLOCK);
    RetrospectiveCommandService retrospectiveService =
        new RetrospectiveCommandService(reflectionRepository, distractionRepository, CLOCK);
    TodoCommandService todoService =
        new TodoCommandService(todoRepository, new TodoAccessService(todoRepository), CLOCK);
    CategoryCommandService categoryService =
        new CategoryCommandService(categoryRepository, todoService);
    SocialAccountService accountService =
        new SocialAccountService(userRepository, socialIdentityRepository);

    // when
    userService.prepareWithdrawal(userId, userService.getWithdrawalIdentity(userId));
    List<LoginSessionService.DeletedSession> deletedSessions =
        sessionService.invalidateAllForWithdrawal(userId, sessionId);
    retrospectiveService.deleteBySessionIds(focusService.findSessionIdsForWithdrawal(userId));
    focusService.deleteAllByUserId(userId);
    new NotificationService(notificationRepository, mock(ActiveUserWriteLock.class), CLOCK)
        .deleteAllByUserId(userId);
    new NotificationSettingsService(
            notificationSettingsRepository, mock(ActiveUserWriteLock.class), CLOCK)
        .deleteAllByUserId(userId);
    todoService.deleteAllByUserId(userId);
    categoryService.deleteAllByUserId(userId);
    accountService.removeForWithdrawal(userId);
    userService.completeWithdrawal(userId);
    entityManager.flush();
    entityManager.clear();

    // then
    assertThat(deletedSessions).hasSize(2);
    User withdrawn = userRepository.findById(userId).orElseThrow();
    assertThat(withdrawn.getAccountStatus()).isEqualTo(AccountStatus.DELETE);
    assertThat(withdrawn.getNickname()).isNull();
    assertThat(withdrawn.getProfileImage()).isNull();
    assertThat(withdrawn.getProfileImagePublicId()).isNull();
    assertThat(loginSessionRepository.findByUserId(userId)).isEmpty();
    assertThat(socialIdentityRepository.findByUserId(userId)).isEmpty();
    assertThat(userAgreementRepository.findByUserId(userId)).isEmpty();
    assertThat(documentVersionRepository.existsById(documentId)).isTrue();
    assertThat(notificationRepository.findById(ownedNotification.getId())).isEmpty();
    assertThat(notificationSettingsRepository.findById(userId)).isEmpty();
    assertThat(notificationRepository.findById(otherNotification.getId())).isPresent();
    assertThat(notificationSettingsRepository.findById(otherId)).isPresent();
    assertThat(todoRepository.findById(todo.getId())).isEmpty();
    assertThat(todoRepository.findById(deleted.getId())).isEmpty();
    assertThat(categoryRepository.findById(ownedCategory.getId())).isEmpty();
    assertThat(focusSessionRepository.findById(focusId)).isEmpty();
    assertThat(focusRoundRepository.findAllBySessionIdOrderByRoundNoAsc(focusId)).isEmpty();
    assertThat(reflectionRepository.findById(reflectionId)).isEmpty();
    assertThat(distractionRepository.findAllByFocusReflectionId(reflectionId)).isEmpty();
    assertThat(
            outboxRepository.findAll().stream()
                .filter(event -> focusId.equals(event.getSessionId()))
                .toList())
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event.getEventType())
                  .isEqualTo(FocusSessionOutboxEventType.DELETE_SESSION);
              assertThat(event.getEventVersion()).isEqualTo(originalVersion + 1);
            });
    assertThat(userRepository.findById(otherId).orElseThrow().getAccountStatus())
        .isEqualTo(AccountStatus.ACTIVE);
    assertThat(loginSessionRepository.findByUserId(otherId)).hasSize(1);
    assertThat(loginSessionRepository.findByPushFid("c123456789012345678901")).isEmpty();
    assertThat(loginSessionRepository.findByPushFid("d123456789012345678901")).isEmpty();
    assertThat(loginSessionRepository.findByPushFid("e123456789012345678901")).isPresent();
    assertThat(socialIdentityRepository.findByUserId(otherId)).isPresent();
    assertThat(userAgreementRepository.findByUserId(otherId)).hasSize(1);
    assertThat(todoRepository.existsById(otherTodo.getId())).isTrue();
    assertThat(categoryRepository.existsById(otherCategory.getId())).isTrue();
    assertThat(focusSessionRepository.existsById(otherFocusId)).isTrue();
    assertThat(reflectionRepository.existsById(otherReflectionId)).isTrue();
    assertThat(distractionRepository.findAllByFocusReflectionId(otherReflectionId)).hasSize(1);
    assertThat(
            outboxRepository.findAll().stream()
                .filter(event -> otherFocusId.equals(event.getSessionId()))
                .toList())
        .extracting(FocusSessionOutbox::getEventType)
        .containsExactly(FocusSessionOutboxEventType.SYNC_SESSION);
  }

  @Test
  @DisplayName("탈퇴 후 기존 로그인 세션은 인증·재발급에 사용할 수 없고 재가입은 신규 PENDING 계정으로 처리한다")
  void rejectsOldSessionsAndRejoinsAsNewAccount() {
    // given
    String userId = createUser("재가입검증", "rejoin-subject");
    LoginSessionService sessionService =
        new LoginSessionService(userRepository, loginSessionRepository, CLOCK);
    long sessionId =
        loginSessionRepository.saveAndFlush(new LoginSession(userId, NOW, NOW.plusDays(7))).getId();
    UserCommandService userService =
        new UserCommandService(
            userRepository,
            socialIdentityRepository,
            userAgreementRepository,
            mock(NicknameService.class),
            mock(ProfileImageService.class),
            CLOCK);
    SocialAccountService accountService =
        new SocialAccountService(userRepository, socialIdentityRepository);
    userService.prepareWithdrawal(userId, userService.getWithdrawalIdentity(userId));
    sessionService.invalidateAllForWithdrawal(userId, sessionId);
    accountService.removeForWithdrawal(userId);
    userService.completeWithdrawal(userId);
    entityManager.flush();
    entityManager.clear();

    // when
    boolean validAccess = sessionService.isValidAccessSession(userId, sessionId);
    Throwable refreshFailure =
        catchThrowable(() -> sessionService.requireRefreshSessionForUpdate(sessionId));
    SocialAccountService.Account rejoined =
        accountService.findOrCreate(
            SocialProvider.GOOGLE,
            new SocialProviderClient.Identity("rejoin-subject", null, false));

    // then
    assertThat(validAccess).isFalse();
    assertThat(refreshFailure)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(AuthErrorCode.INVALID_REFRESH_TOKEN));
    assertThat(rejoined.userId()).isNotEqualTo(userId);
    assertThat(rejoined.status()).isEqualTo(AccountStatus.PENDING);
    assertThat(rejoined.nickname()).isNull();
    assertThat(rejoined.profileImageUrl()).isNull();
    assertThat(userAgreementRepository.findByUserId(rejoined.userId())).isEmpty();
    assertThat(loginSessionRepository.findByUserId(rejoined.userId())).isEmpty();
    assertThat(
            userRepository.existsByNicknameIgnoreCaseAndIdNotAndAccountStatusNot(
                "재가입검증", rejoined.userId(), AccountStatus.DELETE))
        .isFalse();
  }

  private String createUser(String nickname, String subject) {
    String userId = userRepository.saveAndFlush(new User(NOW)).getId();
    assertThat(
            userRepository.completePendingSignup(
                userId, nickname, "https://example.com/profile.png", subject + "-image", NOW))
        .isEqualTo(1);
    socialIdentityRepository.saveAndFlush(
        new SocialIdentity(userId, SocialProvider.GOOGLE, subject, null));
    return userId;
  }
}
