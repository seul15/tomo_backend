package com.tomo.focus.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomo.common.auth.config.SecurityConfig;
import com.tomo.common.auth.token.AccessTokenProvider;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.focus.service.FocusQueryService;
import com.tomo.focus.service.model.FocusSessionPeriod;
import com.tomo.focus.service.model.FocusStatisticsResult;
import com.tomo.focus.service.model.FocusStatisticsResult.ChartPointResult;
import com.tomo.focus.service.model.FocusStatisticsResult.Granularity;
import com.tomo.user.service.LoginSessionService;
import io.jsonwebtoken.Jwts;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@WebMvcTest(FocusStatisticsController.class)
@Import({SecurityConfig.class, FocusStatisticsControllerTest.JwtTestConfig.class})
@ActiveProfiles("test")
class FocusStatisticsControllerTest {
  private static final String PATH = "/api/v1/statistics/focus";
  private static final String USER_ID = "statistics-user";
  private static final long SESSION_ID = 10L;
  private static final Instant NOW = Instant.parse("2026-10-13T06:10:00Z");

  @Autowired private MockMvc mockMvc;
  @Autowired private AccessTokenProvider accessTokenProvider;
  @Autowired private SecretKey signingKey;
  @MockitoBean private LoginSessionService loginSessionService;
  @MockitoBean private FocusQueryService focusQueryService;

  @Test
  @DisplayName("인증된 본인의 주간 통계·평균·비교·그래프와 공통 응답을 반환한다")
  void returnsWeeklyStatisticsForAuthenticatedUser() throws Exception {
    // given
    authenticate();
    when(focusQueryService.getFocusStatistics(
            USER_ID, FocusSessionPeriod.WEEK, LocalDate.of(2026, 10, 13)))
        .thenReturn(weeklyResult());

    // when
    ResultActions result =
        mockMvc.perform(
            get(PATH)
                .header(HttpHeaders.AUTHORIZATION, bearer())
                .param("period", "WEEK")
                .param("date", "2026-10-13")
                .param("userId", "another-user"));

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.success").value(true))
        .andExpect(jsonPath("$.data.period").value("WEEK"))
        .andExpect(jsonPath("$.data.range.startDate").value("2026-10-12"))
        .andExpect(jsonPath("$.data.range.endDate").value("2026-10-18"))
        .andExpect(jsonPath("$.data.hasRecords").value(true))
        .andExpect(jsonPath("$.data.summary.focusSeconds").value(12600))
        .andExpect(jsonPath("$.data.summary.dailyAverageSeconds").value(1800))
        .andExpect(jsonPath("$.data.summary.cumulativeFocusSeconds").value(360000))
        .andExpect(jsonPath("$.data.comparison.previousFocusSeconds").value(9000))
        .andExpect(jsonPath("$.data.comparison.differenceSeconds").value(3600))
        .andExpect(jsonPath("$.data.chart.granularity").value("DAY"))
        .andExpect(jsonPath("$.data.chart.points.length()").value(7))
        .andExpect(jsonPath("$.data.chart.points[1].key").value("2026-10-13"))
        .andExpect(jsonPath("$.data.chart.points[1].label").value("화"))
        .andExpect(jsonPath("$.data.chart.points[1].focusSeconds").value(5400))
        .andExpect(jsonPath("$.data.chart.points[1].isCurrent").value(true))
        .andExpect(jsonPath("$.meta.requestId").exists())
        .andExpect(jsonPath("$.meta.timestamp").exists());
    verify(focusQueryService)
        .getFocusStatistics(USER_ID, FocusSessionPeriod.WEEK, LocalDate.of(2026, 10, 13));
  }

