package com.tomo.retrospective.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.tomo.common.exception.BusinessException;
import com.tomo.focus.entity.FocusSession;
import com.tomo.focus.entity.FocusSessionStatus;
import com.tomo.focus.repository.FocusIntervalRepository;
import com.tomo.focus.repository.FocusRoundRepository;
import com.tomo.focus.repository.FocusSessionRepository;
import com.tomo.focus.service.FocusQueryService;
import com.tomo.focus.service.model.FocusSessionPeriod;
import com.tomo.focus.service.model.FocusSessionSummaryPage;
import com.tomo.focus.service.query.FocusSessionListQuery;
import com.tomo.retrospective.entity.FocusDistractionCode;
import com.tomo.retrospective.entity.FocusReflection;
import com.tomo.retrospective.entity.ReflectionDistraction;
import com.tomo.retrospective.exception.FocusRecordErrorCode;
import com.tomo.retrospective.service.RetrospectiveCommandService;
import com.tomo.retrospective.service.RetrospectiveFacade;
import com.tomo.retrospective.service.RetrospectiveQueryService;
import com.tomo.retrospective.service.command.CreateFocusReflectionCommand;
import com.tomo.retrospective.service.command.UpdateFocusReflectionCommand;
import com.tomo.retrospective.service.model.FocusReflectionCreateResult;
import com.tomo.retrospective.service.model.FocusReflectionDetailResult;
import com.tomo.retrospective.service.model.FocusReflectionUpdateTarget;
import com.tomo.user.entity.User;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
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
class FocusReflectionPersistenceTest {
  @Autowired private EntityManager entityManager;
  @Autowired private FocusSessionRepository focusSessionRepository;
  @Autowired private FocusRoundRepository focusRoundRepository;
  @Autowired private FocusIntervalRepository focusIntervalRepository;
  @Autowired private FocusReflectionRepository focusReflectionRepository;
  @Autowired private ReflectionDistractionRepository reflectionDistractionRepository;

  @Test
  @DisplayName("종료된 집중 세션에 회고와 방해요소를 MySQL에 저장하고 세션 목록 조회에 한 줄 회고가 반영된다")
  void persistsReflectionAndDistractionsAndExposesNoteInSessionList() {
    // given
    LocalDateTime sessionStartedAt = LocalDateTime.of(2026, 10, 6, 1, 0, 0);
    LocalDateTime reflectionCreatedAt = LocalDateTime.of(2026, 10, 6, 2, 0, 0);
    User user = persistUser(sessionStartedAt);
    FocusSession session =
        persistSession(
            user.getId(), "session_01J9ABCDEF", FocusSessionStatus.COMPLETED, sessionStartedAt);
    Clock clock = Clock.fixed(reflectionCreatedAt.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    FocusQueryService focusQueryService =
        new FocusQueryService(
            focusSessionRepository, focusRoundRepository, focusIntervalRepository, clock);
    RetrospectiveFacade facade = createFacade(focusQueryService, clock);

    // when
    FocusReflectionCreateResult result =
        facade.createReflection(
            new CreateFocusReflectionCommand(
                user.getId(),
                session.getId(),
                4,
                List.of(FocusDistractionCode.SMARTPHONE_SNS, FocusDistractionCode.FATIGUE),
                "택배 도착",
                "계획한 내용을 대부분 완료했다."));
    entityManager.clear();

    // then
    FocusReflection saved = focusReflectionRepository.findById(result.recordId()).orElseThrow();
    List<ReflectionDistraction> savedDistractions =
        reflectionDistractionRepository.findAllByFocusReflectionId(result.recordId());
    FocusSessionSummaryPage sessionPage =
        focusQueryService.getSessionList(
            new FocusSessionListQuery(
                user.getId(), FocusSessionPeriod.DAY, LocalDate.of(2026, 10, 6), 0, 20));

    assertThat(saved.getSessionId()).isEqualTo(session.getId());
    assertThat(saved.getFocusScore()).isEqualTo(4);
    assertThat(saved.getOtherDistraction()).isEqualTo("택배 도착");
    assertThat(saved.getNote()).isEqualTo("계획한 내용을 대부분 완료했다.");
    assertThat(saved.getCreatedAt()).isEqualTo(reflectionCreatedAt);
    assertThat(saved.getUpdatedAt()).isEqualTo(reflectionCreatedAt);
    assertThat(savedDistractions)
        .extracting(ReflectionDistraction::getDistractionCode)
        .containsExactlyInAnyOrder(
            FocusDistractionCode.SMARTPHONE_SNS, FocusDistractionCode.FATIGUE);
    assertThat(sessionPage.items()).hasSize(1);
    assertThat(sessionPage.items().get(0).recordId()).isEqualTo(result.recordId());
    assertThat(sessionPage.items().get(0).reflection()).isEqualTo("계획한 내용을 대부분 완료했다.");
  }

  @Test
  @DisplayName("같은 집중 세션에 회고를 두 번 작성하면 FOCUS_RECORD_ALREADY_EXISTS 예외를 던진다")
  void rejectsDuplicateReflectionOnSameSession() {
    // given
    LocalDateTime now = LocalDateTime.of(2026, 10, 6, 1, 0, 0);
    User user = persistUser(now);
    FocusSession session =
        persistSession(user.getId(), "session_01J9DUP001", FocusSessionStatus.STOPPED, now);
    Clock clock = Clock.fixed(now.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    FocusQueryService focusQueryService =
        new FocusQueryService(
            focusSessionRepository, focusRoundRepository, focusIntervalRepository, clock);
    RetrospectiveFacade facade = createFacade(focusQueryService, clock);
    CreateFocusReflectionCommand command =
        new CreateFocusReflectionCommand(user.getId(), session.getId(), 3, null, null, "첫 회고");
    facade.createReflection(command);
    entityManager.clear();

    // when
    Throwable thrown = catchThrowable(() -> facade.createReflection(command));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusRecordErrorCode.FOCUS_RECORD_ALREADY_EXISTS));
  }

