package com.tomo.qa.focus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomo.common.auth.token.AccessTokenProvider;
import com.tomo.focus.entity.FocusInterval;
import com.tomo.focus.entity.FocusIntervalKind;
import com.tomo.focus.entity.FocusRound;
import com.tomo.focus.entity.FocusSession;
import com.tomo.focus.entity.FocusSessionStatus;
import com.tomo.focus.repository.FocusIntervalRepository;
import com.tomo.focus.repository.FocusRoundRepository;
import com.tomo.focus.repository.FocusSessionRepository;
import com.tomo.focus.service.FocusSessionOutboxClaimService;
import com.tomo.focus.service.FocusSessionOutboxClaimService.FocusSessionOutboxClaim;
import com.tomo.focus.service.FocusSessionOutboxDeliveryService;
import com.tomo.focus.service.FocusSessionOutboxPublisher;
import com.tomo.focus.service.FocusSessionOutboxScheduler;
import com.tomo.focus.service.FocusSessionRecoveryScheduler;
import com.tomo.focus.service.FocusStatusCommandService;
import com.tomo.notification.service.NotificationScheduler;
import com.tomo.user.entity.LoginSession;
import com.tomo.user.entity.User;
import com.tomo.user.repository.LoginSessionRepository;
import com.tomo.user.repository.UserRepository;
import com.tomo.user.service.ProfileImageCleanupScheduler;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(properties = "spring.datasource.url=jdbc:tc:mysql:8.4.6:///tomo_statistics_qa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FocusStatisticsQaIntegrationTest.ClockConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers
@MockitoBean(
    types = {
      RedissonClient.class,
      FocusSessionRecoveryScheduler.class,
      FocusSessionOutboxScheduler.class,
      NotificationScheduler.class,
      ProfileImageCleanupScheduler.class
    })
class FocusStatisticsQaIntegrationTest {
  private static final String PATH = "/api/v1/statistics/focus";
  private static final String SESSION_PATH = "/api/v1/focus-sessions";
  private static final String RECOVERY_DEADLINES = "focus:recovery:deadlines";
  private static final String DISCONNECT_DEADLINES = "focus:disconnect:deadlines";
  private static final ZoneId KST = ZoneId.of("Asia/Seoul");
  private static final LocalDate TODAY = LocalDate.of(2026, 10, 13);
  private static final Instant NOW = Instant.parse("2026-10-12T23:30:00Z");
  private static final List<String> WEEK_LABELS = List.of("월", "화", "수", "목", "금", "토", "일");

  @Container
  @SuppressWarnings("resource")
  private static final GenericContainer<?> REDIS =
      new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine")).withExposedPorts(6379);

  @Autowired private MockMvc mockMvc;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private AccessTokenProvider accessTokenProvider;
  @Autowired private UserRepository userRepository;
  @Autowired private LoginSessionRepository loginSessionRepository;
  @Autowired private FocusSessionRepository focusSessionRepository;
  @Autowired private FocusRoundRepository focusRoundRepository;
  @Autowired private FocusIntervalRepository focusIntervalRepository;
  @Autowired private FocusStatusCommandService focusStatusCommandService;
  @Autowired private FocusSessionOutboxPublisher outboxPublisher;
  @Autowired private FocusSessionOutboxClaimService claimService;
  @Autowired private FocusSessionOutboxDeliveryService deliveryService;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private StringRedisTemplate redisTemplate;
  @Autowired private QaClock clock;

  private final List<String> createdUserIds = new ArrayList<>();

  @DynamicPropertySource
  static void redisProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.data.redis.host", REDIS::getHost);
    registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
  }

  @BeforeEach
  void setUp() {
    clock.set(NOW);
  }

  @AfterEach
  void cleanup() {
    for (String userId : createdUserIds) {
      List<String> sessionIds =
          jdbcTemplate.queryForList(
              "SELECT session_id FROM focus_sessions WHERE users_id = ?", String.class, userId);
      for (String sessionId : sessionIds) {
        redisTemplate.delete(List.of(hashKey(sessionId), versionKey(sessionId)));
        redisTemplate.opsForZSet().remove(RECOVERY_DEADLINES, sessionId);
        redisTemplate.opsForZSet().remove(DISCONNECT_DEADLINES, sessionId);
      }
      jdbcTemplate.update(
          "DELETE FROM focus_session_outbox WHERE session_id IN "
              + "(SELECT session_id FROM focus_sessions WHERE users_id = ?)",
          userId);
      jdbcTemplate.update(
          "DELETE FROM focus_intervals WHERE round_id IN "
              + "(SELECT r.round_id FROM focus_rounds r JOIN focus_sessions s "
              + "ON r.session_id = s.session_id WHERE s.users_id = ?)",
          userId);
      jdbcTemplate.update(
          "DELETE FROM focus_rounds WHERE session_id IN "
              + "(SELECT session_id FROM focus_sessions WHERE users_id = ?)",
          userId);
      jdbcTemplate.update("DELETE FROM focus_sessions WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM login_sessions WHERE users_id = ?", userId);
      jdbcTemplate.update("DELETE FROM users WHERE users_id = ?", userId);
    }
    createdUserIds.clear();
  }

  @Test
  @DisplayName("BE-28-1: 주간 통계는 월~일 7점과 본인의 순공시간 12600초·평균 1800초·직전 주·누적을 반환한다")
  void be281ReturnsWeeklyStatistics() throws Exception {
    // given
    TestAccount account = createStatisticsFixture();

    // when
    JsonNode data = requestStatistics(account, "WEEK", TODAY);

    // then
    assertStatistics(
        data,
        "WEEK",
        TODAY.minusDays(1),
        TODAY.plusDays(5),
        12600,
        9000,
        25200,
        Map.of(0, 7200L, 1, 5400L));
  }

  @Test
  @DisplayName("BE-28-1: 일간 통계는 시간별 24점·평균 필드 생략·이전 일 대비 음수 증감을 반환한다")
  void be281ReturnsDailyStatistics() throws Exception {
    // given
    TestAccount account = createStatisticsFixture();

    // when
    JsonNode data = requestStatistics(account, "DAY", TODAY);

    // then
    assertStatistics(data, "DAY", TODAY, TODAY, 5400, 7200, 25200, Map.of(6, 1800L, 7, 3600L));
  }

  @Test
  @DisplayName("BE-28-1: 월간 통계는 전체 날짜와 이전 달·누적을 집계하고 31일 기준 평균을 반환한다")
  void be281ReturnsMonthlyStatistics() throws Exception {
    // given
    TestAccount account = createStatisticsFixture();

    // when
    JsonNode data = requestStatistics(account, "MONTH", TODAY);

    // then
    assertStatistics(
        data,
        "MONTH",
        TODAY.withDayOfMonth(1),
        TODAY.withDayOfMonth(31),
        21600,
        3600,
        25200,
        Map.of(4, 9000L, 11, 7200L, 12, 5400L));
  }

  @Test
  @DisplayName("BE-28-1: 선택 날짜에 확정 기록이 없으면 24개 0초 구간과 이전 기록·누적은 유지한다")
  void be281ReturnsEmptySelectedDayWithHistory() throws Exception {
    // given
    TestAccount account = createStatisticsFixture();
    LocalDate date = TODAY.plusDays(1);

    // when
    JsonNode data = requestStatistics(account, "DAY", date);

    // then
    assertStatistics(data, "DAY", date, date, 0, 5400, 25200, Map.of());
  }

  @Test
  @DisplayName("BE-28-1: date 생략 시 UTC와 다른 한국 날짜를 DAY·WEEK·MONTH의 기준일로 사용한다")
  void be281DefaultsToKstToday() throws Exception {
    // given
    TestAccount account = createStatisticsFixture();

    // when
    JsonNode daily = requestStatistics(account, "DAY", null);
    JsonNode weekly = requestStatistics(account, "WEEK", null);
    JsonNode monthly = requestStatistics(account, "MONTH", null);

    // then
    assertStatistics(daily, "DAY", TODAY, TODAY, 5400, 7200, 25200, Map.of(6, 1800L, 7, 3600L));
    assertStatistics(
        weekly,
        "WEEK",
        TODAY.minusDays(1),
        TODAY.plusDays(5),
        12600,
        9000,
        25200,
        Map.of(0, 7200L, 1, 5400L));
    assertStatistics(
        monthly,
        "MONTH",
        TODAY.withDayOfMonth(1),
        TODAY.withDayOfMonth(31),
        21600,
        3600,
        25200,
        Map.of(4, 9000L, 11, 7200L, 12, 5400L));
  }

  @Test
  @DisplayName("BE-28-2: 실제 집중·휴식·정지·연장·완료 후 순공 600초만 집계하고 활성 300초와 타 사용자 900초는 제외한다")
  void be282AggregatesCompletedLifecycleAndExcludesOtherTime() throws Exception {
    // given
    Instant start = kst(TODAY, 6, 0).toInstant(ZoneOffset.UTC);
    clock.set(start);
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(TODAY, 5, 0), 900);
    String sessionId = startSession(accountA, 3, 2, 2);
    pollUntil(accountA, start.plusSeconds(60));
    changeStatus(accountA, sessionId, "PAUSE");
    pollUntil(accountA, start.plusSeconds(240));
    changeStatus(accountA, sessionId, "RESUME");
    pollUntil(accountA, start.plusSeconds(360));
    assertSessionStatus(sessionId, "RESTING");
    pollUntil(accountA, start.plusSeconds(480));
    assertSessionStatus(sessionId, "FOCUSING");
    pollUntil(accountA, start.plusSeconds(660));
    assertSessionStatus(sessionId, "AWAITING_EXTENSION");
    assertStatistics(
        requestStatistics(accountA, "DAY", TODAY), "DAY", TODAY, TODAY, 0, 0, 0, Map.of());
    pollUntil(accountA, start.plusSeconds(900));
    extendSession(accountA, sessionId, 4);
    pollUntil(accountA, start.plusSeconds(1140));
    assertSessionStatus(sessionId, "AWAITING_EXTENSION");

    drainOutbox();
    assertRedisMatchesDatabase();

    changeStatus(accountA, sessionId, "COMPLETE");
    String activeId = startSession(accountA, 5, 2, 2);
    pollUntil(accountA, start.plusSeconds(1440));
    assertSessionStatus(activeId, "RESTING");
    assertSessionStatus(sessionId, "COMPLETED");

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM focus_session_outbox WHERE session_id = ? "
                    + "AND event_type = 'DELETE_SESSION' AND status = 'PENDING'",
                Integer.class,
                sessionId))
        .isEqualTo(1);
    assertThat(redisTemplate.opsForHash().entries(hashKey(sessionId)))
        .containsEntry("users_id", accountA.userId());

    Map<String, Object> beforeSynchronization = snapshot();

    // when
    JsonNode beforeSync =
        performStatistics(
            get(PATH)
                .param("period", "DAY")
                .param("date", TODAY.toString())
                .header(HttpHeaders.AUTHORIZATION, bearer(accountA)));
    Map<String, Object> afterQuery = snapshot();

    JsonNode completed = requestStatistics(accountA, "DAY", TODAY);
    JsonNode other = requestStatistics(accountB, "DAY", TODAY);

    // then
    assertThat(afterQuery).isEqualTo(beforeSynchronization);
    assertThat(beforeSync).isEqualTo(completed);
    assertSessionStatus(sessionId, "COMPLETED");
    assertStatistics(completed, "DAY", TODAY, TODAY, 600, 0, 600, Map.of(6, 600L));
    assertStatistics(other, "DAY", TODAY, TODAY, 900, 0, 900, Map.of(5, 900L));
    assertThat(intervalSeconds(sessionId, "FOCUS")).isEqualTo(600);
    assertThat(intervalSeconds(sessionId, "BREAK")).isEqualTo(120);
    assertThat(intervalSeconds(sessionId, "PAUSE")).isEqualTo(180);
    assertThat(intervalSeconds(activeId, "FOCUS")).isEqualTo(300);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT TIMESTAMPDIFF(SECOND, MAX(CASE WHEN i.ended_at <= ? "
                    + "THEN i.ended_at END), MIN(CASE WHEN i.started_at >= ? "
                    + "THEN i.started_at END)) FROM focus_intervals i "
                    + "JOIN focus_rounds r ON r.round_id = i.round_id "
                    + "WHERE r.session_id = ?",
                Long.class,
                utc(start.plusSeconds(660)),
                utc(start.plusSeconds(900)),
                sessionId))
        .isEqualTo(240L);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM focus_rounds WHERE session_id = ?", Integer.class, sessionId))
        .isEqualTo(2);
  }

  @Test
  @DisplayName("BE-28-2: STOPPED 미완료 회차는 계획시간이 아니라 중단 전 실제 집중 50초만 집계한다")
  void be282IncludesActualStoppedFocus() throws Exception {
    // given
    Instant start = kst(TODAY, 6, 0).toInstant(ZoneOffset.UTC);
    clock.set(start);
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(TODAY, 5, 0), 900);
    String sessionId = startSession(accountA, 25, 5, 2);
    pollUntil(accountA, start.plusSeconds(20));
    changeStatus(accountA, sessionId, "PAUSE");
    pollUntil(accountA, start.plusSeconds(40));
    changeStatus(accountA, sessionId, "RESUME");
    pollUntil(accountA, start.plusSeconds(70));
    changeStatus(accountA, sessionId, "STOP");

    // when
    JsonNode data = requestStatistics(accountA, "DAY", TODAY);

    // then
    assertSessionStatus(sessionId, "STOPPED");
    assertStatistics(data, "DAY", TODAY, TODAY, 50, 0, 50, Map.of(6, 50L));
    assertThat(intervalSeconds(sessionId, "FOCUS")).isEqualTo(50);
    assertThat(intervalSeconds(sessionId, "PAUSE")).isEqualTo(20);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM focus_rounds WHERE session_id = ? "
                    + "AND focus_completed_at IS NOT NULL",
                Integer.class,
                sessionId))
        .isZero();
  }

  @Test
  @DisplayName("BE-28-2: 활성 4상태에서 이미 닫힌 FOCUS 구간도 확정 통계에 포함하지 않는다")
  void be282ExcludesAllActiveStatuses() throws Exception {
    clock.set(kst(TODAY, 0, 5).plusSeconds(30).toInstant(ZoneOffset.UTC));
    for (FocusSessionStatus status :
        List.of(
            FocusSessionStatus.FOCUSING, FocusSessionStatus.RESTING,
            FocusSessionStatus.PAUSED, FocusSessionStatus.AWAITING_EXTENSION)) {
      // given
      TestAccount accountA = createActiveAccount();
      TestAccount accountB = createActiveAccount();
      seedFocus(accountA, FocusSessionStatus.STOPPED, kst(TODAY.minusDays(1), 7, 0), 60);
      seedFocus(accountA, status, kst(TODAY.minusDays(1), 23, 55), 600);
      seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(TODAY.minusDays(1), 23, 50), 900);

      // when
      JsonNode data = requestStatistics(accountA, "DAY", TODAY);

      // then
      assertStatistics(data, "DAY", TODAY, TODAY, 0, 60, 60, Map.of());
    }
  }

  @Test
  @DisplayName("BE-28-2: 종료 세션에 남은 열린 구간·0초 구간은 현재·과거·누적 집계에서 제외한다")
  void be282ExcludesOpenAndZeroIntervals() throws Exception {
    // given
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();
    LocalDate previous = TODAY.minusDays(1);
    seedFocus(accountA, FocusSessionStatus.STOPPED, kst(previous, 5, 0), 60);
    seedFocus(accountA, FocusSessionStatus.COMPLETED, kst(TODAY, 5, 0), 120);
    for (LocalDate date : List.of(previous, TODAY)) {
      LocalDateTime zero = kst(date, 6, 0);
      seedInterval(accountA, FocusSessionStatus.COMPLETED, zero, zero);
      seedInterval(accountA, FocusSessionStatus.STOPPED, kst(date, 7, 0), null);
    }
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(TODAY, 5, 0), 900);

    // when
    JsonNode data = requestStatistics(accountA, "DAY", TODAY);

    // then
    assertStatistics(data, "DAY", TODAY, TODAY, 120, 60, 180, Map.of(5, 120L));
  }

  @Test
  @DisplayName("BE-28-2: 복구 기한 만료 정산은 마지막 정상 접속 이후 300초를 제외하고 실제 집중 90초만 집계한다")
  void be282IncludesOnlyConfirmedRecoveryCutoff() throws Exception {
    // given
    Instant start = kst(TODAY, 6, 0).toInstant(ZoneOffset.UTC);
    clock.set(start);
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(TODAY, 5, 0), 900);
    String sessionId = startSession(accountA, 25, 5, 1);
    pollUntil(accountA, start.plusSeconds(90));
    clock.set(start.plusSeconds(390));
    JsonNode before = requestStatistics(accountA, "DAY", TODAY);

    // when
    boolean expired =
        focusStatusCommandService.expireIfRecoveryDeadlinePassed(accountA.userId(), sessionId);
    JsonNode after = requestStatistics(accountA, "DAY", TODAY);

    // then
    assertThat(expired).isTrue();
    assertSessionStatus(sessionId, "STOPPED");
    assertStatistics(before, "DAY", TODAY, TODAY, 0, 0, 0, Map.of());
    assertStatistics(after, "DAY", TODAY, TODAY, 90, 0, 90, Map.of(6, 90L));
    assertThat(intervalSeconds(sessionId, "FOCUS")).isEqualTo(90);
    LocalDateTime settledAt =
        jdbcTemplate.queryForObject(
            "SELECT MAX(i.ended_at) FROM focus_intervals i JOIN focus_rounds r "
                + "ON r.round_id = i.round_id WHERE r.session_id = ?",
            (rs, rowNum) -> rs.getObject(1, LocalDateTime.class),
            sessionId);
    assertThat(settledAt).isEqualTo(utc(start.plusSeconds(90)));
  }

  @Test
  @DisplayName("BE-EDGE-38: KST 자정·정시·정확한 시작과 종료 경계에서 집중 구간을 누락 또는 중복 없이 분배한다")
  void beEdge38SplitsKstDayAndHourBoundaries() throws Exception {
    // given
    clock.set(NOW.plusSeconds(86400));
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();
    LocalDate previous = TODAY.minusDays(1);
    LocalDate next = TODAY.plusDays(1);
    seedFocus(accountA, FocusSessionStatus.COMPLETED, kst(previous, 23, 50), 1200);
    seedFocus(accountA, FocusSessionStatus.STOPPED, kst(TODAY, 5, 50), 1200);
    seedFocus(accountA, FocusSessionStatus.COMPLETED, kst(TODAY, 23, 59), 60);
    seedFocus(accountA, FocusSessionStatus.STOPPED, kst(next, 0, 0), 60);
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(TODAY, 7, 0), 900);

    // when
    JsonNode previousDay = requestStatistics(accountA, "DAY", previous);
    JsonNode selectedDay = requestStatistics(accountA, "DAY", TODAY);
    JsonNode nextDay = requestStatistics(accountA, "DAY", next);

    // then
    assertStatistics(previousDay, "DAY", previous, previous, 600, 0, 600, Map.of(23, 600L));
    assertStatistics(
        selectedDay,
        "DAY",
        TODAY,
        TODAY,
        1860,
        600,
        2460,
        Map.of(0, 600L, 5, 600L, 6, 600L, 23, 60L));
    assertStatistics(nextDay, "DAY", next, next, 60, 1860, 2520, Map.of(0, 60L));
  }

  @Test
  @DisplayName("BE-EDGE-38: 자정을 넘긴 실제 정지·휴식·연장 대기와 활성 회차를 제외하고 확정 집중 180초를 분배한다")
  void beEdge38AggregatesLifecycleAcrossMidnight() throws Exception {
    // given
    LocalDate previous = TODAY.minusDays(1);
    Instant start = kst(previous, 23, 59).plusSeconds(30).toInstant(ZoneOffset.UTC);
    clock.set(start);
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(previous, 23, 40), 900);
    String sessionId = startSession(accountA, 1, 1, 2);
    pollUntil(accountA, start.plusSeconds(20));
    changeStatus(accountA, sessionId, "PAUSE");
    pollUntil(accountA, start.plusSeconds(40));
    changeStatus(accountA, sessionId, "RESUME");
    pollUntil(accountA, start.plusSeconds(200));
    assertSessionStatus(sessionId, "AWAITING_EXTENSION");
    pollUntil(accountA, start.plusSeconds(220));
    extendSession(accountA, sessionId, 1);
    pollUntil(accountA, start.plusSeconds(280));
    changeStatus(accountA, sessionId, "COMPLETE");
    String activeId = startSession(accountA, 1, 1, 2);
    pollUntil(accountA, start.plusSeconds(340));
    assertSessionStatus(activeId, "RESTING");
    seedFocus(accountB, FocusSessionStatus.STOPPED, kst(TODAY, 0, 0), 60);

    // when
    JsonNode before = requestStatistics(accountA, "DAY", previous);
    JsonNode after = requestStatistics(accountA, "DAY", TODAY);
    JsonNode weekly = requestStatistics(accountA, "WEEK", TODAY);

    // then
    assertStatistics(before, "DAY", previous, previous, 20, 0, 20, Map.of(23, 20L));
    assertStatistics(after, "DAY", TODAY, TODAY, 160, 20, 180, Map.of(0, 160L));
    assertStatistics(
        weekly, "WEEK", previous, TODAY.plusDays(5), 180, 0, 180, Map.of(0, 20L, 1, 160L));
    assertThat(intervalSeconds(sessionId, "FOCUS")).isEqualTo(180);
    assertThat(intervalSeconds(sessionId, "BREAK")).isEqualTo(60);
    assertThat(intervalSeconds(sessionId, "PAUSE")).isEqualTo(20);
    assertThat(intervalSeconds(activeId, "FOCUS")).isEqualTo(60);
  }

  @Test
  @DisplayName("BE-EDGE-38: 일요일·월요일 및 연도 경계의 주간 통계는 월~일과 직전 주를 기준으로 집계한다")
  void beEdge38SplitsWeekAcrossYear() throws Exception {
    // given
    clock.set(Instant.parse("2027-01-04T00:00:00Z"));
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();
    LocalDate start = LocalDate.of(2026, 12, 28);
    seedFocus(accountA, FocusSessionStatus.COMPLETED, kst(start.minusDays(7), 8, 0), 60);
    seedFocus(accountA, FocusSessionStatus.COMPLETED, kst(start.minusDays(1), 23, 50), 1200);
    seedFocus(accountA, FocusSessionStatus.STOPPED, kst(start.plusDays(3), 23, 50), 1200);
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(start, 7, 0), 900);

    // when
    JsonNode data = requestStatistics(accountA, "WEEK", LocalDate.of(2027, 1, 1));

    // then
    assertStatistics(
        data, "WEEK", start, start.plusDays(6), 1800, 660, 2460, Map.of(0, 600L, 3, 600L, 4, 600L));
  }

  @Test
  @DisplayName("BE-EDGE-38: 평년·윤년 2월과 30·31일 월의 전체 날짜를 반환하고 평균의 분모로 사용한다")
  void beEdge38UsesEveryCalendarDateOfMonth() throws Exception {
    clock.set(Instant.parse("2028-04-01T00:00:00Z"));
    for (LocalDate start :
        List.of(
            LocalDate.of(2026, 2, 1), LocalDate.of(2028, 2, 1),
            LocalDate.of(2026, 4, 1), LocalDate.of(2026, 10, 1))) {
      // given
      TestAccount accountA = createActiveAccount();
      TestAccount accountB = createActiveAccount();
      LocalDate end = start.withDayOfMonth(start.lengthOfMonth());
      seedFocus(accountA, FocusSessionStatus.COMPLETED, kst(start, 8, 0), 61);
      seedFocus(accountA, FocusSessionStatus.STOPPED, kst(end, 8, 0), 60);
      seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(start, 8, 0), 900);

      // when
      JsonNode data = requestStatistics(accountA, "MONTH", end);

      // then
      assertStatistics(
          data, "MONTH", start, end, 121, 0, 121, Map.of(0, 61L, start.lengthOfMonth() - 1, 60L));
    }
  }

  @Test
  @DisplayName("BE-EDGE-38: 월말·연말을 가로지르는 순공시간을 분리하고 직전 달 전체를 비교한다")
  void beEdge38SplitsMonthAcrossYear() throws Exception {
    // given
    clock.set(Instant.parse("2027-02-01T00:00:00Z"));
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();
    LocalDate december = LocalDate.of(2026, 12, 1);
    LocalDate january = LocalDate.of(2027, 1, 1);
    seedFocus(accountA, FocusSessionStatus.COMPLETED, kst(december, 7, 0), 60);
    seedFocus(accountA, FocusSessionStatus.STOPPED, kst(january.minusDays(1), 23, 50), 1200);
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(january, 7, 0), 900);

    // when
    JsonNode before = requestStatistics(accountA, "MONTH", december);
    JsonNode after = requestStatistics(accountA, "MONTH", january);

    // then
    assertStatistics(
        before, "MONTH", december, january.minusDays(1), 660, 0, 660, Map.of(0, 60L, 30, 600L));
    assertStatistics(
        after,
        "MONTH",
        january,
        january.plusMonths(1).minusDays(1),
        600,
        660,
        1260,
        Map.of(0, 600L));
  }

  @Test
  @DisplayName("BE-EDGE-38: 주간 평균은 미기록·미래 날짜를 포함한 7일로 나누고 이전 0·동일·감소 비교를 반환한다")
  void beEdge38ReturnsAverageAndSignedComparison() throws Exception {
    // given
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();
    LocalDate monday = TODAY.minusDays(1);
    seedFocus(accountA, FocusSessionStatus.COMPLETED, kst(monday.minusDays(7), 7, 0), 601);
    seedFocus(accountA, FocusSessionStatus.STOPPED, kst(monday, 7, 0), 601);
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(monday, 7, 0), 900);

    // when
    JsonNode first = requestStatistics(accountA, "WEEK", monday.minusDays(7));
    JsonNode equal = requestStatistics(accountA, "WEEK", TODAY);
    JsonNode empty = requestStatistics(accountA, "WEEK", monday.plusDays(7));

    // then
    assertStatistics(
        first, "WEEK", monday.minusDays(7), monday.minusDays(1), 601, 0, 601, Map.of(0, 601L));
    assertStatistics(equal, "WEEK", monday, monday.plusDays(6), 601, 601, 1202, Map.of(0, 601L));
    assertStatistics(
        empty, "WEEK", monday.plusDays(7), monday.plusDays(13), 0, 601, 1202, Map.of());
  }

  @Test
  @DisplayName("BE-EDGE-38: 전체 미기록과 선택 기간 미기록을 구분하고 누적은 선택 기간 종료 시점까지만 집계한다")
  void beEdge38DistinguishesEmptyAndHistoricalTotals() throws Exception {
    // given
    TestAccount emptyAccount = createActiveAccount();
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();
    LocalDate date = TODAY.minusDays(2);
    seedFocus(accountA, FocusSessionStatus.COMPLETED, kst(date.minusDays(2), 5, 0), 120);
    seedFocus(accountA, FocusSessionStatus.STOPPED, kst(date.minusDays(1), 5, 0), 60);
    seedFocus(accountA, FocusSessionStatus.COMPLETED, kst(TODAY, 5, 0), 300);
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(date, 5, 0), 900);

    // when
    JsonNode noDay = requestStatistics(emptyAccount, "DAY", TODAY);
    JsonNode noWeek = requestStatistics(emptyAccount, "WEEK", TODAY);
    JsonNode noMonth = requestStatistics(emptyAccount, "MONTH", TODAY);
    JsonNode history = requestStatistics(accountA, "DAY", date);

    // then
    assertStatistics(noDay, "DAY", TODAY, TODAY, 0, 0, 0, Map.of());
    assertStatistics(noWeek, "WEEK", TODAY.minusDays(1), TODAY.plusDays(5), 0, 0, 0, Map.of());
    assertStatistics(
        noMonth, "MONTH", TODAY.withDayOfMonth(1), TODAY.withDayOfMonth(31), 0, 0, 0, Map.of());
    assertStatistics(history, "DAY", date, date, 0, 60, 180, Map.of());
  }

  @Test
  @DisplayName("BE-EDGE-38: 원본 구간의 정수 초를 보존하고 서로 다른 1초 미만 구간을 합쳐 추가하지 않는다")
  void beEdge38PreservesWholeSecondsAcrossBoundaries() throws Exception {
    // given
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();
    LocalDate previous = TODAY.minusDays(1);
    LocalDateTime midnight = kst(TODAY, 0, 0);
    LocalDateTime hour = kst(TODAY, 6, 0);
    seedInterval(
        accountA,
        FocusSessionStatus.STOPPED,
        midnight.minusNanos(900_000_000),
        midnight.plusNanos(900_000_000));
    seedInterval(
        accountA,
        FocusSessionStatus.COMPLETED,
        hour.minusNanos(900_000_000),
        hour.plusNanos(900_000_000));
    LocalDateTime fractional = kst(TODAY, 7, 0);
    seedInterval(
        accountA, FocusSessionStatus.STOPPED, fractional, fractional.plusNanos(600_000_000));
    seedInterval(
        accountA,
        FocusSessionStatus.STOPPED,
        fractional.plusMinutes(1),
        fractional.plusMinutes(1).plusNanos(600_000_000));
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(TODAY, 5, 0), 900);

    // when
    JsonNode before = requestStatistics(accountA, "DAY", previous);
    JsonNode after = requestStatistics(accountA, "DAY", TODAY);
    JsonNode weekly = requestStatistics(accountA, "WEEK", TODAY);

    // then
    assertStatistics(before, "DAY", previous, previous, 0, 0, 0, Map.of());
    assertStatistics(after, "DAY", TODAY, TODAY, 2, 0, 2, Map.of(0, 1L, 6, 1L));
    assertStatistics(weekly, "WEEK", TODAY.minusDays(1), TODAY.plusDays(5), 2, 0, 2, Map.of(1, 2L));
  }

  @Test
  @DisplayName("BE-EDGE-38: key·label·정렬과 isCurrent는 요청 기준일이 아닌 실제 한국 날짜 및 시각을 따른다")
  void beEdge38UsesActualCurrentBucket() throws Exception {
    // given
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();
    seedFocus(accountA, FocusSessionStatus.COMPLETED, kst(TODAY.minusDays(1), 7, 0), 60);
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(TODAY, 7, 0), 900);

    // when
    JsonNode pastDay = requestStatistics(accountA, "DAY", TODAY.minusDays(1));
    JsonNode today = requestStatistics(accountA, "DAY", TODAY);
    JsonNode futureDay = requestStatistics(accountA, "DAY", TODAY.plusDays(1));
    JsonNode week = requestStatistics(accountA, "WEEK", TODAY.plusDays(4));
    JsonNode month = requestStatistics(accountA, "MONTH", TODAY.withDayOfMonth(1));
    JsonNode futureMonth = requestStatistics(accountA, "MONTH", TODAY.plusMonths(1));

    // then
    assertStatistics(
        pastDay, "DAY", TODAY.minusDays(1), TODAY.minusDays(1), 60, 0, 60, Map.of(7, 60L));
    assertStatistics(today, "DAY", TODAY, TODAY, 0, 60, 60, Map.of());
    assertStatistics(futureDay, "DAY", TODAY.plusDays(1), TODAY.plusDays(1), 0, 0, 60, Map.of());
    assertStatistics(
        week, "WEEK", TODAY.minusDays(1), TODAY.plusDays(5), 60, 0, 60, Map.of(0, 60L));
    assertStatistics(
        month,
        "MONTH",
        TODAY.withDayOfMonth(1),
        TODAY.withDayOfMonth(31),
        60,
        0,
        60,
        Map.of(11, 60L));
    LocalDate nextMonth = TODAY.plusMonths(1).withDayOfMonth(1);
    assertStatistics(
        futureMonth, "MONTH", nextMonth, nextMonth.plusMonths(1).minusDays(1), 0, 60, 60, Map.of());
  }

  @Test
  @DisplayName("BE-EDGE-38: UTC와 한국 날짜의 일·주·월 경계가 다를 때 date 생략 조회는 한국 날짜를 기준으로 집계한다")
  void beEdge38DefaultsToKstAcrossWeekAndMonthBoundaries() throws Exception {
    // given
    clock.set(Instant.parse("2026-05-31T23:30:00Z"));
    LocalDate today = LocalDate.of(2026, 6, 1);
    LocalDate previous = today.minusDays(1);
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();

    seedFocus(accountA, FocusSessionStatus.COMPLETED, kst(previous, 7, 0), 120);
    seedFocus(accountA, FocusSessionStatus.STOPPED, kst(today, 6, 0), 60);
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(today, 7, 0), 900);

    // when
    JsonNode daily = requestStatistics(accountA, "DAY", null);
    JsonNode weekly = requestStatistics(accountA, "WEEK", null);
    JsonNode monthly = requestStatistics(accountA, "MONTH", null);

    // then
    assertStatistics(daily, "DAY", today, today, 60, 120, 180, Map.of(6, 60L));
    assertStatistics(weekly, "WEEK", today, today.plusDays(6), 60, 120, 180, Map.of(0, 60L));
    assertStatistics(
        monthly, "MONTH", today, today.withDayOfMonth(30), 60, 120, 180, Map.of(0, 60L));
  }

  @Test
  @DisplayName("BE-EDGE-38: 잘못된 period·date·중복·배열형·지원 범위 밖 입력을 400으로 거부하고 정상 조회를 유지한다")
  void beEdge38RejectsInvalidParametersWithoutMutation() throws Exception {
    // given
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();
    seedFocus(accountA, FocusSessionStatus.STOPPED, kst(TODAY, 7, 0), 60);
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(TODAY, 7, 0), 900);
    List<MockHttpServletRequestBuilder> requests = new ArrayList<>();
    requests.add(get(PATH));
    for (String period : List.of("", " ", "day", "DAY ", "YEAR", "DAY,WEEK")) {
      requests.add(get(PATH).param("period", period));
    }
    for (String date : List.of("", " ", "2026-2-01", "2026-02-29", "2026-13-01", "0999-01-01")) {
      requests.add(get(PATH).param("period", "DAY").param("date", date));
    }
    requests.add(get(PATH).param("period", "DAY", "DAY"));
    requests.add(get(PATH).param("period", "DAY", "WEEK"));
    requests.add(
        get(PATH).param("period", "DAY").param("date", TODAY.toString(), TODAY.toString()));
    requests.add(get(PATH).param("period[]", "DAY"));
    requests.add(get(PATH).param("period", "DAY").param("date[]", TODAY.toString()));
    requests.add(get(PATH).param("period", "WEEK").param("date", "9999-12-31"));

    // when
    for (MockHttpServletRequestBuilder request : requests) {
      assertError(
          request.header(HttpHeaders.AUTHORIZATION, bearer(accountA)), 400, "INVALID_REQUEST");
    }
    JsonNode data = requestStatistics(accountA, "DAY", TODAY);

    // then
    assertStatistics(data, "DAY", TODAY, TODAY, 60, 0, 60, Map.of(7, 60L));
  }

  @Test
  @DisplayName("BE-EDGE-38: 토큰 누락·형식 오류·만료·폐기 세션은 401로 거부하고 원본 데이터를 유지한다")
  void beEdge38RejectsInvalidAuthentication() throws Exception {
    // given
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();
    TestAccount revoked = createActiveAccount();
    seedFocus(accountA, FocusSessionStatus.STOPPED, kst(TODAY, 7, 0), 60);
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(TODAY, 7, 0), 900);
    String expiring =
        accessTokenProvider.issue(
            accountA.userId(), accountA.loginSessionId(), clock.instant().plusSeconds(1));
    clock.set(clock.instant().plusSeconds(2));
    jdbcTemplate.update(
        "DELETE FROM login_sessions WHERE login_session_id = ?", revoked.loginSessionId());

    // when
    // then
    assertError(get(PATH).param("period", "DAY"), 401, "INVALID_ACCESS_TOKEN");
    assertError(
        get(PATH).param("period", "DAY").header(HttpHeaders.AUTHORIZATION, "Bearer invalid"),
        401,
        "INVALID_ACCESS_TOKEN");
    assertError(
        get(PATH).param("period", "DAY").header(HttpHeaders.AUTHORIZATION, "Bearer " + expiring),
        401,
        "INVALID_ACCESS_TOKEN");
    assertError(
        get(PATH).param("period", "DAY").header(HttpHeaders.AUTHORIZATION, bearer(revoked)),
        401,
        "INVALID_ACCESS_TOKEN");
  }

  @Test
  @DisplayName("BE-EDGE-38: 타 사용자 ID를 전달해도 인증된 본인의 집중 기록만 집계한다")
  void beEdge38EnforcesOwnerIsolation() throws Exception {
    // given
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();
    seedFocus(accountA, FocusSessionStatus.STOPPED, kst(TODAY, 7, 0), 60);
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(TODAY, 7, 0), 900);

    // when
    JsonNode own =
        requestStatistics(
            get(PATH)
                .param("period", "DAY")
                .param("date", TODAY.toString())
                .param("userId", accountB.userId())
                .header(HttpHeaders.AUTHORIZATION, bearer(accountA)));
    JsonNode other = requestStatistics(accountB, "DAY", TODAY);

    // then
    assertStatistics(own, "DAY", TODAY, TODAY, 60, 0, 60, Map.of(7, 60L));
    assertStatistics(other, "DAY", TODAY, TODAY, 900, 0, 900, Map.of(7, 900L));
  }

  private TestAccount createStatisticsFixture() {
    TestAccount accountA = createActiveAccount();
    TestAccount accountB = createActiveAccount();
    seedFocus(accountA, FocusSessionStatus.COMPLETED, kst(LocalDate.of(2026, 9, 30), 10, 0), 3600);
    seedFocus(accountA, FocusSessionStatus.COMPLETED, kst(TODAY.minusDays(8), 9, 0), 9000);
    seedFocus(accountA, FocusSessionStatus.COMPLETED, kst(TODAY.minusDays(1), 10, 0), 7200);
    seedFocus(accountA, FocusSessionStatus.STOPPED, kst(TODAY, 6, 30), 5400);
    seedFocus(accountA, FocusSessionStatus.RESTING, kst(TODAY, 8, 24), 300);
    seedFocus(accountB, FocusSessionStatus.COMPLETED, kst(TODAY, 7, 0), 900);
    return accountA;
  }

  private TestAccount createActiveAccount() {
    Instant now = clock.instant();
    LocalDateTime nowUtc = utc(now);
    User user = userRepository.saveAndFlush(new User(nowUtc));
    createdUserIds.add(user.getId());
    jdbcTemplate.update(
        "UPDATE users SET account_status = 'ACTIVE', nickname = ? WHERE users_id = ?",
        "qa_" + user.getId().substring(0, 12),
        user.getId());
    LoginSession session =
        loginSessionRepository.saveAndFlush(
            new LoginSession(user.getId(), nowUtc, nowUtc.plusDays(7)));
    String accessToken =
        accessTokenProvider.issue(user.getId(), session.getId(), now.plusSeconds(3600));
    return new TestAccount(user.getId(), session.getId(), accessToken);
  }

  private void seedFocus(
      TestAccount account, FocusSessionStatus status, LocalDateTime startedAt, long seconds) {
    seedInterval(account, status, startedAt, startedAt.plusSeconds(seconds));
  }

  private void seedInterval(
      TestAccount account,
      FocusSessionStatus status,
      LocalDateTime startedAt,
      LocalDateTime endedAt) {
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            transaction -> {
              String sessionId = "session_" + UUID.randomUUID().toString().replace("-", "");
              int plannedSeconds =
                  endedAt == null
                      ? 60
                      : Math.max(
                          60, Math.toIntExact(Duration.between(startedAt, endedAt).getSeconds()));
              if (status == FocusSessionStatus.FOCUSING || status == FocusSessionStatus.PAUSED) {
                plannedSeconds += 120;
              }
              int repeatCount = status == FocusSessionStatus.RESTING ? 2 : 1;
              FocusSession session =
                  new FocusSession(
                      sessionId,
                      account.userId(),
                      null,
                      repeatCount,
                      plannedSeconds,
                      120,
                      startedAt);
              LocalDateTime lastSeenAt =
                  status.isTerminal() && endedAt != null ? endedAt : utc(clock.instant());
              ReflectionTestUtils.setField(session, "status", status);
              ReflectionTestUtils.setField(
                  session, "updatedAt", endedAt == null ? startedAt : endedAt);
              ReflectionTestUtils.setField(session, "lastSeenAt", lastSeenAt);
              FocusSession saved = focusSessionRepository.saveAndFlush(session);
              FocusRound round = new FocusRound(sessionId, 1, plannedSeconds, 120, startedAt);
              if (endedAt != null
                  && (status == FocusSessionStatus.COMPLETED
                      || status == FocusSessionStatus.AWAITING_EXTENSION
                      || status == FocusSessionStatus.RESTING)) {
                ReflectionTestUtils.setField(round, "focusCompletedAt", endedAt);
              }
              if (status.isTerminal() || status == FocusSessionStatus.AWAITING_EXTENSION) {
                ReflectionTestUtils.setField(round, "endedAt", endedAt);
              }
              FocusRound savedRound = focusRoundRepository.saveAndFlush(round);
              FocusInterval interval =
                  new FocusInterval(savedRound.getId(), FocusIntervalKind.FOCUS, startedAt);
              ReflectionTestUtils.setField(interval, "endedAt", endedAt);
              focusIntervalRepository.saveAndFlush(interval);
              if (endedAt != null
                  && !status.isTerminal()
                  && status != FocusSessionStatus.AWAITING_EXTENSION) {
                FocusIntervalKind kind =
                    switch (status) {
                      case RESTING -> FocusIntervalKind.BREAK;
                      case PAUSED -> FocusIntervalKind.PAUSE;
                      default -> FocusIntervalKind.FOCUS;
                    };
                LocalDateTime openStartedAt = endedAt;
                if (status == FocusSessionStatus.FOCUSING) {
                  openStartedAt = endedAt.plusSeconds(10);
                  FocusInterval pause =
                      new FocusInterval(savedRound.getId(), FocusIntervalKind.PAUSE, endedAt);
                  ReflectionTestUtils.setField(pause, "endedAt", openStartedAt);
                  focusIntervalRepository.saveAndFlush(pause);
                }
                focusIntervalRepository.saveAndFlush(
                    new FocusInterval(savedRound.getId(), kind, openStartedAt));
              }
              outboxPublisher.publish(saved, utc(clock.instant()));
            });
  }

  private String startSession(
      TestAccount account, int focusMinutes, int breakMinutes, int repeatCount) throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                post(SESSION_PATH)
                    .header(HttpHeaders.AUTHORIZATION, bearer(account))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        objectMapper.writeValueAsString(
                            Map.of(
                                "focusMinutes", focusMinutes,
                                "breakMinutes", breakMinutes,
                                "repeatCount", repeatCount))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.sessionId").isNotEmpty())
            .andReturn();
    return objectMapper
        .readTree(result.getResponse().getContentAsString())
        .path("data")
        .path("sessionId")
        .asText();
  }

  private void pollUntil(TestAccount account, Instant target) throws Exception {
    while (clock.instant().isBefore(target)) {
      long step = Math.min(30L, Duration.between(clock.instant(), target).getSeconds());
      assertThat(step).isPositive();
      clock.set(clock.instant().plusSeconds(step));
      mockMvc
          .perform(get(SESSION_PATH + "/active").header(HttpHeaders.AUTHORIZATION, bearer(account)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.success").value(true))
          .andExpect(jsonPath("$.data.session").isNotEmpty());
    }
  }

  private void changeStatus(TestAccount account, String sessionId, String action) throws Exception {
    mockMvc
        .perform(
            patch(SESSION_PATH + "/{sessionId}/status", sessionId)
                .header(HttpHeaders.AUTHORIZATION, bearer(account))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("action", action))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.success").value(true));
  }

  private void extendSession(TestAccount account, String sessionId, int minutes) throws Exception {
    mockMvc
        .perform(
            post(SESSION_PATH + "/{sessionId}/extension", sessionId)
                .header(HttpHeaders.AUTHORIZATION, bearer(account))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("extensionMinute", minutes))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.success").value(true));
  }

  private void assertSessionStatus(String sessionId, String status) {
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM focus_sessions WHERE session_id = ?", String.class, sessionId))
        .isEqualTo(status);
  }

  private long intervalSeconds(String sessionId, String kind) {
    Long seconds =
        jdbcTemplate.queryForObject(
            "SELECT COALESCE(SUM(TIMESTAMPDIFF(SECOND, i.started_at, i.ended_at)), 0) "
                + "FROM focus_intervals i JOIN focus_rounds r ON r.round_id = i.round_id "
                + "WHERE r.session_id = ? AND i.kind = ? AND i.ended_at IS NOT NULL",
            Long.class,
            sessionId,
            kind);
    return Objects.requireNonNull(seconds);
  }

  private JsonNode requestStatistics(TestAccount account, String period, LocalDate date)
      throws Exception {
    MockHttpServletRequestBuilder request =
        get(PATH).param("period", period).header(HttpHeaders.AUTHORIZATION, bearer(account));
    if (date != null) {
      request.param("date", date.toString());
    }
    return requestStatistics(request);
  }

  private JsonNode requestStatistics(MockHttpServletRequestBuilder request) throws Exception {
    drainOutbox();
    assertRedisMatchesDatabase();
    Map<String, Object> before = snapshot();
    JsonNode data = performStatistics(request);
    assertUnchanged(before);
    return data;
  }

  private JsonNode performStatistics(MockHttpServletRequestBuilder request) throws Exception {
    MvcResult result =
        mockMvc
            .perform(request)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.error").doesNotExist())
            .andExpect(jsonPath("$.data").isMap())
            .andExpect(jsonPath("$.meta.requestId").exists())
            .andExpect(jsonPath("$.meta.timestamp").isNotEmpty())
            .andReturn();
    return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
  }

  private void assertError(MockHttpServletRequestBuilder request, int httpStatus, String code)
      throws Exception {
    drainOutbox();
    assertRedisMatchesDatabase();
    Map<String, Object> before = snapshot();
    mockMvc
        .perform(request)
        .andExpect(status().is(httpStatus))
        .andExpect(jsonPath("$.success").value(false))
        .andExpect(jsonPath("$.data").doesNotExist())
        .andExpect(jsonPath("$.error.code").value(code))
        .andExpect(jsonPath("$.error.message").isNotEmpty())
        .andExpect(jsonPath("$.meta.requestId").exists())
        .andExpect(jsonPath("$.meta.timestamp").isNotEmpty());
    assertUnchanged(before);
  }

  private void assertStatistics(
      JsonNode data,
      String period,
      LocalDate start,
      LocalDate end,
      long focus,
      long previous,
      long cumulative,
      Map<Integer, Long> expectedBuckets) {
    assertThat(data.path("period").asText()).isEqualTo(period);
    assertThat(data.path("range").path("startDate").asText()).isEqualTo(start.toString());
    assertThat(data.path("range").path("endDate").asText()).isEqualTo(end.toString());
    assertThat(data.path("hasRecords").isBoolean()).isTrue();
    assertThat(data.path("hasRecords").booleanValue()).isEqualTo(focus > 0);
    JsonNode summary = data.path("summary");
    assertLong(summary, "focusSeconds", focus);
    assertLong(summary, "cumulativeFocusSeconds", cumulative);
    JsonNode comparison = data.path("comparison");
    assertLong(comparison, "previousFocusSeconds", previous);
    assertLong(comparison, "differenceSeconds", focus - previous);
    boolean daily = "DAY".equals(period);
    int count = daily ? 24 : Math.toIntExact(ChronoUnit.DAYS.between(start, end) + 1);
    if (daily) {
      assertThat(summary.has("dailyAverageSeconds")).isFalse();
    } else {
      assertLong(summary, "dailyAverageSeconds", focus / count);
    }
    JsonNode chart = data.path("chart");
    assertThat(chart.path("granularity").asText()).isEqualTo(daily ? "HOUR" : "DAY");
    JsonNode points = chart.path("points");
    assertThat(points.isArray()).isTrue();
    assertThat(points.size()).isEqualTo(count);
    ZonedDateTime now = clock.instant().atZone(KST);
    long total = 0;
    for (int index = 0; index < count; index++) {
      JsonNode point = points.get(index);
      LocalDate date = daily ? start : start.plusDays(index);
      String label =
          switch (period) {
            case "DAY" -> String.format(Locale.ROOT, "%02d", index);
            case "WEEK" -> WEEK_LABELS.get(index);
            default -> Integer.toString(date.getDayOfMonth());
          };
      String key = daily ? date + "T" + label + ":00:00" : date.toString();
      assertThat(point.path("key").asText()).isEqualTo(key);
      assertThat(point.path("label").asText()).isEqualTo(label);
      assertLong(point, "focusSeconds", expectedBuckets.getOrDefault(index, 0L));
      assertThat(point.path("isCurrent").isBoolean()).isTrue();
      assertThat(point.path("isCurrent").booleanValue())
          .isEqualTo(date.equals(now.toLocalDate()) && (!daily || index == now.getHour()));
      assertThat(point.has("current")).isFalse();
      total += point.path("focusSeconds").longValue();
    }
    assertThat(total).isEqualTo(focus);
  }

  private static void assertLong(JsonNode node, String field, long expected) {
    assertThat(node.path(field).isIntegralNumber()).as(field + " 타입").isTrue();
    assertThat(node.path(field).longValue()).as(field).isEqualTo(expected);
  }

  private void drainOutbox() {
    for (int batch = 0; batch < 20; batch++) {
      List<FocusSessionOutboxClaim> claims = claimService.claimBatch();
      if (claims.isEmpty()) {
        assertThat(
                jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM focus_session_outbox WHERE status <> 'COMPLETED'",
                    Integer.class))
            .isZero();
        return;
      }
      for (FocusSessionOutboxClaim claim : claims) {
        deliveryService.deliver(claim);
      }
    }
    throw new AssertionError("QA Outbox가 제한된 배치 내에 처리되지 않았다");
  }

  private void assertUnchanged(Map<String, Object> before) {
    assertThat(snapshot()).isEqualTo(before);
    drainOutbox();
    assertThat(snapshot()).isEqualTo(before);
    assertRedisMatchesDatabase();
  }

  private Map<String, Object> snapshot() {
    Map<String, Object> result = new HashMap<>();
    result.put("users", jdbcTemplate.queryForList("SELECT * FROM users ORDER BY users_id"));
    result.put("recoveryMembers", redisTemplate.opsForZSet().range(RECOVERY_DEADLINES, 0, -1));
    result.put("disconnectMembers", redisTemplate.opsForZSet().range(DISCONNECT_DEADLINES, 0, -1));
    result.put(
        "sessions", jdbcTemplate.queryForList("SELECT * FROM focus_sessions ORDER BY session_id"));
    result.put("rounds", jdbcTemplate.queryForList("SELECT * FROM focus_rounds ORDER BY round_id"));
    result.put(
        "intervals",
        jdbcTemplate.queryForList("SELECT * FROM focus_intervals ORDER BY interval_id"));
    result.put(
        "outbox",
        jdbcTemplate.queryForList("SELECT * FROM focus_session_outbox ORDER BY outbox_id"));
    result.put(
        "loginSessions",
        jdbcTemplate.queryForList("SELECT * FROM login_sessions ORDER BY login_session_id"));
    for (SessionState state : sessionStates()) {
      String sessionId = state.sessionId();
      Map<String, Object> redis = new HashMap<>();
      redis.put("hash", redisTemplate.opsForHash().entries(hashKey(sessionId)));
      redis.put("version", redisTemplate.opsForValue().get(versionKey(sessionId)));
      redis.put("recovery", redisTemplate.opsForZSet().score(RECOVERY_DEADLINES, sessionId));
      redis.put("disconnect", redisTemplate.opsForZSet().score(DISCONNECT_DEADLINES, sessionId));
      result.put(sessionId, redis);
    }
    return result;
  }

  private List<SessionState> sessionStates() {
    return jdbcTemplate.query(
        "SELECT session_id, users_id, status, last_seen_at, event_version "
            + "FROM focus_sessions ORDER BY session_id",
        (rs, rowNum) ->
            new SessionState(
                rs.getString("session_id"),
                rs.getString("users_id"),
                FocusSessionStatus.valueOf(rs.getString("status")),
                rs.getObject("last_seen_at", LocalDateTime.class)
                    .toInstant(ZoneOffset.UTC)
                    .toEpochMilli(),
                rs.getLong("event_version")));
  }

  private void assertRedisMatchesDatabase() {
    for (SessionState state : sessionStates()) {
      String sessionId = state.sessionId();
      String version = Long.toString(state.eventVersion());
      Map<Object, Object> hash = redisTemplate.opsForHash().entries(hashKey(sessionId));
      assertThat(redisTemplate.opsForValue().get(versionKey(sessionId))).isEqualTo(version);
      if (state.status().isTerminal()) {
        assertThat(hash).isEmpty();
        assertThat(redisTemplate.opsForZSet().score(RECOVERY_DEADLINES, sessionId)).isNull();
        assertThat(redisTemplate.opsForZSet().score(DISCONNECT_DEADLINES, sessionId)).isNull();
      } else {
        long lastSeenAt = state.lastSeenAtMillis();
        assertThat(hash)
            .containsEntry("users_id", state.userId())
            .containsEntry("last_seen_at", Long.toString(lastSeenAt))
            .containsEntry("event_version", version)
            .containsEntry("recovery_deadline_at", Long.toString(lastSeenAt + 300_000L))
            .doesNotContainKey("disconnected_at");
        assertThat(redisTemplate.opsForZSet().score(RECOVERY_DEADLINES, sessionId))
            .isEqualTo((double) (lastSeenAt + 300_000L));
        assertThat(redisTemplate.opsForZSet().score(DISCONNECT_DEADLINES, sessionId))
            .isEqualTo((double) (lastSeenAt + 90_000L));
      }
    }
  }

  private static LocalDateTime kst(LocalDate date, int hour, int minute) {
    return date.atTime(hour, minute)
        .atZone(KST)
        .withZoneSameInstant(ZoneOffset.UTC)
        .toLocalDateTime();
  }

  private static LocalDateTime utc(Instant instant) {
    return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  private static String bearer(TestAccount account) {
    return "Bearer " + account.accessToken();
  }

  private static String hashKey(String sessionId) {
    return "focus:session:{" + sessionId + "}";
  }

  private static String versionKey(String sessionId) {
    return "focus:session:version:{" + sessionId + "}";
  }

  private record TestAccount(String userId, long loginSessionId, String accessToken) {}

  private record SessionState(
      String sessionId,
      String userId,
      FocusSessionStatus status,
      long lastSeenAtMillis,
      long eventVersion) {}

  @TestConfiguration(proxyBeanMethods = false)
  static class ClockConfig {
    @Bean
    @Primary
    QaClock qaClock() {
      return new QaClock();
    }
  }

  private static final class QaClock extends Clock {
    private final AtomicReference<Instant> time = new AtomicReference<>(NOW);

    void set(Instant instant) {
      time.set(instant);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zoneId) {
      InstantSource source = this::instant;
      return source.withZone(zoneId);
    }

    @Override
    public Instant instant() {
      return time.get();
    }
  }
}