  @Test
  @DisplayName("date 생략을 서비스에 전달하고 빈 일간 통계에서도 24개 구간을 유지하며 평균 필드를 생략한다")
  void preservesOmittedDateAndOmitsDailyAverage() throws Exception {
    // given
    authenticate();
    List<ChartPointResult> points = new ArrayList<>();
    for (int hour = 0; hour < 24; hour++) {
      String hourKey = hour < 10 ? "0" + hour : Integer.toString(hour);
      points.add(
          new ChartPointResult("2026-10-13T" + hourKey + ":00:00+09:00", hourKey, 0, hour == 15));
    }
    when(focusQueryService.getFocusStatistics(USER_ID, FocusSessionPeriod.DAY, null))
        .thenReturn(
            new FocusStatisticsResult(
                FocusSessionPeriod.DAY,
                LocalDate.of(2026, 10, 13),
                LocalDate.of(2026, 10, 13),
                false,
                0,
                null,
                7200,
                3600,
                -3600,
                Granularity.HOUR,
                points));

    // when
    ResultActions result =
        mockMvc.perform(
            get(PATH).header(HttpHeaders.AUTHORIZATION, bearer()).param("period", "DAY"));

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.hasRecords").value(false))
        .andExpect(jsonPath("$.data.summary.focusSeconds").value(0))
        .andExpect(jsonPath("$.data.summary.dailyAverageSeconds").doesNotExist())
        .andExpect(jsonPath("$.data.summary.cumulativeFocusSeconds").value(7200))
        .andExpect(jsonPath("$.data.comparison.differenceSeconds").value(-3600))
        .andExpect(jsonPath("$.data.chart.granularity").value("HOUR"))
        .andExpect(jsonPath("$.data.chart.points.length()").value(24))
        .andExpect(jsonPath("$.data.chart.points[15].key").value("2026-10-13T15:00:00+09:00"))
        .andExpect(jsonPath("$.data.chart.points[15].label").value("15"))
        .andExpect(jsonPath("$.data.chart.points[15].isCurrent").value(true));
    verify(focusQueryService).getFocusStatistics(USER_ID, FocusSessionPeriod.DAY, null);
  }

  @Test
  @DisplayName("윤년 2월 29일을 MONTH 기준일로 허용하고 월간 0초 평균을 생략하지 않는다")
  void acceptsLeapDayAndRetainsZeroMonthlyAverage() throws Exception {
    // given
    authenticate();
    List<ChartPointResult> points = new ArrayList<>();
    for (int day = 1; day <= 29; day++) {
      points.add(
          new ChartPointResult(
              LocalDate.of(2024, 2, day).toString(), Integer.toString(day), 0, false));
    }
    when(focusQueryService.getFocusStatistics(
            USER_ID, FocusSessionPeriod.MONTH, LocalDate.of(2024, 2, 29)))
        .thenReturn(
            new FocusStatisticsResult(
                FocusSessionPeriod.MONTH,
                LocalDate.of(2024, 2, 1),
                LocalDate.of(2024, 2, 29),
                false,
                0,
                0L,
                0,
                0,
                0,
                Granularity.DAY,
                points));

    // when
    ResultActions result =
        mockMvc.perform(
            get(PATH)
                .header(HttpHeaders.AUTHORIZATION, bearer())
                .param("period", "MONTH")
                .param("date", "2024-02-29"));

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.period").value("MONTH"))
        .andExpect(jsonPath("$.data.summary.dailyAverageSeconds").value(0))
        .andExpect(jsonPath("$.data.chart.points.length()").value(29))
        .andExpect(jsonPath("$.data.chart.points[28].label").value("29"));
    verify(focusQueryService)
        .getFocusStatistics(USER_ID, FocusSessionPeriod.MONTH, LocalDate.of(2024, 2, 29));
  }

