package com.tomo.notification.controller;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomo.common.auth.config.SecurityConfig;
import com.tomo.common.auth.token.AccessTokenProvider;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.notification.entity.NotificationType;
import com.tomo.notification.exception.NotificationErrorCode;
import com.tomo.notification.service.NotificationFacade;
import com.tomo.notification.service.NotificationService;
import com.tomo.notification.service.model.NotificationListResult;
import com.tomo.notification.service.model.NotificationListResult.NotificationItemResult;
import com.tomo.user.service.LoginSessionService;
import io.jsonwebtoken.Jwts;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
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

@WebMvcTest(NotificationController.class)
@Import({SecurityConfig.class, NotificationControllerTest.JwtTestConfig.class})
@ActiveProfiles("test")
class NotificationControllerTest {
  private static final String PATH = "/api/v1/notifications";
  private static final String USER_ID = "user-id";
  private static final long SESSION_ID = 10L;
  private static final Instant NOW = Instant.parse("2026-12-05T10:30:00Z");
  @Autowired private MockMvc mockMvc;
  @Autowired private AccessTokenProvider accessTokenProvider;
  @MockitoBean private LoginSessionService loginSessionService;
  @MockitoBean private NotificationFacade notificationFacade;
  @MockitoBean private NotificationService notificationService;

  @Test
  @DisplayName("기존 인증 정보를 이용해 필터 조회하고 명세의 TODO 유형과 페이지 응답을 반환한다")
  void returnsFilteredNotifications() throws Exception {
    // given
    authenticate();
    when(notificationFacade.getNotifications(USER_ID, NotificationType.TODO_REMINDER, false, 0, 1))
        .thenReturn(
            new NotificationListResult(
                List.of(
                    new NotificationItemResult(
                        1L,
                        NotificationType.TODO_REMINDER,
                        "To-do 알림",
                        "학습 예정 시간입니다.",
                        15L,
                        false,
                        NOW.atOffset(ZoneOffset.UTC))),
                0,
                1,
                3,
                true));

    // when
    ResultActions result =
        mockMvc.perform(
            get(PATH)
                .header(HttpHeaders.AUTHORIZATION, bearer())
                .param("type", "TODO")
                .param("read", "false")
                .param("size", "1"));

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.success").value(true))
        .andExpect(jsonPath("$.data.notification[0].type").value("TODO"))
        .andExpect(jsonPath("$.data.notification[0].todoId").value(15))
        .andExpect(jsonPath("$.data.notification[0].read").value(false))
        .andExpect(jsonPath("$.data.totalElements").value(3))
        .andExpect(jsonPath("$.data.suppressTodoNotification").value(true))
        .andExpect(jsonPath("$.meta.requestId").exists());
  }

