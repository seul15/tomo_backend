package com.tomo.qa.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.common.exception.ErrorCode;
import com.tomo.user.entity.AgreementType;
import com.tomo.user.entity.DocumentPublicationStatus;
import com.tomo.user.entity.DocumentVersion;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.entity.User;
import com.tomo.user.entity.UserAgreement;
import com.tomo.user.exception.ProfileImageErrorCode;
import com.tomo.user.exception.UserErrorCode;
import com.tomo.user.repository.DocumentVersionRepository;
import com.tomo.user.repository.UserAgreementRepository;
import io.swagger.v3.oas.annotations.Operation;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

class CommonQaIntegrationTest extends UserQaSupport {
  private static final String API = "/api/v1";
  private static final String WITHDRAWAL = PROFILE + "/withdrawal";
  private static final Pattern ERROR = Pattern.compile("`([45][0-9]{2}) ([A-Z0-9_]+)`");

  @Autowired private UserAgreementRepository agreements;
  @Autowired private DocumentVersionRepository documents;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping mappings;

  private Map<String, HandlerMethod> endpoints() {
    Map<String, HandlerMethod> routes = new TreeMap<>();
    mappings
        .getHandlerMethods()
        .forEach(
            (mapping, handler) -> {
              for (String path : mapping.getPatternValues()) {
                if (path.startsWith(API + "/")) {
                  for (RequestMethod method : mapping.getMethodsCondition().getMethods()) {
                    routes.put(method.name() + " " + path.substring(API.length()), handler);
                  }
                }
              }
            });
    return routes;
  }

  @DisplayName("BE-EDGE-33: API별 오류 계약과 인증·입력 검증 우선순위를 확인한다")
  @ParameterizedTest(name = "BE-EDGE-33: {0}")
  @MethodSource("apiErrorCases")
  void beEdge33ErrorContract(
      String method, String path, List<String> expected, List<String> requirements)
      throws Exception {
    // given
    String route = method + " " + path;
    HandlerMethod handler = endpoints().get(route);
    assertThat(handler).as(route).isNotNull();
    Operation operation = handler.getMethodAnnotation(Operation.class);
    assertThat(operation).as(route).isNotNull();
    String[] sections = operation.description().split("### 오류 코드", 2);
    assertThat(sections).as(route).hasSize(2);
    List<String> documented =
        ERROR.matcher(sections[1]).results().map(m -> m.group(1) + ":" + m.group(2)).toList();

    // when
    ResultActions result = invalidRequest(route, method, path);

    // then
    assertThat(requirements)
        .isNotEmpty()
        .doesNotHaveDuplicates()
        .allMatch(id -> id.matches("REQ-[0-9]{3}"));
    assertThat(documented).containsExactlyInAnyOrderElementsOf(expected);
    ErrorCode code =
        switch (route) {
          case "POST /auth/google", "POST /auth/kakao" -> CommonErrorCode.INVALID_REQUEST;
          case "POST /auth/refresh" -> AuthErrorCode.INVALID_REFRESH_TOKEN;
          case "GET /auth/nickname", "POST /users/me/profile" -> AuthErrorCode.INVALID_SIGNUP_TOKEN;
          default -> AuthErrorCode.INVALID_ACCESS_TOKEN;
        };
    assertThat(documented).contains(code.httpStatus() + ":" + code.code());
    assertError(result, code.httpStatus(), code);
  }

  private static Stream<Arguments> apiErrorCases() {
    return apiContracts().stream()
        .map(
            contract ->
                Arguments.of(
                    Named.of(contract.scenario(), contract.method()),
                    contract.path(),
                    contract.errors(),
                    contract.requirements()));
  }

  private record ApiContract(
      String scenario, String method, String path, List<String> errors, List<String> requirements) {
    String route() {
      return method + " " + path;
    }
  }

