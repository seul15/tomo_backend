package com.tomo.user.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomo.common.auth.config.SecurityConfig;
import com.tomo.common.auth.token.AccessTokenProvider;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.notification.service.NotificationSettingsAccessService;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.exception.UserErrorCode;
import com.tomo.user.service.LoginSessionService;
import com.tomo.user.service.UserProfileFacade;
import com.tomo.user.service.UserSignupFacade;
import com.tomo.user.service.UserWithdrawalFacade;
import com.tomo.user.service.model.TokenRefreshResult;
import com.tomo.user.service.model.UserProfileResult;
import io.jsonwebtoken.Jwts;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

@WebMvcTest(UserController.class)
@Import({SecurityConfig.class, UserControllerTest.JwtTestConfig.class})
@ActiveProfiles("test")
class UserControllerTest {
  private static final String PATH = "/api/v1/users/me";
  private static final String USER_ID = "user-id";
  private static final long SESSION_ID = 10L;
  private static final Instant NOW = Instant.parse("2026-11-06T00:00:00Z");
  private static final String IMAGE_URL = "https://cdn.example.com/profile/user01.png";

  @Autowired private MockMvc mockMvc;
  @Autowired private AccessTokenProvider accessTokenProvider;

  @MockitoBean private LoginSessionService loginSessionService;
  @MockitoBean private UserProfileFacade userProfileFacade;
  @MockitoBean private UserSignupFacade userSignupFacade;
  @MockitoBean private UserWithdrawalFacade userWithdrawalFacade;
  @MockitoBean private NotificationSettingsAccessService notificationSettingsAccessService;

  @Test
  @DisplayName("유효한 JWT로 본인의 계정 및 프로필을 조회한다")
  void returnsOwnProfile() throws Exception {
    // given
    String token = accessToken();
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);
    when(userProfileFacade.getMyProfile(USER_ID))
        .thenReturn(
            new UserProfileResult(
                "집중토모", IMAGE_URL, "test@google.com", SocialProvider.GOOGLE, true, true));

    // when
    ResultActions result =
        mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.success").value(true))
        .andExpect(jsonPath("$.data.nickname").value("집중토모"))
        .andExpect(jsonPath("$.data.pushEnabled").value(true))
        .andExpect(jsonPath("$.data.pushRegistrationVersion").value(nullValue()))
        .andExpect(jsonPath("$.data.profileImageUrl").value(IMAGE_URL))
        .andExpect(jsonPath("$.data.email").value("test@google.com"))
        .andExpect(jsonPath("$.data.provider").value("GOOGLE"))
        .andExpect(jsonPath("$.data.notificationEnabled").value(true))
        .andExpect(jsonPath("$.meta.requestId").exists())
        .andExpect(jsonPath("$.meta.timestamp").isNotEmpty())
        .andExpect(jsonPath("$.data.providerSubject").doesNotExist())
        .andExpect(jsonPath("$.data.accessToken").doesNotExist())
        .andExpect(jsonPath("$.data.refreshToken").doesNotExist());