  @Test
  @DisplayName("조회 조건 미전달 시 기본 페이지와 빈 배열을 반환한다")
  void returnsEmptyPage() throws Exception {
    // given
    authenticate();
    when(notificationFacade.getNotifications(USER_ID, null, null, 0, 20))
        .thenReturn(new NotificationListResult(List.of(), 0, 20, 0, false));

    // when
    ResultActions result = mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, bearer()));

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.notification").isArray())
        .andExpect(jsonPath("$.data.notification.length()").value(0))
        .andExpect(jsonPath("$.data.page").value(0))
        .andExpect(jsonPath("$.data.size").value(20));
  }

  @ParameterizedTest
  @CsvSource({
    "type,TODO_REMINDER",
    "type,todo",
    "read,yes",
    "read,1",
    "page,-1",
    "page,1.5",
    "size,2147483648"
  })
  @DisplayName("지원하지 않는 필터·암시적 Boolean·잘못된 숫자 형식을 거부한다")
  void rejectsInvalidParameters(String name, String value) throws Exception {
    // given
    authenticate();

    // when
    ResultActions result =
        mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, bearer()).param(name, value));

    // then
    result
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
    verifyNoInteractions(notificationFacade);
  }

  @Test
  @DisplayName("빈 필터와 중복 조회 파라미터는 400으로 거부한다")
  void rejectsEmptyAndDuplicateParameters() throws Exception {
    // given
    authenticate();

    // when
    ResultActions empty =
        mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, bearer()).param("read", ""));
    ResultActions duplicate =
        mockMvc.perform(
            get(PATH).header(HttpHeaders.AUTHORIZATION, bearer()).param("type", "TODO", "SYSTEM"));

    // then
    empty.andExpect(status().isBadRequest());
    duplicate.andExpect(status().isBadRequest());
    verifyNoInteractions(notificationFacade);
  }

  @Test
  @DisplayName("인증되지 않은 조회·읽음 요청은 기존 401 응답으로 거부한다")
  void requiresAuthentication() throws Exception {
    // when
    ResultActions list = mockMvc.perform(get(PATH));
    ResultActions read = mockMvc.perform(patch(PATH + "/1/read"));
    ResultActions all = mockMvc.perform(patch(PATH + "/read-all"));

    // then
    list.andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("INVALID_ACCESS_TOKEN"));
    read.andExpect(status().isUnauthorized());
    all.andExpect(status().isUnauthorized());
    verifyNoInteractions(notificationFacade, notificationService);
  }

  @ParameterizedTest
  @ValueSource(strings = {"abc", "-1", "1.2", "9223372036854775808"})
  @DisplayName("잘못된 알림 ID 형식은 INVALID_NOTIFICATION_ID로 거부한다")
  void rejectsInvalidNotificationId(String id) throws Exception {
    // given
    authenticate();

    // when
    ResultActions result =
        mockMvc.perform(
            patch(PATH + "/" + id + "/read").header(HttpHeaders.AUTHORIZATION, bearer()));

    // then
    result
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.code").value("INVALID_NOTIFICATION_ID"));
    verifyNoInteractions(notificationService);
  }

  @Test
  @DisplayName("개별·전체 읽음은 data 없는 공통 성공 응답을 반환한다")
  void readsNotifications() throws Exception {
    // given
    authenticate();

    // when
    ResultActions read =
        mockMvc.perform(patch(PATH + "/1/read").header(HttpHeaders.AUTHORIZATION, bearer()));
    ResultActions all =
        mockMvc.perform(patch(PATH + "/read-all").header(HttpHeaders.AUTHORIZATION, bearer()));

    // then
    read.andExpect(status().isOk()).andExpect(jsonPath("$.data").doesNotExist());
    all.andExpect(status().isOk()).andExpect(jsonPath("$.data").doesNotExist());
    verify(notificationService).markRead(USER_ID, 1L);
    verify(notificationService).markAllRead(USER_ID);
  }

  @Test
  @DisplayName("타인 및 없는 알림 오류를 기존 전역 예외 처리로 변환한다")
  void returnsBusinessErrors() throws Exception {
    // given
    authenticate();
    doThrow(new BusinessException(NotificationErrorCode.NOTIFICATION_READ_FORBIDDEN))
        .when(notificationService)
        .markRead(USER_ID, 1L);
    doThrow(new BusinessException(NotificationErrorCode.NOTIFICATION_NOT_FOUND))
        .when(notificationService)
        .markRead(USER_ID, 2L);

    // when
    ResultActions foreign =
        mockMvc.perform(patch(PATH + "/1/read").header(HttpHeaders.AUTHORIZATION, bearer()));
    ResultActions missing =
        mockMvc.perform(patch(PATH + "/2/read").header(HttpHeaders.AUTHORIZATION, bearer()));

    // then
    foreign
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.error.code").value("NOTIFICATION_READ_FORBIDDEN"));
    missing
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.error.code").value("NOTIFICATION_NOT_FOUND"));
  }

  @Test
  @DisplayName("개별 및 전체 읽음의 잠금 경합은 공통 409 응답으로 변환한다")
  void returnsReadConflicts() throws Exception {
    // given
    authenticate();
    doThrow(new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT))
        .when(notificationService)
        .markRead(USER_ID, 1L);
    doThrow(new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT))
        .when(notificationService)
        .markAllRead(USER_ID);

    // when
    ResultActions read =
        mockMvc.perform(patch(PATH + "/1/read").header(HttpHeaders.AUTHORIZATION, bearer()));
    ResultActions all =
        mockMvc.perform(patch(PATH + "/read-all").header(HttpHeaders.AUTHORIZATION, bearer()));

    // then
    read.andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("CONCURRENT_REQUEST_CONFLICT"));
    all.andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("CONCURRENT_REQUEST_CONFLICT"));
  }

  private void authenticate() {
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);
  }

  private String bearer() {
    return "Bearer " + accessTokenProvider.issue(USER_ID, SESSION_ID, NOW.plusSeconds(600));
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class JwtTestConfig {
    @Bean
    AccessTokenProvider accessTokenProvider() {
      return new AccessTokenProvider(
          Jwts.SIG.HS256.key().build(), Clock.fixed(NOW, ZoneOffset.UTC));
    }
  }
}