  // 카테고리는 할 일 분류를 지원하며 가입 닉네임 오류와 세션 경합은 현재 API 명세를 따른다.
  private static List<ApiContract> apiContracts() {
    return List.of(
        new ApiContract(
            "액세스 토큰 없이 카테고리를 삭제하면 401 오류를 반환한다",
            "DELETE",
            "/category/{categoryId}",
            List.of(
                "400:INVALID_CATEGORY_ID",
                "401:INVALID_ACCESS_TOKEN",
                "403:CATEGORY_DELETE_FORBIDDEN",
                "404:CATEGORY_NOT_FOUND",
                "409:CATEGORY_DELETE_CONFLICT",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-012")),
        new ApiContract(
            "액세스 토큰 없이 할 일을 삭제하면 401 오류를 반환한다",
            "DELETE",
            "/todos/{todoId}",
            List.of(
                "400:INVALID_TODO_ID",
                "401:INVALID_ACCESS_TOKEN",
                "403:TODO_DELETE_FORBIDDEN",
                "404:TODO_NOT_FOUND",
                "409:TODO_DELETE_CONFLICT",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-013")),
        new ApiContract(
            "가입 토큰과 액세스 토큰 없이 닉네임 중복을 확인하면 401 오류를 반환한다",
            "GET",
            "/auth/nickname",
            List.of(
                "400:INVALID_NICKNAME",
                "401:INVALID_SIGNUP_TOKEN",
                "401:INVALID_ACCESS_TOKEN",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-003", "REQ-006")),
        new ApiContract(
            "액세스 토큰 없이 캘린더에서 날짜별 할 일을 조회하면 401 오류를 반환한다",
            "GET",
            "/calendar",
            List.of("400:INVALID_REQUEST", "401:INVALID_ACCESS_TOKEN", "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-015", "REQ-060")),
        new ApiContract(
            "액세스 토큰 없이 카테고리 목록을 조회하면 401 오류를 반환한다",
            "GET",
            "/category",
            List.of(
                "401:INVALID_ACCESS_TOKEN",
                "403:CATEGORY_VIEW_FORBIDDEN",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-010", "REQ-011", "REQ-012")),
        new ApiContract(
            "액세스 토큰 없이 집중 기록의 상세 정보를 조회하면 401 오류를 반환한다",
            "GET",
            "/focus-records/{recordId}",
            List.of(
                "400:INVALID_RECORD_ID",
                "401:INVALID_ACCESS_TOKEN",
                "403:FOCUS_RECORD_VIEW_FORBIDDEN",
                "404:FOCUS_RECORD_NOT_FOUND",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-053")),
        new ApiContract(
            "액세스 토큰 없이 진행 중인 집중 세션을 조회하면 401 오류를 반환한다",
            "GET",
            "/focus-sessions/active",
            List.of(
                "401:INVALID_ACCESS_TOKEN",
                "403:FOCUS_SESSION_VIEW_FORBIDDEN",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-019", "REQ-023")),
        new ApiContract(
            "액세스 토큰 없이 집중 세션 목록을 조회하면 401 오류를 반환한다",
            "GET",
            "/focus-sessions/sessionList",
            List.of("400:INVALID_REQUEST", "401:INVALID_ACCESS_TOKEN", "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-007", "REQ-009", "REQ-022", "REQ-053")),
        new ApiContract(
            "액세스 토큰 없이 특정 집중 세션의 상세 기록을 조회하면 401 오류를 반환한다",
            "GET",
            "/focus-sessions/sessionList/{sessionId}",
            List.of(
                "400:INVALID_SESSION_ID",
                "401:INVALID_ACCESS_TOKEN",
                "403:FOCUS_SESSION_RECORD_VIEW_FORBIDDEN",
                "404:FOCUS_SESSION_NOT_FOUND",
                "409:FOCUS_SESSION_RECORD_NOT_READY",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-022", "REQ-049", "REQ-053")),
        new ApiContract(
            "액세스 토큰 없이 알림 목록을 조회하면 401 오류를 반환한다",
            "GET",
            "/notifications",
            List.of("400:INVALID_REQUEST", "401:INVALID_ACCESS_TOKEN", "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-061", "REQ-065", "REQ-066")),
        new ApiContract(
            "액세스 토큰 없이 기간별 집중 통계를 조회하면 401 오류를 반환한다",
            "GET",
            "/statistics/focus",
            List.of("400:INVALID_REQUEST", "401:INVALID_ACCESS_TOKEN", "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-007", "REQ-054", "REQ-060")),
        new ApiContract(
            "액세스 토큰 없이 할 일 목록을 조회하면 401 오류를 반환한다",
            "GET",
            "/todos",
            List.of("400:INVALID_REQUEST", "401:INVALID_ACCESS_TOKEN", "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-007", "REQ-011")),
        new ApiContract(
            "액세스 토큰 없이 할 일의 상세 정보를 조회하면 401 오류를 반환한다",
            "GET",
            "/todos/{todoId}",
            List.of(
                "400:INVALID_TODO_ID",
                "401:INVALID_ACCESS_TOKEN",
                "403:TODO_VIEW_FORBIDDEN",
                "404:TODO_NOT_FOUND",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-011")),
        new ApiContract(
            "액세스 토큰 없이 내 프로필을 조회하면 401 오류를 반환한다",
            "GET",
            "/users/me",
            List.of(
                "401:INVALID_ACCESS_TOKEN",
                "403:PROFILE_VIEW_FORBIDDEN",
                "404:RESOURCE_NOT_FOUND",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-006", "REQ-067")),
        new ApiContract(
            "액세스 토큰 없이 카테고리를 수정하면 401 오류를 반환한다",
            "PATCH",
            "/category/{categoryId}",
            List.of(
                "400:INVALID_REQUEST",
                "401:INVALID_ACCESS_TOKEN",
                "403:CATEGORY_UPDATE_FORBIDDEN",
                "404:CATEGORY_NOT_FOUND",
                "409:CATEGORY_ALREADY_EXISTS",
                "409:CATEGORY_UPDATE_CONFLICT",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-012")),
        new ApiContract(
            "액세스 토큰 없이 집중 회고를 수정하면 401 오류를 반환한다",
            "PATCH",
            "/focus-records/{recordId}/reflection",
            List.of(
                "400:INVALID_REQUEST",
                "401:INVALID_ACCESS_TOKEN",
                "403:FOCUS_RECORD_UPDATE_FORBIDDEN",
                "404:FOCUS_RECORD_NOT_FOUND",
                "409:FOCUS_RECORD_UPDATE_CONFLICT",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-052")),
        new ApiContract(
            "액세스 토큰 없이 집중 세션의 상태를 변경하면 401 오류를 반환한다",
            "PATCH",
            "/focus-sessions/{sessionId}/status",
            List.of(
                "400:INVALID_REQUEST",
                "401:INVALID_ACCESS_TOKEN",
                "403:FOCUS_SESSION_STATUS_UPDATE_FORBIDDEN",
                "404:FOCUS_SESSION_NOT_FOUND",
                "409:INVALID_FOCUS_SESSION_STATE",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-019", "REQ-021", "REQ-049")),
        new ApiContract(
            "액세스 토큰 없이 집중 세션에 연결한 할 일을 변경하면 401 오류를 반환한다",
            "PATCH",
            "/focus-sessions/{sessionId}/todo",
            List.of(
                "400:INVALID_REQUEST",
                "401:INVALID_ACCESS_TOKEN",
                "403:FOCUS_SESSION_TODO_LINK_FORBIDDEN",
                "404:FOCUS_SESSION_NOT_FOUND",
                "404:TODO_NOT_FOUND",
                "409:FOCUS_SESSION_TODO_LINK_CONFLICT",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-017")),
        new ApiContract(
            "액세스 토큰 없이 모든 알림을 읽음 처리하면 401 오류를 반환한다",
            "PATCH",
            "/notifications/read-all",
            List.of(
                "401:INVALID_ACCESS_TOKEN",
                "409:CONCURRENT_REQUEST_CONFLICT",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-066")),
        new ApiContract(
            "액세스 토큰 없이 개별 알림을 읽음 처리하면 401 오류를 반환한다",
            "PATCH",
            "/notifications/{notificationId}/read",
            List.of(
                "400:INVALID_NOTIFICATION_ID",
                "401:INVALID_ACCESS_TOKEN",
                "403:NOTIFICATION_READ_FORBIDDEN",
                "404:NOTIFICATION_NOT_FOUND",
                "409:CONCURRENT_REQUEST_CONFLICT",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-066")),
        new ApiContract(
            "액세스 토큰 없이 할 일을 수정하면 401 오류를 반환한다",
            "PATCH",
            "/todos/{todoId}",
            List.of(
                "400:INVALID_REQUEST",
                "401:INVALID_ACCESS_TOKEN",
                "403:TODO_UPDATE_FORBIDDEN",
                "404:TODO_NOT_FOUND",
                "409:TODO_UPDATE_CONFLICT",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-012", "REQ-061")),
        new ApiContract(
            "액세스 토큰 없이 할 일의 완료 상태를 변경하면 401 오류를 반환한다",
            "PATCH",
            "/todos/{todoId}/completion",
            List.of(
                "400:INVALID_REQUEST",
                "401:INVALID_ACCESS_TOKEN",
                "403:TODO_COMPLETION_FORBIDDEN",
                "404:TODO_NOT_FOUND",
                "409:TODO_STATE_CONFLICT",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-014")),
        new ApiContract(
            "액세스 토큰 없이 알림 수신 설정을 변경하면 401 오류를 반환한다",
            "PATCH",
            "/users/me/notification-settings",
            List.of(
                "400:INVALID_REQUEST",
                "401:INVALID_ACCESS_TOKEN",
                "409:CONCURRENT_REQUEST_CONFLICT",
                "415:INVALID_REQUEST",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-067")),
        new ApiContract(
            "액세스 토큰 없이 내 프로필을 수정하면 401 오류를 반환한다",
            "PATCH",
            "/users/me/profile",
            List.of(
                "400:INVALID_REQUEST",
                "400:INVALID_IMAGE_FILE",
                "401:INVALID_ACCESS_TOKEN",
                "403:PROFILE_UPDATE_FORBIDDEN",
                "409:DUPLICATE_NICKNAME",
                "409:CONCURRENT_REQUEST_CONFLICT",
                "413:IMAGE_FILE_TOO_LARGE",
                "415:UNSUPPORTED_IMAGE_FORMAT",
                "415:INVALID_REQUEST",
                "500:IMAGE_UPLOAD_FAILED",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-006")),
        new ApiContract(
            "액세스 토큰 없이 기기의 푸시 등록 정보를 변경하면 401 오류를 반환한다",
            "PATCH",
            "/users/me/push-registration",
            List.of(
                "400:INVALID_REQUEST",
                "401:INVALID_ACCESS_TOKEN",
                "409:CONCURRENT_REQUEST_CONFLICT",
                "409:RESOURCE_CONFLICT",
                "415:INVALID_REQUEST",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-067")),
        new ApiContract(
            "구글 인가 코드에 공백만 입력하면 400 오류를 반환한다",
            "POST",
            "/auth/google",
            List.of(
                "400:INVALID_REQUEST",
                "401:OAUTH_AUTHENTICATION_FAILED",
                "403:SOCIAL_LOGIN_FORBIDDEN",
                "409:CONCURRENT_REQUEST_CONFLICT",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-001")),
        new ApiContract(
            "카카오 인가 코드에 공백만 입력하면 400 오류를 반환한다",
            "POST",
            "/auth/kakao",
            List.of(
                "400:INVALID_REQUEST",
                "401:OAUTH_AUTHENTICATION_FAILED",
                "403:SOCIAL_LOGIN_FORBIDDEN",
                "409:CONCURRENT_REQUEST_CONFLICT",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-002")),
        new ApiContract(
            "액세스 토큰 없이 로그아웃을 요청하면 401 오류를 반환한다",
            "POST",
            "/auth/logout",
            List.of(
                "401:INVALID_ACCESS_TOKEN",
                "409:SESSION_STATE_CONFLICT",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-004")),
        new ApiContract(
            "리프레시 토큰 없이 토큰 재발급을 요청하면 401 오류를 반환한다",
            "POST",
            "/auth/refresh",
            List.of(
                "401:INVALID_REFRESH_TOKEN",
                "403:TOKEN_REFRESH_FORBIDDEN",
                "409:SESSION_STATE_CONFLICT",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-001", "REQ-002")),
        new ApiContract(
            "액세스 토큰 없이 카테고리를 생성하면 401 오류를 반환한다",
            "POST",
            "/category",
            List.of(
                "400:INVALID_CATEGORY_NAME",
                "401:INVALID_ACCESS_TOKEN",
                "403:CATEGORY_CREATE_FORBIDDEN",
                "409:CATEGORY_ALREADY_EXISTS",
                "409:CONCURRENT_REQUEST_CONFLICT",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-010", "REQ-012")),
        new ApiContract(
            "액세스 토큰 없이 집중 세션의 회고를 등록하면 401 오류를 반환한다",
            "POST",
            "/focus-records/{sessionId}/reflection",
            List.of(
                "400:INVALID_REQUEST",
                "401:INVALID_ACCESS_TOKEN",
                "403:FOCUS_RECORD_CREATE_FORBIDDEN",
                "404:FOCUS_SESSION_NOT_FOUND",
                "409:FOCUS_RECORD_ALREADY_EXISTS",
                "409:FOCUS_SESSION_NOT_COMPLETED",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-051")),
        new ApiContract(
            "액세스 토큰 없이 집중 세션을 시작하면 401 오류를 반환한다",
            "POST",
            "/focus-sessions",
            List.of(
                "400:INVALID_REQUEST",
                "401:INVALID_ACCESS_TOKEN",
                "403:FOCUS_SESSION_CREATE_FORBIDDEN",
                "403:TODO_ACCESS_FORBIDDEN",
                "404:TODO_NOT_FOUND",
                "409:FOCUS_SESSION_ALREADY_ACTIVE",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-016", "REQ-017", "REQ-018", "REQ-023")),
        new ApiContract(
            "액세스 토큰 없이 집중 세션을 연장하면 401 오류를 반환한다",
            "POST",
            "/focus-sessions/{sessionId}/extension",
            List.of(
                "400:INVALID_REQUEST",
                "401:INVALID_ACCESS_TOKEN",
                "403:FOCUS_SESSION_EXTEND_FORBIDDEN",
                "404:FOCUS_SESSION_NOT_FOUND",
                "409:FOCUS_SESSION_EXTENSION_CONFLICT",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-020")),
        new ApiContract(
            "액세스 토큰 없이 할 일을 등록하면 401 오류를 반환한다",
            "POST",
            "/todos",
            List.of(
                "400:INVALID_REQUEST",
                "401:INVALID_ACCESS_TOKEN",
                "403:TODO_CREATE_FORBIDDEN",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-010", "REQ-061")),
        new ApiContract(
            "유효하지 않은 가입 토큰으로 프로필을 등록하면 401 오류를 반환한다",
            "POST",
            "/users/me/profile",
            List.of(
                "400:INVALID_REQUEST",
                "400:INVALID_NICKNAME",
                "400:INVALID_IMAGE_FILE",
                "401:INVALID_SIGNUP_TOKEN",
                "403:PROFILE_CREATE_FORBIDDEN",
                "409:DUPLICATE_NICKNAME",
                "409:CONCURRENT_REQUEST_CONFLICT",
                "413:IMAGE_FILE_TOO_LARGE",
                "415:UNSUPPORTED_IMAGE_FORMAT",
                "500:IMAGE_UPLOAD_FAILED",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-003", "REQ-110")),
        new ApiContract(
            "액세스 토큰 없이 회원 탈퇴를 요청하면 401 오류를 반환한다",
            "POST",
            "/users/me/withdrawal",
            List.of(
                "400:INVALID_REQUEST",
                "401:INVALID_ACCESS_TOKEN",
                "403:ACCOUNT_DELETION_FORBIDDEN",
                "409:ACCOUNT_ALREADY_WITHDRAWN",
                "409:CONCURRENT_REQUEST_CONFLICT",
                "415:INVALID_REQUEST",
                "500:INTERNAL_SERVER_ERROR"),
            List.of("REQ-005")));
  }

  private ResultActions invalidRequest(String route, String method, String path) throws Exception {
    return switch (route) {
      case "POST /auth/google" -> login(SocialProvider.GOOGLE, " ");
      case "POST /auth/kakao" -> login(SocialProvider.KAKAO, " ");
      case "POST /users/me/profile" -> signup("invalid", "공통검증");
      default ->
          mockMvc.perform(
              MockMvcRequestBuilders.request(
                      HttpMethod.valueOf(method), API + path.replaceAll("\\{[^}]+\\}", "1"))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{}"));
    };
  }

  private void assertError(ResultActions response, int status, ErrorCode code) throws Exception {
    error(response, status, code.code());
    response.andExpect(jsonPath("$.error.message").value(code.message()));
  }

  @DisplayName("BE-EDGE-33: 프로필 오류와 탈퇴 오류를 분리하고 사용자와 대조군의 상태를 보존한다")
  @ParameterizedTest(name = "BE-EDGE-33: {0}")
  @MethodSource("memberErrors")
  void beEdge33MemberErrors(String scenario, int status, ErrorCode code) throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount other = createAccount();
    User before = getUser(account.userId());
    User control = getUser(other.userId());

    // when
    ResultActions result =
        switch (scenario) {
          case "닉네임 타입 오류" -> edit(account, "{\"nickname\":1}");
          case "기본 이미지 초기화와 파일 동시 요청" ->
              edit(
                  account,
                  "{\"resetProfileImage\":true}",
                  new MockMultipartFile("file", "a.png", "image/png", new byte[] {1}));
          case "프로필 변경 항목 누락" -> edit(account, "{}");
          case "프로필 닉네임 중복" ->
              edit(
                  account,
                  objectMapper
                      .createObjectNode()
                      .put("nickname", control.getNickname())
                      .toString());
          case "프로필 요청 형식" -> jsonPatch(account, PROFILE_EDIT, "{}");
          case "프로필 JSON 파트 형식" ->
              request(
                  account,
                  multipart(HttpMethod.PATCH, PROFILE_EDIT)
                      .file(
                          new MockMultipartFile(
                              "request", "", "text/plain", "{}".getBytes(StandardCharsets.UTF_8))));
          case "빈 이미지" ->
              edit(account, "{}", new MockMultipartFile("file", "a.png", "image/png", new byte[0]));
          case "이미지 용량 초과" ->
              edit(
                  account,
                  "{}",
                  new MockMultipartFile(
                      "file", "a.png", "image/png", new byte[MAX_IMAGE_BYTES + 1]));
          case "이미지 형식 불일치" ->
              edit(
                  account,
                  "{}",
                  new MockMultipartFile("file", "a.jpg", "image/jpeg", new byte[] {1}));
          case "탈퇴 필수 입력 누락" ->
              request(
                  account, post(WITHDRAWAL).contentType(MediaType.APPLICATION_JSON).content("{}"));
          case "탈퇴 요청 형식" ->
              request(account, post(WITHDRAWAL).contentType(MediaType.TEXT_PLAIN).content("{}"));
          default -> throw new IllegalArgumentException(scenario);
        };

    // then
    assertError(result, status, code);
    assertUnchanged(account, before);
    assertUnchanged(other, control);
  }

  private static Stream<Arguments> memberErrors() {
    return Stream.of(
        Arguments.of(
            Named.of("닉네임을 숫자로 보내면 400 오류를 반환한다", "닉네임 타입 오류"),
            400,
            CommonErrorCode.INVALID_REQUEST),
        Arguments.of(
            Named.of("기본 이미지 초기화와 파일 업로드를 함께 요청하면 400 오류를 반환한다", "기본 이미지 초기화와 파일 동시 요청"),
            400,
            CommonErrorCode.INVALID_REQUEST),
        Arguments.of(
            Named.of("변경할 항목 없이 프로필 수정을 요청하면 400 오류를 반환한다", "프로필 변경 항목 누락"),
            400,
            CommonErrorCode.INVALID_REQUEST),
        Arguments.of(
            Named.of("다른 회원이 사용 중인 닉네임으로 변경하면 409 오류를 반환한다", "프로필 닉네임 중복"),
            409,
            UserErrorCode.DUPLICATE_NICKNAME),
        Arguments.of(
            Named.of("프로필 수정 요청을 multipart 대신 JSON으로 보내면 415 오류를 반환한다", "프로필 요청 형식"),
            415,
            CommonErrorCode.INVALID_REQUEST),
        Arguments.of(
            Named.of("프로필 수정 요청의 JSON 파트를 일반 텍스트로 보내면 415 오류를 반환한다", "프로필 JSON 파트 형식"),
            415,
            CommonErrorCode.INVALID_REQUEST),
        Arguments.of(
            Named.of("빈 프로필 이미지 파일을 업로드하면 400 오류를 반환한다", "빈 이미지"),
            400,
            ProfileImageErrorCode.INVALID_IMAGE_FILE),
        Arguments.of(
            Named.of("프로필 이미지가 5MiB를 1바이트 초과하면 413 오류를 반환한다", "이미지 용량 초과"),
            413,
            ProfileImageErrorCode.IMAGE_FILE_TOO_LARGE),
        Arguments.of(
            Named.of("JPEG 형식이 아닌 파일을 JPEG로 올리면 415 오류를 반환한다", "이미지 형식 불일치"),
            415,
            ProfileImageErrorCode.UNSUPPORTED_IMAGE_FORMAT),
        Arguments.of(
            Named.of("인가 코드를 누락한 채 회원 탈퇴를 요청하면 400 오류를 반환한다", "탈퇴 필수 입력 누락"),
            400,
            CommonErrorCode.INVALID_REQUEST),
        Arguments.of(
            Named.of("회원 탈퇴 요청을 일반 텍스트로 보내면 415 오류를 반환한다", "탈퇴 요청 형식"),
            415,
            CommonErrorCode.INVALID_REQUEST));
  }

  private void assertUnchanged(TestAccount account, User before) {
    assertNoProfileChanges(account, before);
    assertThat(getUser(account.userId()).getAccountStatus()).isEqualTo(before.getAccountStatus());
    assertThat(countSessions(account.userId())).isOne();
    assertThat(redis.hasKey(redisKey(account))).isTrue();
    assertThat(countAgreements(account.userId())).isEqualTo(REQUIRED_AGREEMENTS);
  }

  @Test
  @DisplayName("BE-EDGE-33: 닉네임을 수정하면 응답에 data가 없고 다른 회원의 프로필은 유지된다")
  void beEdge33UpdateProfile() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount other = createAccount();
    User control = getUser(other.userId());

    // when
    ResultActions updated = edit(account, "{\"nickname\":\"공통테스트\"}");

    // then
    emptySuccess(updated);
    assertThat(getUser(account.userId()).getNickname()).isEqualTo("공통테스트");
    assertUnchanged(other, control);
  }

  @Test
  @DisplayName("BE-EDGE-33: 탈퇴에 성공하면 응답에 data가 없고 본인의 세션만 폐기된다")
  void beEdge33Withdrawal() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount other = createAccount();
    User control = getUser(other.userId());
    stubSocialIdentity("qa-" + account.userId());

    // when
    ResultActions withdrawn = withdraw(account);

    // then
    emptySuccess(withdrawn);
    assertThat(getUser(account.userId()).getAccountStatus().name()).isEqualTo("DELETE");
    assertThat(countSessions(account.userId())).isZero();
    assertUnchanged(other, control);
  }

  private ResultActions withdraw(TestAccount account) throws Exception {
    String body =
        objectMapper
            .createObjectNode()
            .put("authorizationCode", "withdraw")
            .put("codeVerifier", PKCE)
            .toString();

    return request(account, post(WITHDRAWAL).contentType(MediaType.APPLICATION_JSON).content(body));
  }

  @DisplayName("BE-EDGE-33: 재인증 불일치와 외부 연결 해제 실패를 구분하고 회원을 보존한다")
  @ParameterizedTest(name = "BE-EDGE-33: {0}")
  @MethodSource("withdrawalErrors")
  void beEdge33WithdrawalErrors(String scenario, ErrorCode code) throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount other = createAccount();
    User before = getUser(account.userId());
    User control = getUser(other.userId());
    if (code == UserErrorCode.ACCOUNT_DELETION_FORBIDDEN) {
      stubSocialIdentity("qa-" + other.userId());
    } else {
      stubSocialIdentity("qa-" + account.userId());
      doThrow(new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR))
          .when(oauth)
          .postFormWithoutResponseBody(anyString(), any());
    }

    // when
    ResultActions result = withdraw(account);

    // then
    assertError(result, code.httpStatus(), code);
    assertUnchanged(account, before);
    assertUnchanged(other, control);
  }

  private static Stream<Arguments> withdrawalErrors() {
    return Stream.of(
        Arguments.of(
            Named.of("다른 소셜 계정으로 탈퇴를 재인증하면 403 오류를 반환하고 두 회원을 유지한다", "다른 소셜 계정으로 재인증"),
            UserErrorCode.ACCOUNT_DELETION_FORBIDDEN),
        Arguments.of(
            Named.of("소셜 계정 연결 해제에 실패하면 500 오류를 반환하고 회원을 유지한다", "소셜 연결 해제 실패"),
            CommonErrorCode.INTERNAL_SERVER_ERROR));
  }

  // REQ-107~109는 프론트 src/app/router.tsx의 /, /privacy, /terms에서 제공한다.
  // REQ-007은 getTodoProgress와 countPomodoros로 계산하며 REQ-009는 최근 기록만 포함한다.
  // REQ-060의 날짜별 할 일은 캘린더로, 순공시간은 통계 API의 DAY 조건으로 조회한다.
  @Test
  @DisplayName("BE-EDGE-44: MVP 요구사항에 연결한 36개 API의 경로와 HTTP 메서드가 실제 등록 정보와 일치한다")
  void beEdge44MvpRoutes() {
    // given
    List<ApiContract> contracts = apiContracts();
    List<String> expected = contracts.stream().map(ApiContract::route).toList();

    // when
    Set<String> actual = endpoints().keySet();
    Set<String> linked =
        contracts.stream()
            .flatMap(contract -> contract.requirements().stream())
            .collect(Collectors.toSet());

    // then
    assertThat(expected).hasSize(36).doesNotHaveDuplicates();
    assertThat(actual).containsExactlyInAnyOrderElementsOf(expected);
    assertThat(linked)
        .containsExactlyInAnyOrder(
            "REQ-001", "REQ-002", "REQ-003", "REQ-004", "REQ-005", "REQ-006", "REQ-007", "REQ-009",
            "REQ-010", "REQ-011", "REQ-012", "REQ-013", "REQ-014", "REQ-015", "REQ-016", "REQ-017",
            "REQ-018", "REQ-019", "REQ-020", "REQ-021", "REQ-022", "REQ-023", "REQ-049", "REQ-051",
            "REQ-052", "REQ-053", "REQ-054", "REQ-060", "REQ-061", "REQ-065", "REQ-066", "REQ-067",
            "REQ-110");
  }

  @Test
  @DisplayName("BE-EDGE-44: 같은 날짜의 할 일과 캘린더를 조회하면 본인의 해당 날짜 할 일만 표시된다")
  void beEdge44Calendar() throws Exception {
    // given
    TestAccount account = createAccount();
    TestAccount other = createAccount();
    LocalDate today = LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
    createTodo(account, today, "오늘공부");
    createTodo(account, today.plusDays(1), "내일공부");
    createTodo(other, today, "대조군공부");

    // when
    String date = today.toString();
    JsonNode todos =
        success(request(account, get(API + "/todos").param("date", date))).at("/data/todo");
    JsonNode calendar =
        success(
                request(
                    account,
                    get(API + "/calendar").param("startDate", date).param("endDate", date)))
            .at("/data/todo");

    // then
    assertThat(todos.isArray()).isTrue();
    assertThat(todos.size()).isOne();
    assertThat(calendar.isArray()).isTrue();
    assertThat(calendar.size()).isOne();
    assertThat(todos.at("/0/title").asText()).isEqualTo("오늘공부");
    assertThat(todos.at("/0/todoId").isIntegralNumber()).isTrue();
    assertThat(calendar.at("/0/todoId")).isEqualTo(todos.at("/0/todoId"));
    assertThat(calendar.at("/0/date").asText()).isEqualTo(date);
  }

  private void createTodo(TestAccount account, LocalDate date, String title) throws Exception {
    String body =
        objectMapper
            .createObjectNode()
            .put("title", title)
            .put("name", "전공")
            .put("priority", "HIGH")
            .put("dueDate", date.toString())
            .put("estimatedMinutes", 30)
            .toString();
    emptySuccess(
        request(
            account, post(API + "/todos").contentType(MediaType.APPLICATION_JSON).content(body)));
  }

  @Test
  @DisplayName("BE-EDGE-44: 학습 기록이 없으면 오늘 순공시간은 0이고 오늘과 이번 주의 세션 목록은 비어 있다")
  void beEdge44Home() throws Exception {
    // given
    TestAccount account = createAccount();

    // when
    JsonNode stats =
        success(request(account, get(API + "/statistics/focus").param("period", "DAY")));
    JsonNode today = sessions(account, "DAY");
    JsonNode recent = sessions(account, "WEEK");

    // then
    assertThat(stats.at("/data/summary/focusSeconds").isIntegralNumber()).isTrue();
    assertThat(stats.at("/data/summary/focusSeconds").longValue()).isZero();
    assertThat(today.isArray()).isTrue();
    assertThat(today.size()).isZero();
    assertThat(recent.isArray()).isTrue();
    assertThat(recent.size()).isZero();
  }

  private JsonNode sessions(TestAccount account, String period) throws Exception {
    return success(
            request(account, get(API + "/focus-sessions/sessionList").param("period", period)))
        .at("/data/session");
  }

  @Test
  @DisplayName("BE-EDGE-44: 최초 가입 시 가입자에게만 필수 동의 3건과 적용 문서 버전 및 동의 시각을 저장한다")
  void beEdge44Agreements() throws Exception {
    // given
    String id = createPendingUser(SocialProvider.GOOGLE);
    String other = createPendingUser(SocialProvider.KAKAO);
    String token = signupTokens.issue(id);
    assertThat(countAgreements(id)).isZero();

    // when
    ResultActions result = signup(token, "동의확인");

    // then
    success(result);
    List<UserAgreement> rows = agreements.findByUserId(id);
    assertThat(rows)
        .extracting(UserAgreement::getAgreementType)
        .containsExactlyInAnyOrder(
            AgreementType.AGE_14_OR_OLDER,
            AgreementType.TERMS_AGREED,
            AgreementType.PRIVACY_AGREED);
    for (UserAgreement row : rows) {
      DocumentVersion current =
          documents
              .findCurrentApproved(row.getAgreementType(), DocumentPublicationStatus.APPROVED)
              .orElseThrow();
      assertThat(row.getDocumentVersionId()).isEqualTo(current.getId());
      assertThat(row.getAgreedYn()).isEqualTo("1");
      assertThat(row.getAgreedAt()).isEqualTo(now());
    }
    assertPendingUnchanged(other);
  }
}