    verify(userProfileFacade).getMyProfile(USER_ID);
  }

  @Test
  @DisplayName("이메일이 없는 카카오 사용자는 email null과 provider KAKAO를 반환한다")
  void returnsNullEmailForKakaoUser() throws Exception {
    // given
    String token = accessToken();
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);
    when(userProfileFacade.getMyProfile(USER_ID))
        .thenReturn(
            new UserProfileResult("집중토모", IMAGE_URL, null, SocialProvider.KAKAO, false, false));

    // when
    ResultActions result =
        mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.email").value(nullValue()))
        .andExpect(jsonPath("$.data.provider").value("KAKAO"));
  }

  @Test
  @DisplayName("Access Token이 없으면 401 INVALID_ACCESS_TOKEN을 반환한다")
  void rejectsMissingToken() throws Exception {
    // when
    ResultActions result = mockMvc.perform(get(PATH));

    // then
    result
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("INVALID_ACCESS_TOKEN"));

    verifyNoInteractions(userProfileFacade);
  }

  @Test
  @DisplayName("잘못된 Access Token이면 401 INVALID_ACCESS_TOKEN을 반환한다")
  void rejectsInvalidToken() throws Exception {
    // when
    ResultActions result =
        mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer invalid-token"));

    // then
    result
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("INVALID_ACCESS_TOKEN"));

    verifyNoInteractions(userProfileFacade);
  }

  @Test
  @DisplayName("JWT가 유효해도 로그인 세션이 유효하지 않으면 401을 반환한다")
  void rejectsInvalidSession() throws Exception {
    // given
    String token = accessToken();
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(false);

    // when
    ResultActions result =
        mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));

    // then
    result
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("INVALID_ACCESS_TOKEN"));

    verifyNoInteractions(userProfileFacade);
  }

  @Test
  @DisplayName("조회 중 사용자가 존재하지 않으면 404를 반환한다")
  void returnsNotFound() throws Exception {
    // given
    String token = accessToken();
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);
    when(userProfileFacade.getMyProfile(USER_ID))
        .thenThrow(new BusinessException(CommonErrorCode.RESOURCE_NOT_FOUND));

    // when
    ResultActions result =
        mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));

    // then
    result
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.error.code").value("RESOURCE_NOT_FOUND"));
  }

  @Test
  @DisplayName("조회 서비스에서 접근을 거부하면 403을 반환한다")
  void returnsProfileViewForbidden() throws Exception {
    // given
    String token = accessToken();
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);
    when(userProfileFacade.getMyProfile(USER_ID))
        .thenThrow(new BusinessException(UserErrorCode.PROFILE_VIEW_FORBIDDEN));

    // when
    ResultActions result =
        mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));

    // then
    result
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.error.code").value("PROFILE_VIEW_FORBIDDEN"));
  }

  @Test
  @DisplayName("가입 프로필은 multipart JSON을 받아 토큰 발급 결과를 반환한다")
  void registersProfileWithMultipart() throws Exception {
    // given
    MockMultipartFile requestPart =
        new MockMultipartFile(
            "request",
            "request.json",
            MediaType.APPLICATION_JSON_VALUE,
            """
                                    {"nickname":"집중토모","agreements":{"age14OrOlder":true,"termsAgreed":true,"privacyAgreed":true}}
                                    """
                .getBytes(StandardCharsets.UTF_8));
    when(userSignupFacade.completeSignup(
            eq("Bearer signup-jwt"), eq("집중토모"), eq(true), eq(true), eq(true), isNull()))
        .thenReturn(
            new UserSignupFacade.SignupResult(
                new TokenRefreshResult("access", "refresh", 3600, 604800),
                "집중토모",
                "https://example.com/default.png"));

    // then
    mockMvc
        .perform(
            multipart("/api/v1/users/me/profile")
                .file(requestPart)
                .header(HttpHeaders.AUTHORIZATION, "Bearer signup-jwt"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.user.nickname").value("집중토모"))
        .andExpect(jsonPath("$.data.accessToken").value("access"));
  }

  @Test
  @DisplayName("이미지 파일을 2개 전달하면 400 INVALID_IMAGE_FILE을 반환한다")
  void rejectsMultipleProfileImages() throws Exception {
    // given
    MockMultipartFile requestPart =
        new MockMultipartFile(
            "request",
            "request.json",
            MediaType.APPLICATION_JSON_VALUE,
            """
                                        {
                                          "nickname": "집중토모",
                                          "agreements": {
                                            "age14OrOlder": true,
                                            "termsAgreed": true,
                                            "privacyAgreed": true
                                          }
                                        }
                                        """
                .getBytes(StandardCharsets.UTF_8));

    MockMultipartFile first =
        new MockMultipartFile("file", "first.png", "image/png", new byte[] {1});

    MockMultipartFile second =
        new MockMultipartFile("file", "second.png", "image/png", new byte[] {2});

    // then
    mockMvc
        .perform(
            multipart("/api/v1/users/me/profile")
                .file(requestPart)
                .file(first)
                .file(second)
                .header(HttpHeaders.AUTHORIZATION, "Bearer signup-jwt"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.code").value("INVALID_IMAGE_FILE"));

    verifyNoInteractions(userSignupFacade);
  }

  @Test
  @DisplayName("업로드 용량 초과 예외는 413 IMAGE_FILE_TOO_LARGE를 반환한다")
  void returnsImageTooLargeError() throws Exception {
    // given
    MockMultipartFile requestPart =
        new MockMultipartFile(
            "request",
            "request.json",
            MediaType.APPLICATION_JSON_VALUE,
            """
                                        {
                                          "nickname": "집중토모",
                                          "agreements": {
                                            "age14OrOlder": true,
                                            "termsAgreed": true,
                                            "privacyAgreed": true
                                          }
                                        }
                                        """
                .getBytes(StandardCharsets.UTF_8));

    when(userSignupFacade.completeSignup(
            eq("Bearer signup-jwt"), eq("집중토모"), eq(true), eq(true), eq(true), isNull()))
        .thenThrow(new MaxUploadSizeExceededException(5L * 1024 * 1024));

    // then
    mockMvc
        .perform(
            multipart("/api/v1/users/me/profile")
                .file(requestPart)
                .header(HttpHeaders.AUTHORIZATION, "Bearer signup-jwt"))
        .andExpect(status().is(413))
        .andExpect(jsonPath("$.error.code").value("IMAGE_FILE_TOO_LARGE"))
        .andExpect(jsonPath("$.meta.requestId").exists());
  }

  @Test
  @DisplayName("탈퇴 API는 기존 Access Token의 세션과 신규 인가 코드를 전달하고 data를 생략한다")
  void withdrawsAuthenticatedUser() throws Exception {
    // given
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);

    // when
    ResultActions result =
        mockMvc.perform(
            post(PATH + "/withdrawal")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                                    {"authorizationCode":"new-code","redirectUri":"http://localhost:5173"}
                                    """));

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.success").value(true))
        .andExpect(jsonPath("$.data").doesNotExist())
        .andExpect(jsonPath("$.meta.requestId").exists())
        .andExpect(jsonPath("$.meta.timestamp").isNotEmpty());

    verify(userWithdrawalFacade)
        .withdraw(USER_ID, SESSION_ID, "new-code", null, "http://localhost:5173");
  }

  @Test
  @DisplayName("회원 탈퇴에는 기존 Access Token 인증이 필요하다")
  void rejectsUnauthenticatedWithdrawal() throws Exception {
    // when
    ResultActions result =
        mockMvc.perform(
            post(PATH + "/withdrawal")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                                    {"authorizationCode":"new-code"}
                                    """));

    // then
    result
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("INVALID_ACCESS_TOKEN"));

    verifyNoInteractions(userWithdrawalFacade);
  }

  @Test
  @DisplayName("PATCH 프로필의 문자열 Boolean은 400 INVALID_REQUEST로 거부한다")
  void rejectsCoercedResetValue() throws Exception {
    // given
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);
    MockMultipartFile body =
        new MockMultipartFile(
            "request",
            "",
            MediaType.APPLICATION_JSON_VALUE,
            "{\"resetProfileImage\":\"true\"}".getBytes(StandardCharsets.UTF_8));

    // when
    ResultActions result =
        mockMvc.perform(
            multipart(HttpMethod.PATCH, PATH + "/profile")
                .file(body)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken()));

    // then
    result
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));

    verifyNoInteractions(userProfileFacade);
  }

  @Test
  @DisplayName("PATCH 프로필에서 닉네임만 전달하면 나머지 필드를 유지하도록 위임한다")
  void updatesNicknameOnly() throws Exception {
    // given
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);
    MockMultipartFile body =
        new MockMultipartFile(
            "request",
            "",
            MediaType.APPLICATION_JSON_VALUE,
            "{\"nickname\":\"NewTomo\"}".getBytes(StandardCharsets.UTF_8));

    // when
    ResultActions result =
        mockMvc.perform(
            multipart(HttpMethod.PATCH, PATH + "/profile")
                .file(body)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken()));

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.success").value(true))
        .andExpect(jsonPath("$.data").doesNotExist())
        .andExpect(jsonPath("$.meta.requestId").exists())
        .andExpect(jsonPath("$.meta.timestamp").isNotEmpty());

    verify(userProfileFacade).updateProfile(USER_ID, "NewTomo", false, null);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "{\"authorizationCode\":null}",
        "{\"authorizationCode\":\" \"}",
        "{\"authorizationCode\":\"new-code\",\"codeVerifier\":\" \"}",
        "{\"authorizationCode\":\"new-code\",\"redirectUri\":123}"
      })
  @DisplayName("인가 코드 누락·공백, PKCE 공백 또는 잘못된 URI 타입은 탈퇴 Facade 호출 전에 거부한다")
  void rejectsInvalidWithdrawalRequest(String body) throws Exception {
    // given
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);

    // when
    ResultActions result =
        mockMvc.perform(
            post(PATH + "/withdrawal")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));

    // then
    result
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
    verifyNoInteractions(userWithdrawalFacade);
  }

  @Test
  @DisplayName("프로필 수정 JSON 파트의 Content-Type이 올바르지 않으면 415 INVALID_REQUEST를 반환한다")
  void rejectsUnsupportedProfileRequestPartContentType() throws Exception {
    // given
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);
    MockMultipartFile body =
        new MockMultipartFile(
            "request",
            "request.json",
            MediaType.TEXT_PLAIN_VALUE,
            "{\"nickname\":\"NewTomo\"}".getBytes(StandardCharsets.UTF_8));

    // when
    ResultActions result =
        mockMvc.perform(
            multipart(HttpMethod.PATCH, PATH + "/profile")
                .file(body)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken()));

    // then
    result
        .andExpect(status().isUnsupportedMediaType())
        .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"))
        .andExpect(jsonPath("$.meta.requestId").exists());
    verifyNoInteractions(userProfileFacade);
  }

  @Test
  @DisplayName("탈퇴 요청 Content-Type이 올바르지 않으면 415 INVALID_REQUEST를 반환한다")
  void rejectsUnsupportedWithdrawalContentType() throws Exception {
    // given
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);

    // when
    ResultActions result =
        mockMvc.perform(
            post(PATH + "/withdrawal")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken())
                .contentType(MediaType.TEXT_PLAIN)
                .content("{\"authorizationCode\":\"new-code\"}"));

    // then
    result
        .andExpect(status().isUnsupportedMediaType())
        .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"))
        .andExpect(jsonPath("$.meta.requestId").exists());
    verifyNoInteractions(userWithdrawalFacade);
  }

  private String accessToken() {
    return accessTokenProvider.issue(USER_ID, SESSION_ID, NOW.plusSeconds(600));
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class JwtTestConfig {
    @Bean
    AccessTokenProvider accessTokenProvider() {
      return new AccessTokenProvider(
          Jwts.SIG.HS256.key().build(), Clock.fixed(NOW, ZoneOffset.UTC));
    }
  }

  @Test
  @DisplayName("유효한 JWT와 Boolean으로 To-do 알림 수신 설정을 변경한다")
  void updatesNotificationSettings() throws Exception {
    // given
    String token = accessToken();
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);

    // when
    ResultActions result =
        mockMvc.perform(
            patch(PATH + "/notification-settings")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"notificationEnabled\":false}"));

    // then
    result.andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true));
    verify(notificationSettingsAccessService).updateSettings(USER_ID, false, null);
  }

  @Test
  @DisplayName("수신 설정의 동시 요청 충돌은 공통 409 응답을 반환한다")
  void returnsSettingsConflict() throws Exception {
    // given
    String token = accessToken();
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);
    doThrow(new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT))
        .when(notificationSettingsAccessService)
        .updateSettings(USER_ID, false, null);

    // when
    ResultActions result =
        mockMvc.perform(
            patch(PATH + "/notification-settings")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"notificationEnabled\":false}"));

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("CONCURRENT_REQUEST_CONFLICT"));
  }

  @Test
  @DisplayName("수신 설정의 문자열·숫자·누락·중복 Boolean을 400으로 거부한다")
  void rejectsInvalidNotificationSettings() throws Exception {
    // given
    String token = accessToken();
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);
    String[] invalid = {
      "{}",
      "{\"notificationEnabled\":null}",
      "{\"pushEnabled\":null}",
      "{\"pushEnabled\":1}",
      "{\"pushEnabled\":\"true\"}",
      "{\"notificationEnabled\":1}",
      "{\"notificationEnabled\":\"true\"}",
      "{\"notificationEnabled\":true,\"notificationEnabled\":false}",
      "null",
      "[]",
      "{\"systemEnabled\":false}",
      "{\"notificationEnabled\":true} {}",
      "{\"pushEnabled\":false} true",
      "{\"notificationEnabled\":true} junk"
    };

    for (String body : invalid) {
      // when
      ResultActions result =
          mockMvc.perform(
              patch(PATH + "/notification-settings")
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body));

      // then
      result
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
    }
    verifyNoInteractions(notificationSettingsAccessService);
  }

  @Test
  @DisplayName("계정 푸시 설정만 전달하면 기존 To-do 설정은 변경하지 않는다")
  void updatesPushSettingOnly() throws Exception {
    // given
    String token = accessToken();
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);

    // when
    ResultActions result =
        mockMvc.perform(
            patch(PATH + "/notification-settings")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"pushEnabled\":true}"));

    // then
    result.andExpect(status().isOk());
    verify(notificationSettingsAccessService).updateSettings(USER_ID, null, true);
  }

  @Test
  @DisplayName("JWT에서 확인한 세션에 FID를 등록하고 서버 버전을 반환한다")
  void registersPushInstallation() throws Exception {
    // given
    String token = accessToken();
    String fid = "c123456789012345678901";
    String version = "2026-12-05T14:30Z";
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);
    when(loginSessionService.updatePushRegistration(USER_ID, SESSION_ID, fid, null))
        .thenReturn(version);

    // when
    ResultActions result =
        mockMvc.perform(
            patch(PATH + "/push-registration")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fid\":\"" + fid + "\",\"expectedVersion\":null}"));

    // then
    result.andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(version));
    verify(loginSessionService).updatePushRegistration(USER_ID, SESSION_ID, fid, null);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "{\"fid\":null}",
        "{\"fid\":1,\"expectedVersion\":null}",
        "{\"fid\":null,\"expectedVersion\":false}",
        "{\"fid\":null,\"fid\":null,\"expectedVersion\":null}",
        "{\"fid\":null,\"expectedVersion\":null,\"userId\":\"other\"}",
        "null",
        "[]",
        "{\"fid\":null,\"expectedVersion\":null} {}",
        "{\"fid\":null,\"expectedVersion\":null} true",
        "{\"fid\":null,\"expectedVersion\":null} junk"
      })
  @DisplayName("등록 요청의 필수 필드 누락·중복·형식 오류·임의 소유자 전달을 거부한다")
  void rejectsInvalidPushRegistration(String body) throws Exception {
    // given
    String token = accessToken();
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);

    // when
    ResultActions result =
        mockMvc.perform(
            patch(PATH + "/push-registration")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));

    // then
    result
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
    verify(loginSessionService, never())
        .updatePushRegistration(
            anyString(), anyLong(),
            nullable(String.class), nullable(String.class));
  }

  @Test
  @DisplayName("인증 없이 등록을 변경할 수 없다")
  void rejectsUnauthenticatedPushRegistration() throws Exception {
    // when & then
    mockMvc
        .perform(
            patch(PATH + "/push-registration")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fid\":null,\"expectedVersion\":null}"))
        .andExpect(status().isUnauthorized());
    verifyNoInteractions(loginSessionService);
  }

  @Test
  @DisplayName("최신 버전과 다른 등록 해제 요청은 기존 공통 409 오류를 반환한다")
  void rejectsStalePushRegistration() throws Exception {
    // given
    String token = accessToken();
    String version = "2026-12-05T14:30Z";
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);
    when(loginSessionService.updatePushRegistration(USER_ID, SESSION_ID, null, version))
        .thenThrow(new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT));

    // when
    ResultActions result =
        mockMvc.perform(
            patch(PATH + "/push-registration")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fid\":null,\"expectedVersion\":\"" + version + "\"}"));

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("CONCURRENT_REQUEST_CONFLICT"));
  }

  @Test
  @DisplayName("지원하지 않는 Content-Type의 푸시 등록은 415로 거부한다")
  void rejectsUnsupportedPushRegistrationContentType() throws Exception {
    // given
    String token = accessToken();
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);

    // when
    ResultActions result =
        mockMvc.perform(
            patch(PATH + "/push-registration")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.TEXT_PLAIN)
                .content("{\"fid\":null,\"expectedVersion\":null}"));

    // then
    result
        .andExpect(status().isUnsupportedMediaType())
        .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
  }
}