  @Test
  @DisplayName("필수 period가 없으면 조회 서비스를 호출하지 않고 INVALID_REQUEST로 거부한다")
  void rejectsMissingPeriod() throws Exception {
    // given
    authenticate();

    // when
    ResultActions result = mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, bearer()));

    // then
    result
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
    verifyNoInteractions(focusQueryService);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "day", "Week", "YEAR", " DAY", "DAY ", "DAY,WEEK", "DAY\t"})
  @DisplayName("비어 있거나 공백·잘못된 대소문자·복수 값을 포함한 기간을 거부한다")
  void rejectsInvalidPeriod(String period) throws Exception {
    // given
    authenticate();

    // when
    ResultActions result =
        mockMvc.perform(
            get(PATH).header(HttpHeaders.AUTHORIZATION, bearer()).param("period", period));

    // then
    result
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
    verifyNoInteractions(focusQueryService);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        " ",
        "2026-02-29",
        "2026-04-31",
        "2026-13-01",
        "2026-00-01",
        "2026-01-00",
        "2026-1-01",
        "2026-01-1",
        "26-01-01",
        "20261013",
        "2026/10/13",
        "2026-10-13T00:00:00",
        "+2026-10-13",
        "-2026-10-13",
        "10000-01-01",
        " 2026-10-13",
        "2026-10-13 ",
        "２０２６-１０-１３"
      })
  @DisplayName("존재하지 않는 날짜와 고정 ISO 날짜 형식에서 벗어나는 입력을 거부한다")
  void rejectsInvalidDate(String date) throws Exception {
    // given
    authenticate();

    // when
    ResultActions result =
        mockMvc.perform(
            get(PATH)
                .header(HttpHeaders.AUTHORIZATION, bearer())
                .param("period", "DAY")
                .param("date", date));

    // then
    result
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
    verifyNoInteractions(focusQueryService);
  }

  @ParameterizedTest
  @CsvSource({
    "period,DAY,DAY",
    "period,DAY,WEEK",
    "date,2026-10-13,2026-10-13",
    "date,2026-10-13,2026-10-14"
  })
  @DisplayName("동일 값 여부와 무관하게 period와 date의 중복 전달을 거부한다")
  void rejectsRepeatedParameters(String name, String first, String second) throws Exception {
    // given
    authenticate();
    MockHttpServletRequestBuilder request = get(PATH).header(HttpHeaders.AUTHORIZATION, bearer());
    if (!"period".equals(name)) {
      request.param("period", "DAY");
    }
    request.param(name, first, second);

    // when
    ResultActions result = mockMvc.perform(request);

    // then
    result
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
    verifyNoInteractions(focusQueryService);
  }

  @ParameterizedTest
  @CsvSource({
    "period,DAY,false",
    "period,DAY,true",
    "date,2026-10-13,false",
    "date,2026-10-13,true"
  })
  @DisplayName("배열형 이름의 조회 파라미터는 정상 이름의 동시 전달 여부와 관계없이 거부한다")
  void rejectsArrayNamedParameters(String name, String value, boolean canonicalPresent)
      throws Exception {
    // given
    authenticate();
    MockHttpServletRequestBuilder request = get(PATH).header(HttpHeaders.AUTHORIZATION, bearer());
    if (!"period".equals(name) || canonicalPresent) {
      request.param("period", "DAY");
    }
    if ("date".equals(name) && canonicalPresent) {
      request.param("date", value);
    }
    request.param(name + "[]", value);

    // when
    ResultActions result = mockMvc.perform(request);

    // then
    result
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
    verifyNoInteractions(focusQueryService);
  }

  @Test
  @DisplayName("서비스의 지원 범위 밖 날짜 오류를 공통 INVALID_REQUEST 응답으로 변환한다")
  void returnsUnsupportedRangeError() throws Exception {
    // given
    authenticate();
    when(focusQueryService.getFocusStatistics(
            USER_ID, FocusSessionPeriod.MONTH, LocalDate.of(1000, 1, 1)))
        .thenThrow(new BusinessException(CommonErrorCode.INVALID_REQUEST));

    // when
    ResultActions result =
        mockMvc.perform(
            get(PATH)
                .header(HttpHeaders.AUTHORIZATION, bearer())
                .param("period", "MONTH")
                .param("date", "1000-01-01"));

    // then
    result
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"))
        .andExpect(jsonPath("$.meta.requestId").exists());
  }

  @Test
  @DisplayName("인증 정보가 없으면 INVALID_ACCESS_TOKEN을 반환하고 통계를 조회하지 않는다")
  void rejectsMissingAccessToken() throws Exception {
    // when
    ResultActions result = mockMvc.perform(get(PATH).param("period", "DAY"));

    // then
    result
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("INVALID_ACCESS_TOKEN"));
    verifyNoInteractions(focusQueryService, loginSessionService);
  }

  @ParameterizedTest
  @ValueSource(strings = {"Bearer invalid-token", "Bearer ", "Basic invalid-token"})
  @DisplayName("잘못된 인증 헤더와 토큰은 기존 JWT 필터에서 거부한다")
  void rejectsMalformedAccessToken(String authorization) throws Exception {
    // when
    ResultActions result =
        mockMvc.perform(
            get(PATH).header(HttpHeaders.AUTHORIZATION, authorization).param("period", "DAY"));

    // then
    result
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("INVALID_ACCESS_TOKEN"));
    verifyNoInteractions(focusQueryService, loginSessionService);
  }

  @Test
  @DisplayName("서명이 유효해도 만료된 Access Token이면 통계 조회를 차단한다")
  void rejectsExpiredAccessToken() throws Exception {
    // given
    AccessTokenProvider earlierProvider =
        new AccessTokenProvider(signingKey, Clock.fixed(NOW.minusSeconds(3600), ZoneOffset.UTC));
    String expired = earlierProvider.issue(USER_ID, SESSION_ID, NOW.minusSeconds(1));

    // when
    ResultActions result =
        mockMvc.perform(
            get(PATH)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + expired)
                .param("period", "DAY"));

    // then
    result
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("INVALID_ACCESS_TOKEN"));
    verifyNoInteractions(focusQueryService, loginSessionService);
  }

  @Test
  @DisplayName("유효한 토큰도 로그인 세션이 폐기되었으면 통계를 조회할 수 없다")
  void rejectsRevokedLoginSession() throws Exception {
    // given
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(false);

    // when
    ResultActions result =
        mockMvc.perform(
            get(PATH).header(HttpHeaders.AUTHORIZATION, bearer()).param("period", "DAY"));

    // then
    result
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("INVALID_ACCESS_TOKEN"));
    verifyNoInteractions(focusQueryService);
  }

  @Test
  @DisplayName("조회 중 내부 예외가 발생해도 내부 메시지를 노출하지 않고 공통 500 응답을 반환한다")
  void hidesInternalFailureDetails() throws Exception {
    // given
    authenticate();
    when(focusQueryService.getFocusStatistics(USER_ID, FocusSessionPeriod.DAY, null))
        .thenThrow(new IllegalStateException("internal query details"));

    // when
    ResultActions result =
        mockMvc.perform(
            get(PATH).header(HttpHeaders.AUTHORIZATION, bearer()).param("period", "DAY"));

    // then
    result
        .andExpect(status().isInternalServerError())
        .andExpect(jsonPath("$.success").value(false))
        .andExpect(jsonPath("$.error.code").value("INTERNAL_SERVER_ERROR"))
        .andExpect(jsonPath("$.error.message").value("서버 처리 중 오류가 발생했습니다."))
        .andExpect(jsonPath("$.data").doesNotExist())
        .andExpect(jsonPath("$.meta.requestId").exists());
  }

  private void authenticate() {
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);
  }

  private String bearer() {
    return "Bearer " + accessTokenProvider.issue(USER_ID, SESSION_ID, NOW.plusSeconds(600));
  }

  private static FocusStatisticsResult weeklyResult() {
    return new FocusStatisticsResult(
        FocusSessionPeriod.WEEK,
        LocalDate.of(2026, 10, 12),
        LocalDate.of(2026, 10, 18),
        true,
        12600,
        1800L,
        360000,
        9000,
        3600,
        Granularity.DAY,
        List.of(
            new ChartPointResult("2026-10-12", "월", 7200, false),
            new ChartPointResult("2026-10-13", "화", 5400, true),
            new ChartPointResult("2026-10-14", "수", 0, false),
            new ChartPointResult("2026-10-15", "목", 0, false),
            new ChartPointResult("2026-10-16", "금", 0, false),
            new ChartPointResult("2026-10-17", "토", 0, false),
            new ChartPointResult("2026-10-18", "일", 0, false)));
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class JwtTestConfig {
    @Bean
    SecretKey signingKey() {
      return Jwts.SIG.HS256.key().build();
    }

    @Bean
    AccessTokenProvider accessTokenProvider(SecretKey signingKey) {
      return new AccessTokenProvider(signingKey, Clock.fixed(NOW, ZoneOffset.UTC));
    }
  }
}
