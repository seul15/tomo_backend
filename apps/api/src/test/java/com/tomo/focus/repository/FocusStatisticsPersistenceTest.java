package com.tomo.focus.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import com.tomo.focus.entity.FocusInterval;
import com.tomo.focus.entity.FocusIntervalKind;
import com.tomo.focus.entity.FocusRound;
import com.tomo.focus.entity.FocusSession;
import com.tomo.focus.entity.FocusSessionStatus;
import com.tomo.focus.service.FocusQueryService;
import com.tomo.focus.service.model.FocusSessionPeriod;
import com.tomo.focus.service.model.FocusStatisticsResult;
import com.tomo.focus.service.model.FocusStatisticsResult.ChartPointResult;
import com.tomo.user.entity.User;
import com.tomo.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class FocusStatisticsPersistenceTest {
  private static final List<FocusSessionStatus> TERMINAL_STATUSES =
      List.of(FocusSessionStatus.COMPLETED, FocusSessionStatus.STOPPED);
  private static final List<String> TERMINAL_STATUS_NAMES = List.of("COMPLETED", "STOPPED");
  private static final LocalDate SELECTED_DATE = LocalDate.of(2026, 10, 14);
  private static final LocalDateTime PERIOD_START = LocalDateTime.of(2026, 10, 13, 15, 0);
  private static final LocalDateTime PREVIOUS_START = PERIOD_START.minusDays(1);
  private static final LocalDateTime PERIOD_END = PERIOD_START.plusDays(1);
  private static final Clock FIXED_CLOCK =
      Clock.fixed(Instant.parse("2026-10-13T15:30:00Z"), ZoneOffset.UTC);

  @Autowired private EntityManager entityManager;
  @Autowired private UserRepository userRepository;
  @Autowired private FocusSessionRepository focusSessionRepository;
  @Autowired private FocusRoundRepository focusRoundRepository;
  @Autowired private FocusIntervalRepository focusIntervalRepository;
  @Autowired private PlatformTransactionManager transactionManager;

  @Test
  @DisplayName("집계 대상이 없으면 현재 구간은 빈 목록이고 과거 집계는 null 없이 0을 반환한다")
  void returnsEmptyIntervalsAndZeroHistoryWhenNoRecordsExist() {
    // given
    User user = persistUser();
    entityManager.flush();
    entityManager.clear();

    // when
    List<FocusIntervalStatisticsProjection> intervals = findIntervals(user.getId());
    FocusStatisticsHistoryProjection history = findHistory(user.getId());

    // then
    assertThat(intervals).isEmpty();
    assertThat(history).isNotNull();
    assertThat(history.getPreviousFocusSeconds()).isZero();
    assertThat(history.getFocusSecondsBeforePeriod()).isZero();
  }

  @Test
  @DisplayName("현재 조회와 과거 집계 모두 본인의 완료·중단 세션에서 닫힌 FOCUS 구간만 포함한다")
  void appliesOwnerStatusKindAndClosedIntervalFiltersToBothQueries() {
    // given
    User user = persistUser();
    User otherUser = persistUser();
    persistFilteredDay(user, otherUser, PREVIOUS_START);
    persistFilteredDay(user, otherUser, PERIOD_START);
    entityManager.flush();
    entityManager.clear();

    // when
    List<FocusIntervalStatisticsProjection> intervals = findIntervals(user.getId());
    FocusStatisticsHistoryProjection history = findHistory(user.getId());
    FocusStatisticsResult result =
        queryService().getFocusStatistics(user.getId(), FocusSessionPeriod.DAY, SELECTED_DATE);

    // then
    assertThat(intervals).hasSize(2);
    assertThat(intervals)
        .extracting(FocusIntervalStatisticsProjection::getStartedAt)
        .containsExactlyInAnyOrder(PERIOD_START.plusHours(1), PERIOD_START.plusHours(2));
    assertThat(history.getPreviousFocusSeconds()).isEqualTo(180);
    assertThat(history.getFocusSecondsBeforePeriod()).isEqualTo(180);
    assertThat(result.focusSeconds()).isEqualTo(180);
    assertThat(result.cumulativeFocusSeconds()).isEqualTo(360);
    assertThat(result.differenceSeconds()).isZero();
  }

  @Test
  @DisplayName("기간 밖에서 시작한 세션도 실제 구간이 겹치면 원본 시각을 조회하고 겹친 시간만 집계한다")
  void includesIntervalsFromSessionsStartedOutsideSelectedPeriod() {
    // given
    User user = persistUser();
    LocalDateTime originalStart = PERIOD_START.minusMinutes(10);
    LocalDateTime originalEnd = PERIOD_START.plusMinutes(20);
    persistInterval(
        user,
        FocusSessionStatus.STOPPED,
        FocusIntervalKind.FOCUS,
        originalStart,
        originalEnd,
        PERIOD_START.minusDays(2));
    persistInterval(
        user,
        FocusSessionStatus.COMPLETED,
        FocusIntervalKind.FOCUS,
        PERIOD_END.minusMinutes(10),
        PERIOD_END.plusMinutes(20),
        PERIOD_START.minusDays(3));
    entityManager.flush();
    entityManager.clear();

    // when
    List<FocusIntervalStatisticsProjection> intervals = findIntervals(user.getId());
    FocusStatisticsResult result =
        queryService().getFocusStatistics(user.getId(), FocusSessionPeriod.DAY, SELECTED_DATE);

    // then
    assertThat(intervals).hasSize(2);
    assertThat(intervals)
        .anySatisfy(
            interval -> {
              assertThat(interval.getStartedAt()).isEqualTo(originalStart);
              assertThat(interval.getEndedAt()).isEqualTo(originalEnd);
            });
    assertThat(result.focusSeconds()).isEqualTo(1800);
    assertThat(result.previousFocusSeconds()).isEqualTo(600);
    assertThat(result.cumulativeFocusSeconds()).isEqualTo(2400);
    assertThat(result.points().getFirst().focusSeconds()).isEqualTo(1200);
    assertThat(result.points().getLast().focusSeconds()).isEqualTo(600);
    assertPointTotals(result);
  }

  @Test
  @DisplayName("조회 시작에 끝나거나 조회 종료에 시작하는 구간은 겹침에서 제외하고 내부 경계 구간은 포함한다")
  void usesHalfOpenOverlapBoundaries() {
    // given
    User user = persistUser();
    persistInterval(
        user,
        FocusSessionStatus.COMPLETED,
        FocusIntervalKind.FOCUS,
        PERIOD_START.minusHours(1),
        PERIOD_START);
    persistInterval(
        user,
        FocusSessionStatus.COMPLETED,
        FocusIntervalKind.FOCUS,
        PERIOD_END,
        PERIOD_END.plusHours(1));
    persistInterval(
        user,
        FocusSessionStatus.COMPLETED,
        FocusIntervalKind.FOCUS,
        PERIOD_START,
        PERIOD_START.plusSeconds(1));
    persistInterval(
        user,
        FocusSessionStatus.STOPPED,
        FocusIntervalKind.FOCUS,
        PERIOD_END.minusSeconds(1),
        PERIOD_END);
    entityManager.flush();
    entityManager.clear();

    // when
    List<FocusIntervalStatisticsProjection> intervals = findIntervals(user.getId());
    FocusStatisticsResult result =
        queryService().getFocusStatistics(user.getId(), FocusSessionPeriod.DAY, SELECTED_DATE);

    // then
    assertThat(intervals).hasSize(2);
    assertThat(intervals)
        .extracting(FocusIntervalStatisticsProjection::getStartedAt)
        .containsExactlyInAnyOrder(PERIOD_START, PERIOD_END.minusSeconds(1));
    assertThat(result.focusSeconds()).isEqualTo(2);
    assertThat(result.previousFocusSeconds()).isEqualTo(3600);
    assertThat(result.cumulativeFocusSeconds()).isEqualTo(3602);
    assertPointTotals(result);
  }

  @Test
  @DisplayName("이전·현재·다음 기간을 가로지르는 마이크로초 구간은 SQL과 Java에서 같은 정수 초로 분할된다")
  void preservesFractionalSecondsAcrossDatabaseAndChartPartitions() {
    // given
    User user = persistUser();
    LocalDateTime originalStart = PREVIOUS_START.minusNanos(900_000_000);
    LocalDateTime originalEnd = PERIOD_END.plusNanos(900_000_000);
    persistInterval(
        user, FocusSessionStatus.COMPLETED, FocusIntervalKind.FOCUS, originalStart, originalEnd);
    entityManager.flush();
    entityManager.clear();

    // when
    FocusStatisticsHistoryProjection history = findHistory(user.getId());
    FocusQueryService service = queryService();
    FocusStatisticsResult previous =
        service.getFocusStatistics(
            user.getId(), FocusSessionPeriod.DAY, SELECTED_DATE.minusDays(1));
    FocusStatisticsResult current =
        service.getFocusStatistics(user.getId(), FocusSessionPeriod.DAY, SELECTED_DATE);
    FocusStatisticsResult next =
        service.getFocusStatistics(user.getId(), FocusSessionPeriod.DAY, SELECTED_DATE.plusDays(1));

    // then
    assertThat(history.getPreviousFocusSeconds()).isEqualTo(86400);
    assertThat(history.getFocusSecondsBeforePeriod()).isEqualTo(86400);
    assertThat(previous.focusSeconds()).isEqualTo(86400);
    assertThat(current.focusSeconds()).isEqualTo(86400);
    assertThat(current.cumulativeFocusSeconds()).isEqualTo(172800);
    assertThat(next.focusSeconds()).isEqualTo(1);
    assertThat(next.cumulativeFocusSeconds()).isEqualTo(172801);
    assertThat(previous.focusSeconds() + current.focusSeconds() + next.focusSeconds())
        .isEqualTo(Duration.between(originalStart, originalEnd).getSeconds());
    assertPointTotals(previous);
    assertPointTotals(current);
    assertPointTotals(next);
  }

  @Test
  @DisplayName("MySQL 마이크로초 저장값은 구간별 소수 초를 절삭하고 이전 기간 경계의 잔여 초를 보존한다")
  void usesStoredMicrosecondPrecisionWithoutCombiningIntervalRemainders() {
    // given
    User user = persistUser();
    persistInterval(
        user,
        FocusSessionStatus.COMPLETED,
        FocusIntervalKind.FOCUS,
        PREVIOUS_START.plusHours(1).plusNanos(1_000),
        PREVIOUS_START.plusHours(1).plusSeconds(1));
    persistInterval(
        user,
        FocusSessionStatus.COMPLETED,
        FocusIntervalKind.FOCUS,
        PREVIOUS_START.plusHours(2).plusNanos(1_000),
        PREVIOUS_START.plusHours(2).plusSeconds(1).plusNanos(2_000));
    persistInterval(
        user,
        FocusSessionStatus.STOPPED,
        FocusIntervalKind.FOCUS,
        PREVIOUS_START.minusNanos(1_000),
        PREVIOUS_START.plusNanos(999_999_000));
    persistInterval(
        user,
        FocusSessionStatus.COMPLETED,
        FocusIntervalKind.FOCUS,
        PREVIOUS_START.plusHours(3),
        PREVIOUS_START.plusHours(3).plusNanos(600_000_000));
    persistInterval(
        user,
        FocusSessionStatus.COMPLETED,
        FocusIntervalKind.FOCUS,
        PREVIOUS_START.plusHours(4),
        PREVIOUS_START.plusHours(4).plusNanos(600_000_000));
    entityManager.flush();
    entityManager.clear();

    // when
    FocusStatisticsHistoryProjection history = findHistory(user.getId());
    FocusStatisticsResult previous =
        queryService()
            .getFocusStatistics(user.getId(), FocusSessionPeriod.DAY, SELECTED_DATE.minusDays(1));

    // then
    assertThat(history.getPreviousFocusSeconds()).isEqualTo(2);
    assertThat(history.getFocusSecondsBeforePeriod()).isEqualTo(2);
    assertThat(previous.focusSeconds()).isEqualTo(2);
    assertThat(previous.points().get(0).focusSeconds()).isEqualTo(1);
    assertThat(previous.points().get(1).focusSeconds()).isZero();
    assertThat(previous.points().get(2).focusSeconds()).isEqualTo(1);
    assertPointTotals(previous);
  }

  @Test
  @DisplayName("직전 기간보다 오래된 기록은 누적에만 더하고 현재·미래 기록은 과거 집계에서 제외한다")
  void separatesLifetimeHistoryFromPreviousPeriodAndFutureRecords() {
    // given
    User user = persistUser();
    persistInterval(
        user,
        FocusSessionStatus.COMPLETED,
        FocusIntervalKind.FOCUS,
        PREVIOUS_START.minusDays(10),
        PREVIOUS_START.minusDays(10).plusHours(1));
    persistInterval(
        user,
        FocusSessionStatus.COMPLETED,
        FocusIntervalKind.FOCUS,
        PREVIOUS_START.plusHours(1),
        PREVIOUS_START.plusHours(1).plusMinutes(30));
    persistInterval(
        user,
        FocusSessionStatus.COMPLETED,
        FocusIntervalKind.FOCUS,
        PERIOD_START,
        PERIOD_START.plusHours(2));
    persistInterval(
        user,
        FocusSessionStatus.COMPLETED,
        FocusIntervalKind.FOCUS,
        PERIOD_END.plusDays(1),
        PERIOD_END.plusDays(1).plusHours(3));
    entityManager.flush();
    entityManager.clear();

    // when
    FocusStatisticsHistoryProjection history = findHistory(user.getId());
    FocusStatisticsResult result =
        queryService().getFocusStatistics(user.getId(), FocusSessionPeriod.DAY, SELECTED_DATE);

    // then
    assertThat(history.getPreviousFocusSeconds()).isEqualTo(1800);
    assertThat(history.getFocusSecondsBeforePeriod()).isEqualTo(5400);
    assertThat(result.focusSeconds()).isEqualTo(7200);
    assertThat(result.cumulativeFocusSeconds()).isEqualTo(12600);
  }

  @Test
  @DisplayName("MySQL 집계 프로젝션은 int 범위를 넘는 누적 집중 시간을 long으로 반환한다")
  void returnsLargeNativeAggregateAsLong() {
    // given
    User user = persistUser();
    LocalDateTime startedAt = LocalDateTime.of(1950, 1, 1, 0, 0);
    LocalDateTime endedAt = LocalDateTime.of(2026, 1, 1, 0, 0);
    long expectedSeconds = Duration.between(startedAt, endedAt).getSeconds();
    persistInterval(
        user, FocusSessionStatus.COMPLETED, FocusIntervalKind.FOCUS, startedAt, endedAt);
    entityManager.flush();
    entityManager.clear();

    // when
    FocusStatisticsHistoryProjection history = findHistory(user.getId());

    // then
    assertThat(expectedSeconds).isGreaterThan(Integer.MAX_VALUE);
    assertThat(history.getPreviousFocusSeconds()).isZero();
    assertThat(history.getFocusSecondsBeforePeriod()).isEqualTo(expectedSeconds);
  }

  @Test
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  @DisplayName("두 조회 사이에 세션 종료가 커밋되어도 읽기 전용 반복 읽기 트랜잭션은 동일 스냅샷을 유지한다")
  void keepsOneSnapshotWhenSessionTerminatesBetweenStatisticsQueries() {
    // given
    TransactionTemplate writeTransaction = new TransactionTemplate(transactionManager);
    writeTransaction.setPropagationBehavior(TransactionTemplate.PROPAGATION_REQUIRES_NEW);
    SnapshotFixture fixture =
        writeTransaction.execute(
            status -> {
              User user = persistUser();
              FocusSession session =
                  persistInterval(
                      user,
                      FocusSessionStatus.FOCUSING,
                      FocusIntervalKind.FOCUS,
                      PREVIOUS_START.plusHours(1),
                      PREVIOUS_START.plusHours(2));
              entityManager.flush();
              return new SnapshotFixture(user.getId(), session.getId());
            });
    assertThat(fixture).isNotNull();
    FocusIntervalRepository observedRepository =
        mock(FocusIntervalRepository.class, delegatesTo(focusIntervalRepository));
    doAnswer(
            invocation -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
              assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
              assertThat(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                  .isEqualTo(Connection.TRANSACTION_REPEATABLE_READ);
              List<FocusIntervalStatisticsProjection> intervals = findIntervals(fixture.userId());
              writeTransaction.executeWithoutResult(
                  status ->
                      focusSessionRepository.updateStatus(
                          fixture.sessionId(), FocusSessionStatus.COMPLETED, PERIOD_START));
              return intervals;
            })
        .when(observedRepository)
        .findStatisticsIntervals(
            eq(fixture.userId()),
            anyCollection(),
            eq(FocusIntervalKind.FOCUS),
            eq(PERIOD_START),
            eq(PERIOD_END));
    FocusQueryService transactionalService = transactionalQueryService(observedRepository);

    try {
      // when
      FocusStatisticsResult result =
          transactionalService.getFocusStatistics(
              fixture.userId(), FocusSessionPeriod.DAY, SELECTED_DATE);

      // then
      assertThat(result.hasRecords()).isFalse();
      assertThat(result.focusSeconds()).isZero();
      assertThat(result.previousFocusSeconds()).isZero();
      assertThat(result.cumulativeFocusSeconds()).isZero();
      FocusStatisticsHistoryProjection committedHistory =
          writeTransaction.execute(status -> findHistory(fixture.userId()));
      assertThat(committedHistory).isNotNull();
      assertThat(committedHistory.getPreviousFocusSeconds()).isEqualTo(3600);
      assertThat(committedHistory.getFocusSecondsBeforePeriod()).isEqualTo(3600);
    } finally {
      writeTransaction.executeWithoutResult(
          status -> {
            List<String> sessionIds = List.of(fixture.sessionId());
            focusIntervalRepository.deleteAllBySessionIds(sessionIds);
            focusRoundRepository.deleteAllBySessionIds(sessionIds);
            focusSessionRepository.deleteAllByUserId(fixture.userId());
            userRepository.deleteById(fixture.userId());
          });
    }
  }

  private User persistUser() {
    User user = new User(PREVIOUS_START.minusDays(1));
    entityManager.persist(user);
    return user;
  }

  private void persistFilteredDay(User user, User otherUser, LocalDateTime dayStart) {
    persistInterval(
        user,
        FocusSessionStatus.COMPLETED,
        FocusIntervalKind.FOCUS,
        dayStart.plusHours(1),
        dayStart.plusHours(1).plusSeconds(60));
    persistInterval(
        user,
        FocusSessionStatus.STOPPED,
        FocusIntervalKind.FOCUS,
        dayStart.plusHours(2),
        dayStart.plusHours(2).plusSeconds(120));
    persistInterval(
        otherUser,
        FocusSessionStatus.COMPLETED,
        FocusIntervalKind.FOCUS,
        dayStart.plusHours(3),
        dayStart.plusHours(4));
    for (FocusSessionStatus status :
        List.of(
            FocusSessionStatus.FOCUSING,
            FocusSessionStatus.RESTING,
            FocusSessionStatus.PAUSED,
            FocusSessionStatus.AWAITING_EXTENSION)) {
      persistInterval(
          user, status, FocusIntervalKind.FOCUS, dayStart.plusHours(4), dayStart.plusHours(5));
    }
    persistInterval(
        user,
        FocusSessionStatus.COMPLETED,
        FocusIntervalKind.BREAK,
        dayStart.plusHours(5),
        dayStart.plusHours(6));
    persistInterval(
        user,
        FocusSessionStatus.STOPPED,
        FocusIntervalKind.PAUSE,
        dayStart.plusHours(6),
        dayStart.plusHours(7));
    persistInterval(
        user, FocusSessionStatus.COMPLETED, FocusIntervalKind.FOCUS, dayStart.plusHours(8), null);
    persistInterval(
        user,
        FocusSessionStatus.COMPLETED,
        FocusIntervalKind.FOCUS,
        dayStart.plusHours(9),
        dayStart.plusHours(9));
  }

  private FocusSession persistInterval(
      User user,
      FocusSessionStatus status,
      FocusIntervalKind kind,
      LocalDateTime startedAt,
      LocalDateTime endedAt) {
    return persistInterval(user, status, kind, startedAt, endedAt, startedAt);
  }

  private FocusSession persistInterval(
      User user,
      FocusSessionStatus status,
      FocusIntervalKind kind,
      LocalDateTime startedAt,
      LocalDateTime endedAt,
      LocalDateTime sessionStartedAt) {
    String sessionId = "session_" + UUID.randomUUID().toString().replace("-", "");
    FocusSession session =
        new FocusSession(sessionId, user.getId(), null, 1, 1500, 300, sessionStartedAt);
    ReflectionTestUtils.setField(session, "status", status);
    ReflectionTestUtils.setField(session, "updatedAt", endedAt != null ? endedAt : startedAt);
    entityManager.persist(session);
    FocusRound round = new FocusRound(sessionId, 1, 1500, 300, startedAt);
    entityManager.persist(round);
    FocusInterval interval = new FocusInterval(round.getId(), kind, startedAt);
    ReflectionTestUtils.setField(interval, "endedAt", endedAt);
    entityManager.persist(interval);
    return session;
  }

  private List<FocusIntervalStatisticsProjection> findIntervals(String userId) {
    return focusIntervalRepository.findStatisticsIntervals(
        userId, TERMINAL_STATUSES, FocusIntervalKind.FOCUS, PERIOD_START, PERIOD_END);
  }

  private FocusStatisticsHistoryProjection findHistory(String userId) {
    return focusIntervalRepository.findStatisticsHistory(
        userId, TERMINAL_STATUS_NAMES, "FOCUS", PREVIOUS_START, PERIOD_START);
  }

  private FocusQueryService queryService() {
    return new FocusQueryService(
        focusSessionRepository, focusRoundRepository, focusIntervalRepository, FIXED_CLOCK);
  }

  private FocusQueryService transactionalQueryService(FocusIntervalRepository intervalRepository) {
    FocusQueryService target =
        new FocusQueryService(
            focusSessionRepository, focusRoundRepository, intervalRepository, FIXED_CLOCK);
    TransactionInterceptor interceptor = new TransactionInterceptor();
    interceptor.setTransactionManager(transactionManager);
    interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
    ProxyFactory proxyFactory = new ProxyFactory();
    proxyFactory.setTarget(target);
    proxyFactory.setProxyTargetClass(true);
    proxyFactory.addAdvice(interceptor);
    return (FocusQueryService) proxyFactory.getProxy();
  }

  private void assertPointTotals(FocusStatisticsResult result) {
    assertThat(result.points().stream().mapToLong(ChartPointResult::focusSeconds).sum())
        .isEqualTo(result.focusSeconds());
  }

  private record SnapshotFixture(String userId, String sessionId) {}
}