  @Test
  @DisplayName("집중 회고를 부분 수정 및 초기화하면 MySQL에 반영되고 세션 목록의 한 줄 회고도 갱신된다")
  void updatesAndClearsReflectionFieldsInMySql() {
    // given
    LocalDateTime sessionStartedAt = LocalDateTime.of(2026, 10, 6, 1, 0, 0);
    LocalDateTime createdAt = LocalDateTime.of(2026, 10, 6, 2, 0, 0);
    LocalDateTime updatedAt = LocalDateTime.of(2026, 10, 6, 2, 30, 0);
    User user = persistUser(sessionStartedAt);
    FocusSession session =
        persistSession(
            user.getId(), "session_01J9UPD001", FocusSessionStatus.COMPLETED, sessionStartedAt);
    Clock createClock = Clock.fixed(createdAt.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    FocusQueryService createQueryService =
        new FocusQueryService(
            focusSessionRepository, focusRoundRepository, focusIntervalRepository, createClock);
    RetrospectiveFacade createFacade = createFacade(createQueryService, createClock);
    FocusReflectionCreateResult created =
        createFacade.createReflection(
            new CreateFocusReflectionCommand(
                user.getId(),
                session.getId(),
                3,
                List.of(FocusDistractionCode.SMARTPHONE_SNS, FocusDistractionCode.NOISE),
                "초기 기타 방해",
                "초기 한 줄 회고"));
    entityManager.clear();

    Clock updateClock = Clock.fixed(updatedAt.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    FocusQueryService updateQueryService =
        new FocusQueryService(
            focusSessionRepository, focusRoundRepository, focusIntervalRepository, updateClock);
    RetrospectiveFacade updateFacade = createFacade(updateQueryService, updateClock);

    // when
    updateFacade.updateReflection(
        new UpdateFocusReflectionCommand(
            user.getId(),
            created.recordId(),
            5,
            List.of(FocusDistractionCode.FATIGUE),
            null,
            "수정된 한 줄 회고",
            Set.of(
                UpdateFocusReflectionCommand.Field.FOCUS_SCORE,
                UpdateFocusReflectionCommand.Field.DISTRACTIONS,
                UpdateFocusReflectionCommand.Field.NOTE)));
    entityManager.clear();

    FocusReflection afterPartialUpdate =
        focusReflectionRepository.findById(created.recordId()).orElseThrow();
    List<ReflectionDistraction> afterPartialDistractions =
        reflectionDistractionRepository.findAllByFocusReflectionId(created.recordId());

    updateFacade.updateReflection(
        new UpdateFocusReflectionCommand(
            user.getId(),
            created.recordId(),
            null,
            null,
            null,
            "   ",
            Set.of(
                UpdateFocusReflectionCommand.Field.DISTRACTIONS,
                UpdateFocusReflectionCommand.Field.OTHER_DISTRACTION,
                UpdateFocusReflectionCommand.Field.NOTE)));
    entityManager.clear();

    // then
    assertThat(afterPartialUpdate.getFocusScore()).isEqualTo(5);
    assertThat(afterPartialUpdate.getOtherDistraction()).isEqualTo("초기 기타 방해");
    assertThat(afterPartialUpdate.getNote()).isEqualTo("수정된 한 줄 회고");
    assertThat(afterPartialUpdate.getUpdatedAt()).isEqualTo(updatedAt);
    assertThat(afterPartialDistractions)
        .extracting(ReflectionDistraction::getDistractionCode)
        .containsExactly(FocusDistractionCode.FATIGUE);

    FocusReflection afterClear =
        focusReflectionRepository.findById(created.recordId()).orElseThrow();
    List<ReflectionDistraction> afterClearDistractions =
        reflectionDistractionRepository.findAllByFocusReflectionId(created.recordId());
    FocusSessionSummaryPage sessionPage =
        updateQueryService.getSessionList(
            new FocusSessionListQuery(
                user.getId(), FocusSessionPeriod.DAY, LocalDate.of(2026, 10, 6), 0, 20));

    assertThat(afterClear.getFocusScore()).isEqualTo(5);
    assertThat(afterClear.getOtherDistraction()).isNull();
    assertThat(afterClear.getNote()).isNull();
    assertThat(afterClear.getUpdatedAt()).isEqualTo(updatedAt.plusNanos(1000L));
    assertThat(afterClearDistractions).isEmpty();
    assertThat(sessionPage.items()).hasSize(1);
    assertThat(sessionPage.items().get(0).recordId()).isEqualTo(created.recordId());
    assertThat(sessionPage.items().get(0).reflection()).isNull();
  }

  @Test
  @DisplayName("수정 시점의 updated_at이 이미 변경되었으면 FOCUS_RECORD_UPDATE_CONFLICT 예외를 던지고 방해요소를 유지한다")
  void rejectsStaleUpdateWithConflictAndPreservesDistractions() {
    // given
    LocalDateTime createdAt = LocalDateTime.of(2026, 10, 6, 2, 0, 0);
    User user = persistUser(createdAt);
    FocusSession session =
        persistSession(user.getId(), "session_01J9CON001", FocusSessionStatus.COMPLETED, createdAt);
    Clock clock = Clock.fixed(createdAt.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    FocusQueryService focusQueryService =
        new FocusQueryService(
            focusSessionRepository, focusRoundRepository, focusIntervalRepository, clock);
    RetrospectiveCommandService commandService =
        new RetrospectiveCommandService(
            focusReflectionRepository, reflectionDistractionRepository, clock);
    RetrospectiveQueryService queryService =
        new RetrospectiveQueryService(focusReflectionRepository, reflectionDistractionRepository);
    RetrospectiveFacade facade =
        new RetrospectiveFacade(commandService, queryService, focusQueryService, userId -> true);
    FocusReflectionCreateResult created =
        facade.createReflection(
            new CreateFocusReflectionCommand(
                user.getId(),
                session.getId(),
                4,
                List.of(FocusDistractionCode.SMARTPHONE_SNS),
                "택배 도착",
                "초기 회고"));
    FocusReflectionUpdateTarget staleTarget =
        commandService.getReflectionForUpdate(created.recordId());

    facade.updateReflection(
        new UpdateFocusReflectionCommand(
            user.getId(),
            created.recordId(),
            5,
            null,
            null,
            null,
            Set.of(UpdateFocusReflectionCommand.Field.FOCUS_SCORE)));
    entityManager.clear();

    // when
    Throwable thrown =
        catchThrowable(
            () ->
                commandService.updateReflection(
                    new UpdateFocusReflectionCommand(
                        user.getId(),
                        created.recordId(),
                        2,
                        List.of(FocusDistractionCode.NOISE),
                        null,
                        null,
                        Set.of(
                            UpdateFocusReflectionCommand.Field.FOCUS_SCORE,
                            UpdateFocusReflectionCommand.Field.DISTRACTIONS)),
                    staleTarget));
    entityManager.clear();

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusRecordErrorCode.FOCUS_RECORD_UPDATE_CONFLICT));
    FocusReflection current = focusReflectionRepository.findById(created.recordId()).orElseThrow();
    List<ReflectionDistraction> currentDistractions =
        reflectionDistractionRepository.findAllByFocusReflectionId(created.recordId());
    assertThat(current.getFocusScore()).isEqualTo(5);
    assertThat(currentDistractions)
        .extracting(ReflectionDistraction::getDistractionCode)
        .containsExactly(FocusDistractionCode.SMARTPHONE_SNS);
  }

  @Test
  @DisplayName("작성한 집중 회고를 상세 조회하면 본인에게 상세 정보를 반환하고 타인에게는 FOCUS_RECORD_VIEW_FORBIDDEN 예외를 던진다")
  void getsReflectionDetailForOwnerAndRejectsOtherUser() {
    // given
    LocalDateTime createdAt = LocalDateTime.of(2026, 10, 6, 2, 0, 0);
    User owner = persistUser(createdAt);
    User otherUser = persistUser(createdAt.plusMinutes(1));
    FocusSession session =
        persistSession(
            owner.getId(), "session_01J9DTL001", FocusSessionStatus.COMPLETED, createdAt);
    Clock clock = Clock.fixed(createdAt.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    FocusQueryService focusQueryService =
        new FocusQueryService(
            focusSessionRepository, focusRoundRepository, focusIntervalRepository, clock);
    RetrospectiveFacade facade = createFacade(focusQueryService, clock);
    FocusReflectionCreateResult created =
        facade.createReflection(
            new CreateFocusReflectionCommand(
                owner.getId(),
                session.getId(),
                4,
                List.of(FocusDistractionCode.FATIGUE, FocusDistractionCode.SMARTPHONE_SNS),
                "택배 도착",
                "계획한 내용을 대부분 완료했다."));
    entityManager.clear();

    // when
    FocusReflectionDetailResult detail =
        facade.getReflectionDetail(owner.getId(), created.recordId());
    Throwable otherUserThrown =
        catchThrowable(() -> facade.getReflectionDetail(otherUser.getId(), created.recordId()));

    // then
    assertThat(detail.sessionId()).isEqualTo(session.getId());
    assertThat(detail.focusScore()).isEqualTo(4);
    assertThat(detail.distractions())
        .containsExactly(FocusDistractionCode.SMARTPHONE_SNS, FocusDistractionCode.FATIGUE);
    assertThat(detail.otherDistraction()).isEqualTo("택배 도착");
    assertThat(detail.note()).isEqualTo("계획한 내용을 대부분 완료했다.");
    assertThat(otherUserThrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(FocusRecordErrorCode.FOCUS_RECORD_VIEW_FORBIDDEN));
  }

  private RetrospectiveFacade createFacade(FocusQueryService focusQueryService, Clock clock) {
    return new RetrospectiveFacade(
        new RetrospectiveCommandService(
            focusReflectionRepository, reflectionDistractionRepository, clock),
        new RetrospectiveQueryService(focusReflectionRepository, reflectionDistractionRepository),
        focusQueryService,
        userId -> true);
  }

  private User persistUser(LocalDateTime createdAt) {
    User user = new User(createdAt);
    entityManager.persist(user);
    entityManager.flush();
    return user;
  }

  private FocusSession persistSession(
      String userId, String sessionId, FocusSessionStatus status, LocalDateTime startedAt) {
    FocusSession session = new FocusSession(sessionId, userId, null, 4, 1500, 300, startedAt);
    ReflectionTestUtils.setField(session, "status", status);
    ReflectionTestUtils.setField(session, "updatedAt", startedAt.plusMinutes(25));
    focusSessionRepository.saveAndFlush(session);
    return session;
  }
}
