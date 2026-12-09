package com.tomo.user.controller.docs;

import com.tomo.common.openapi.OpenApiConfig;
import com.tomo.common.response.CommonResponse;
import com.tomo.common.response.ErrorResponse;
import com.tomo.user.dto.request.NotificationSettingsUpdateRequest;
import com.tomo.user.dto.request.PushRegistrationRequest;
import com.tomo.user.dto.request.SignupProfileRequest;
import com.tomo.user.dto.request.UserProfileUpdateRequest;
import com.tomo.user.dto.request.UserWithdrawalRequest;
import com.tomo.user.dto.response.AuthenticatedUserResponse;
import com.tomo.user.dto.response.PushRegistrationResponse;
import com.tomo.user.dto.response.UserProfileResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.multipart.MultipartFile;

/** 회원 계정 및 프로필 API 명세. */
@Tag(name = "User", description = "회원 계정 및 프로필 API")
public interface UserApiDocs {
  /**
   * 가입 전용 인증 후 기본 프로필과 필수 동의 3개를 저장한다.
   *
   * @param authorization Signup Token Bearer 헤더
   * @param signupRequest multipart JSON request 파트
   * @param file 선택 이미지 파일 파트
   * @param request HTTP 요청
   * @return 가입 완료 및 자동 로그인 토큰
   */
  @Operation(
      summary = "최초 프로필 등록 및 가입 완료",
      description =
          """
                                                Signup Token으로 기본 프로필과 필수 동의 3개를 저장하고 회원가입을 완료합니다.
                                                가입 완료 후 기존 로그인 세션 발급 기능을 통해 Access Token과 Refresh Token을 반환합니다.

                                                ### 요청 방법
                                                - `POST /api/v1/users/me/profile`
                                                - `Authorization: Bearer {signupToken}` 헤더가 필요합니다. Access Token으로 대신 호출할 수 없습니다.
                                                - `Content-Type: multipart/form-data`를 사용합니다.
                                                - `request` 파트는 필수이며, 해당 파트의 Content-Type은 `application/json`입니다.
                                                - `file` 파트는 선택이며, 이미지 파일을 직접 전송합니다.
                                                - Path Parameter와 Query Parameter는 없습니다.

                                                ### request JSON 파트
                                                - `nickname` (string, 필수): 완성형 한글·영문·숫자 2~12자의 닉네임입니다.
                                                - `agreements` (object, 필수): 가입 동의 및 확인 세 항목입니다.
                                                - `agreements.age14OrOlder` (boolean, 필수): 만 14세 이상 자기 확인입니다.
                                                - `agreements.termsAgreed` (boolean, 필수): 서비스 이용약관 동의입니다.
                                                - `agreements.privacyAgreed` (boolean, 필수): 개인정보 수집·이용 동의입니다.
                                                - 세 항목은 모두 `true`여야 회원가입을 완료할 수 있습니다.
                                                - 클라이언트는 `agreementVersions`, 문서 ID 또는 문서 버전 번호를 전달하지 않습니다.

                                                ### request JSON 예시
                                                ```json
                                                {
                                                  "nickname": "집중토모",
                                                  "agreements": {
                                                    "age14OrOlder": true,
                                                    "termsAgreed": true,
                                                    "privacyAgreed": true
                                                  }
                                                }
                                                ```
                                                위 JSON은 HTTP 전체 본문이 아니라 multipart의 `request` 파트 내용입니다.
                                                프론트에서는 `request`를 `application/json` Blob 파트로 보내야 합니다.

                                                ### file 이미지 파트와 검증 조건
                                                - `file`이 없으면 Cloudinary에 등록된 서비스 기본 프로필 이미지 URL을 적용합니다.
                                                - 전송된 파일은 JPG/JPEG·PNG·WebP의 정적 이미지만 허용합니다.
                                                - 파일 크기는 5 MiB 이하, 가로·세로는 각각 4,096픽셀 이하입니다.
                                                - 최대 픽셀 수와 실제 파일 시그니처·디코딩 결과도 검사합니다.
                                                - 파일 확장자와 실제 내용이 일치해야 하며 손상·빈 파일 및 애니메이션 이미지는 허용하지 않습니다.
                                                - 이미지 검증 오류는 400/413/415, Cloudinary 업로드 실패는 500으로 구분합니다.
                                                - 이미지 URL이나 Cloudinary public ID를 프론트에서 직접 입력받지 않습니다.
                                                - file 파트를 2개 이상 전달하면 400 INVALID_IMAGE_FILE을 반환합니다.
                                                - MIME 타입이 없거나 application/octet-stream이면 실제 파일 내용으로 형식을 검증합니다.
                                                - 구체적인 MIME 타입이 전달된 경우 파일의 실제 형식과 일치해야 합니다.

                                                ### 가입 처리 및 데이터 저장
                                                - Signup Token의 서명·만료·전용 타입을 검증하고 회원이 `PENDING` 상태인지 확인합니다.
                                                - 닉네임은 서비스 정책 1.0.2 §13의 형식·금칙어·중복 조건을 적용합니다.
                                                - 서버가 `AGE_14_OR_OLDER`, `TERMS_AGREED`, `PRIVACY_AGREED` 각각의 현재 승인 문서 버전을 조회합니다.
                                                - 약관 시행일은 가입 가능 여부 검증에 사용하지 않습니다.
                                                - 프로필과 동의·확인 이력 세 건을 저장하고, 모든 DB 처리가 성공한 경우에만 `ACTIVE`로 전환합니다.
                                                - 이미 가입 완료된 계정의 중복 요청은 새 프로필·동의 이력을 만들지 않습니다.
                                                - 가입 완료 DB 커밋 후 기존 세션 발급 기능으로 자동 로그인을 처리합니다.

                                                ### 외부 이미지와 실패 처리
                                                - Cloudinary 업로드는 회원 DB 트랜잭션 밖에서 수행합니다.
                                                - 이미지 URL과 public ID는 업로드 성공 시 회원 정보에 저장합니다.
                                                - 업로드 후 가입 DB 저장에 실패하면 신규 이미지를 보상 삭제하고, 삭제 실패 파일은 미연결 파일 정리 대상입니다.
                                                - DB 커밋 후 로그인 토큰 발급에 실패해도 이미 완료된 가입 상태는 유지됩니다.
                                                - 이 경우 사용자는 기존 Google·Kakao 소셜 로그인으로 다시 인증할 수 있습니다.
                                                - 서비스 기본 이미지 파일은 삭제하지 않습니다.

                                                ### 성공 응답 필드
                                                - `data.accessToken`: API 요청에 사용할 Access Token입니다.
                                                - `data.refreshToken`: 향후 토큰 재발급에 사용할 Refresh Token입니다.
                                                - `data.accessTokenExpiresIn`: Access Token 만료기간(초), 기본 3600입니다.
                                                - `data.refreshTokenExpiresIn`: Refresh Token 만료기간(초), 기본 604800입니다.
                                                - `data.user.role`: 현재 `USER`입니다.
                                                - `data.user.nickname`: 가입 완료 닉네임입니다.
                                                - `data.user.profileImageUrl`: 기본 이미지 또는 업로드된 이미지의 URL입니다.
                                                - `meta.requestId`, `meta.timestamp`: 공통 요청 추적 ID와 응답 생성 시각입니다.

                                                ### 프론트 연동 시 주의사항
                                                - 프론트는 가입 완료 응답의 Access/Refresh Token 쌍을 저장하고 이후 API에 사용합니다.
                                                - 동일 Signup Token으로 가입 완료 요청을 다시 보내지 않습니다.
                                                - 사용자가 이미지 업로드를 생략해도 `request` JSON 파트는 반드시 전송해야 합니다.
                                                - 토큰 원문이나 이미지 파일 내용을 로그에 기록하지 않습니다.

                                                ### 오류 응답
                                                - `400 INVALID_REQUEST`: 가입 필수 JSON 파트·동의 세 값 누락 또는 올바르지 않은 요청
                                                - `400 INVALID_NICKNAME`: 닉네임 형식·금칙어 정책 위반
                                                - `400 INVALID_IMAGE_FILE`: 비어 있거나 손상된 이미지, 이미지 검증 조건 위반
                                                - `401 INVALID_SIGNUP_TOKEN`: 가입 토큰 검증 실패 또는 가입 완료/무효 계정
                                                - `403 PROFILE_CREATE_FORBIDDEN`: 가입 대상 프로필 변경 권한 없음 (명세상 정의)
                                                - `409 CONCURRENT_REQUEST_CONFLICT`: 가입 완료 중 동시 요청 충돌
                                                - `413 IMAGE_FILE_TOO_LARGE`: 업로드 허용 용량 초과
                                                - `415 UNSUPPORTED_IMAGE_FORMAT`: 허용하지 않는 확장자·이미지 포맷·애니메이션
                                                - `500 IMAGE_UPLOAD_FAILED`: Cloudinary 업로드 오류
                                                - `500 INTERNAL_SERVER_ERROR`: 기타 서버 내부 오류
                                                  """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "가입 완료 및 자동 로그인 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples = {
                  @ExampleObject(
                      name = "가입 완료",
                      value =
                          """
                                                                                                                                  {
                                                                                                                                    "success": true,
                                                                                                                                    "data": {
                                                                                                                                      "accessToken": "eyJhbGciOiJIUzI1NiJ9.example",
                                                                                                                                      "refreshToken": "123.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
                                                                                                                                      "accessTokenExpiresIn": 3600,
                                                                                                                                      "refreshTokenExpiresIn": 604800,
                                                                                                                                      "user": {
                                                                                                                                        "role": "USER",
                                                                                                                                        "nickname": "집중토모",
                                                                                                                                        "profileImageUrl": "https://res.cloudinary.com/example/image/upload/tomo/default-profile.png"
                                                                                                                                      }
                                                                                                                                    },
                                                                                                                                    "meta": {
                                                                                                                                      "requestId": "example-request-id",
                                                                                                                                      "timestamp": "2026-11-29T00:00:00Z"
                                                                                                                                    }
                                                                                                                                  }
                                                                                                                                  """)
                })),
    @ApiResponse(
        responseCode = "400",
        description = "요청 형식·닉네임·이미지 내용 검증 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "INVALID_REQUEST",
                      value =
                          """
                                                                                                                                  {
                                                                                                                                    "success": false,
                                                                                                                                    "error": {
                                                                                                                                      "code": "INVALID_REQUEST",
                                                                                                                                      "message": "요청 필드 또는 도메인 검증 조건이 올바르지 않습니다."
                                                                                                                                    },
                                                                                                                                    "meta": {
                                                                                                                                      "requestId": "example-request-id",
                                                                                                                                      "timestamp": "2026-11-29T00:00:00Z"
                                                                                                                                    }
                                                                                                                                  }
                                                                                                                                  """),
                  @ExampleObject(
                      name = "INVALID_NICKNAME",
                      value =
                          """
                                                                                                                                  {
                                                                                                                                    "success": false,
                                                                                                                                    "error": {
                                                                                                                                      "code": "INVALID_NICKNAME",
                                                                                                                                      "message": "닉네임이 형식 또는 유효성 검증 조건을 충족하지 않습니다."
                                                                                                                                    },
                                                                                                                                    "meta": {
                                                                                                                                      "requestId": "example-request-id",
                                                                                                                                      "timestamp": "2026-11-29T00:00:00Z"
                                                                                                                                    }
                                                                                                                                  }
                                                                                                                                  """),
                  @ExampleObject(
                      name = "INVALID_IMAGE_FILE",
                      value =
                          """
                                                                                                                                  {
                                                                                                                                    "success": false,
                                                                                                                                    "error": {
                                                                                                                                      "code": "INVALID_IMAGE_FILE",
                                                                                                                                      "message": "이미지 파일이 유효하지 않습니다."
                                                                                                                                    },
                                                                                                                                    "meta": {
                                                                                                                                      "requestId": "example-request-id",
                                                                                                                                      "timestamp": "2026-11-29T00:00:00Z"
                                                                                                                                    }
                                                                                                                                  }
                                                                                                                                  """)
                })),
    @ApiResponse(
        responseCode = "401",
        description = "가입 전용 토큰 인증 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "INVALID_SIGNUP_TOKEN",
                      value =
                          """
                                                                                                                                  {
                                                                                                                                    "success": false,
                                                                                                                                    "error": {
                                                                                                                                      "code": "INVALID_SIGNUP_TOKEN",
                                                                                                                                      "message": "signupToken이 없거나 형식이 올바르지 않거나 만료·폐기되었습니다."
                                                                                                                                    },
                                                                                                                                    "meta": {
                                                                                                                                      "requestId": "example-request-id",
                                                                                                                                      "timestamp": "2026-11-29T00:00:00Z"
                                                                                                                                    }
                                                                                                                                  }
                                                                                                                                  """)
                })),
    @ApiResponse(
        responseCode = "403",
        description = "프로필 등록 권한 없음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "PROFILE_CREATE_FORBIDDEN",
                      value =
                          """
                                                                                                                                  {
                                                                                                                                    "success": false,
                                                                                                                                    "error": {
                                                                                                                                      "code": "PROFILE_CREATE_FORBIDDEN",
                                                                                                                                      "message": "본인의 계정이 아닌 다른 사용자의 프로필을 등록할 수 없습니다."
                                                                                                                                    },
                                                                                                                                    "meta": {
                                                                                                                                      "requestId": "example-request-id",
                                                                                                                                      "timestamp": "2026-11-29T00:00:00Z"
                                                                                                                                    }
                                                                                                                                  }
                                                                                                                                  """)
                })),
    @ApiResponse(
        responseCode = "409",
        description = "동시 가입 또는 닉네임 점유 충돌",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "CONCURRENT_REQUEST_CONFLICT",
                      value =
                          """
                                                                                                                                  {
                                                                                                                                    "success": false,
                                                                                                                                    "error": {
                                                                                                                                      "code": "CONCURRENT_REQUEST_CONFLICT",
                                                                                                                                      "message": "동일한 리소스에 대한 요청이 동시에 처리되어 충돌이 발생했습니다."
                                                                                                                                    },
                                                                                                                                    "meta": {
                                                                                                                                      "requestId": "example-request-id",
                                                                                                                                      "timestamp": "2026-11-29T00:00:00Z"
                                                                                                                                    }
                                                                                                                                  }
                                                                                                                                  """)
                })),
    @ApiResponse(
        responseCode = "413",
        description = "이미지 파일 크기가 허용 용량을 초과함",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "IMAGE_FILE_TOO_LARGE",
                      value =
                          """
                                                                                                                                  {
                                                                                                                                    "success": false,
                                                                                                                                    "error": {
                                                                                                                                      "code": "IMAGE_FILE_TOO_LARGE",
                                                                                                                                      "message": "이미지 파일 크기가 허용 용량을 초과했습니다."
                                                                                                                                    },
                                                                                                                                    "meta": {
                                                                                                                                      "requestId": "example-request-id",
                                                                                                                                      "timestamp": "2026-11-29T00:00:00Z"
                                                                                                                                    }
                                                                                                                                  }
                                                                                                                                  """)
                })),
    @ApiResponse(
        responseCode = "415",
        description = "이미지 형식이 지원되지 않음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "UNSUPPORTED_IMAGE_FORMAT",
                      value =
                          """
                                                                                                                                  {
                                                                                                                                    "success": false,
                                                                                                                                    "error": {
                                                                                                                                      "code": "UNSUPPORTED_IMAGE_FORMAT",
                                                                                                                                      "message": "지원하지 않는 이미지 형식입니다."
                                                                                                                                    },
                                                                                                                                    "meta": {
                                                                                                                                      "requestId": "example-request-id",
                                                                                                                                      "timestamp": "2026-11-29T00:00:00Z"
                                                                                                                                    }
                                                                                                                                  }
                                                                                                                                  """)
                })),
    @ApiResponse(
        responseCode = "500",
        description = "이미지 저장 실패 또는 서버 내부 오류",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "IMAGE_UPLOAD_FAILED",
                      value =
                          """
                                                                                                                                  {
                                                                                                                                    "success": false,
                                                                                                                                    "error": {
                                                                                                                                      "code": "IMAGE_UPLOAD_FAILED",
                                                                                                                                      "message": "이미지 저장 중 오류가 발생했습니다."
                                                                                                                                    },
                                                                                                                                    "meta": {
                                                                                                                                      "requestId": "example-request-id",
                                                                                                                                      "timestamp": "2026-11-29T00:00:00Z"
                                                                                                                                    }
                                                                                                                                  }
                                                                                                                                  """),
                  @ExampleObject(
                      name = "INTERNAL_SERVER_ERROR",
                      value =
                          """
                                                                                                                                  {
                                                                                                                                    "success": false,
                                                                                                                                    "error": {
                                                                                                                                      "code": "INTERNAL_SERVER_ERROR",
                                                                                                                                      "message": "서버 처리 중 오류가 발생했습니다."
                                                                                                                                    },
                                                                                                                                    "meta": {
                                                                                                                                      "requestId": "example-request-id",
                                                                                                                                      "timestamp": "2026-11-29T00:00:00Z"
                                                                                                                                    }
                                                                                                                                  }
                                                                                                                                  """)
                }))
  })
  CommonResponse<AuthenticatedUserResponse> registerProfile(
      @Parameter(description = "가입 전용 Bearer Token") String authorization,
      @Parameter(description = "가입 JSON request 파트") SignupProfileRequest signupRequest,
      @Parameter(description = "선택 이미지 파일 파트") MultipartFile file,
      @Parameter(hidden = true) HttpServletRequest request);

  /**
   * 인증된 사용자의 프로필을 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param authentication 검증된 로그인 세션 정보
   * @param request HTTP 요청
   * @return 내 계정 및 프로필 정보
   */
  @Operation(
      summary = "내 계정·프로필 조회",
      description =
          """
                                                    Access Token으로 인증된 사용자의 계정 및 프로필 정보를 조회합니다.

                                                    ### 요청 방법
                                                    - `GET /api/v1/users/me`
                                                    - `Authorization: Bearer {accessToken}` 헤더가 필요합니다.
                                                    - 사용자 ID는 인증된 Access Token에서 확인합니다.
                                                    - Path, Query, Body 입력값은 없습니다.
                                                    - 다른 사용자의 ID를 지정하여 조회하는 API가 아닙니다.

                                                    ### 조회 조건
                                                    - ACTIVE 상태의 회원만 프로필을 조회할 수 있습니다.
                                                    - 사용자 정보와 연결된 소셜 계정 정보를 함께 조회합니다.
                                                    - 사용자 또는 소셜 계정 연결 정보가 없으면 `404 RESOURCE_NOT_FOUND`를 반환합니다.
                                                    - 인증 단계에서 ACTIVE 계정과 로그인 세션의 유효성을 확인하며, 실패하면 `401 INVALID_ACCESS_TOKEN`을 반환합니다.
                                                    - 인증 이후 프로필 조회 단계에서 ACTIVE 상태가 아닌 것으로 확인되면 `403 PROFILE_VIEW_FORBIDDEN`을 반환합니다.

                                                    ### 성공 응답 필드
                                                    - `nickname`: 사용자 닉네임입니다.
                                                    - `profileImageUrl`: DB에 저장된 프로필 이미지 URL입니다. 신규 가입 완료 시 이미지 파일을 등록하지 않았다면 서비스 기본 이미지 URL이 저장됩니다. 기존 데이터에 이미지 값이 없는 경우에는 null일 수 있습니다.
                                                    - `email`: 소셜 계정에 저장된 이메일입니다.
                                                    - `provider`: `GOOGLE` 또는 `KAKAO`입니다.
                                                    - `notificationEnabled`: 현재 To-do 알림 수신 설정입니다. 시스템 알림에는 적용하지 않습니다.
                                                    - `pushEnabled`: 계정의 브라우저 푸시 수신 설정입니다. 기본 false입니다.
                                                    - `pushRegistrationVersion`: 현재 로그인 세션의 등록 변경 버전입니다. 변경 이력이 없으면 null이며 프론트에서 임의로 생성하지 않습니다.
                                                    - `profileImageUrl`과 `email`은 null일 수 있습니다.
                                                    - 응답에는 사용자 ID와 로그인 토큰이 포함되지 않습니다.

                                                    ### 프론트 연동 시 주의사항
                                                    - 프로필 이미지가 null인 경우를 처리해야 합니다.
                                                    - 이메일이 null인 경우를 처리해야 합니다.
                                                    - 현재 Google·Kakao 소셜 로그인에서는 이메일을 새로 저장하지 않습니다.
                                                    - 소셜 로그인 성공 응답에서는 기본 프로필 이미지 URL을 적용할 수 있지만,
                                                      이 조회 API는 DB에 저장된 이미지 값을 그대로 반환합니다.

                                                    ### 오류 응답
                                                    - `401 INVALID_ACCESS_TOKEN`: Access Token 인증 실패, 비활성 계정 또는 유효하지 않은 로그인 세션
                                                    - `403 PROFILE_VIEW_FORBIDDEN`: 인증 이후 프로필 조회 단계에서 비활성 계정 확인
                                                    - `404 RESOURCE_NOT_FOUND`: 사용자 또는 소셜 계정 연결 정보 없음
                                                    - `500 INTERNAL_SERVER_ERROR`: 서버 내부 오류
                                                    """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "내 계정·프로필 조회 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples =
                    @ExampleObject(
                        value =
                            """
                                                                                          {
                                                                                            "success": true,
                                                                                            "data": {
                                                                                              "nickname": "집중토모",
                                                                                              "profileImageUrl": null,
                                                                                              "email": "test@google.com",
                                                                                              "provider": "GOOGLE",
                                                                                              "notificationEnabled": true,
                                                                                              "pushEnabled": false,
                                                                                              "pushRegistrationVersion": null
                                                                                            },
                                                                                            "meta": {
                                                                                              "requestId": "example-request-id",
                                                                                              "timestamp": "2026-11-19T00:00:00Z"
                                                                                            }
                                                                                          }
                                                                                          """))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token 인증 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INVALID_ACCESS_TOKEN",
                        value =
                            """
                                                                                          {
                                                                                            "success": false,
                                                                                            "error": {
                                                                                              "code": "INVALID_ACCESS_TOKEN",
                                                                                              "message": "accessToken이 없거나 형식이 올바르지 않거나 만료·폐기되었습니다."
                                                                                            },
                                                                                            "meta": {
                                                                                              "requestId": "example-request-id",
                                                                                              "timestamp": "2026-11-19T00:00:00Z"
                                                                                            }
                                                                                          }
                                                                                          """))),
    @ApiResponse(
        responseCode = "403",
        description = "프로필 조회 권한 없음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "PROFILE_VIEW_FORBIDDEN",
                        value =
                            """
                                                                                          {
                                                                                            "success": false,
                                                                                            "error": {
                                                                                              "code": "PROFILE_VIEW_FORBIDDEN",
                                                                                              "message": "해당 계정의 프로필을 조회할 권한이 없습니다."
                                                                                            },
                                                                                            "meta": {
                                                                                              "requestId": "example-request-id",
                                                                                              "timestamp": "2026-11-19T00:00:00Z"
                                                                                            }
                                                                                          }
                                                                                          """))),
    @ApiResponse(
        responseCode = "404",
        description = "사용자 또는 소셜 계정 정보 없음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "RESOURCE_NOT_FOUND",
                        value =
                            """
                                                                                          {
                                                                                            "success": false,
                                                                                            "error": {
                                                                                              "code": "RESOURCE_NOT_FOUND",
                                                                                              "message": "요청한 리소스를 찾을 수 없습니다."
                                                                                            },
                                                                                            "meta": {
                                                                                              "requestId": "example-request-id",
                                                                                              "timestamp": "2026-11-19T00:00:00Z"
                                                                                            }
                                                                                          }
                                                                                          """))),
    @ApiResponse(
        responseCode = "500",
        description = "서버 내부 오류",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INTERNAL_SERVER_ERROR",
                        value =
                            """
                                                                                          {
                                                                                            "success": false,
                                                                                            "error": {
                                                                                              "code": "INTERNAL_SERVER_ERROR",
                                                                                              "message": "서버 처리 중 오류가 발생했습니다."
                                                                                            },
                                                                                            "meta": {
                                                                                              "requestId": "example-request-id",
                                                                                              "timestamp": "2026-11-19T00:00:00Z"
                                                                                            }
                                                                                          }
                                                                                          """)))
  })
  CommonResponse<UserProfileResponse> getMyProfile(
      @Parameter(hidden = true) String userId,
      @Parameter(hidden = true) Authentication authentication,
      @Parameter(hidden = true) HttpServletRequest request);

  /**
   * 인증된 회원의 프로필 수정 API 명세.
   *
   * @param userId 인증된 사용자 ID
   * @param profileRequest 선택 JSON 파트
   * @param file 선택 이미지 파트
   * @param request HTTP 요청
   * @return 공통 성공 응답
   */
  @Operation(
      summary = "프로필 수정",
      description =
          """
                                        Access Token으로 본인 프로필의 닉네임과 이미지를 독립적으로 변경합니다.

                                        ### 요청 방법
                                        - `PATCH /api/v1/users/me/profile`
                                        - `Authorization: Bearer {accessToken}` 헤더가 필요합니다. Signup Token으로 대신 호출할 수 없습니다.
                                        - `Content-Type: multipart/form-data`를 사용합니다.
                                        - `request` 파트는 선택이며, 해당 파트의 Content-Type은 `application/json`입니다.
                                        - `file` 파트는 선택이며, 이미지 파일을 직접 전송합니다.
                                        - Path Parameter와 Query Parameter는 없습니다.

                                        ### request JSON 파트와 변경 조건
                                        - `nickname` (string, 선택): 변경할 닉네임입니다. 누락 또는 null이면 기존 값을 유지합니다.
                                        - `resetProfileImage` (boolean, 선택): true이면 기본 이미지로 복원합니다.
                                        - `resetProfileImage`가 누락·null·false이고 `file`이 없으면 기존 이미지를 유지합니다.
                                        - 숫자 닉네임이나 문자열 Boolean 등의 암시적 타입 변환은 허용하지 않습니다.
                                        - `request`만 전송하거나 `file`만 전송할 수 있으며, 닉네임과 이미지도 함께 수정할 수 있습니다.
                                        - 프론트에서는 `request`를 `application/json` Blob 파트로 보내야 합니다.
                                        - 변경 요청이 없는 빈 요청, `{}`, null 닉네임만 전달, false만 전달은 400 INVALID_REQUEST입니다.
                                        - `file`과 `resetProfileImage=true`를 함께 전송하면 400 INVALID_REQUEST를 반환합니다.

                                        ### request JSON 예시
                                        닉네임만 변경하는 경우:
                                        ```json
                                        {"nickname": "집중토모"}
                                        ```
                                        기본 이미지만 복원하는 경우:
                                        ```json
                                        {"resetProfileImage": true}
                                        ```
                                        닉네임 변경과 기본 이미지 복원을 함께 요청하는 경우:
                                        ```json
                                        {"nickname": "집중토모", "resetProfileImage": true}
                                        ```
                                        위 JSON은 HTTP 전체 본문이 아니라 multipart의 `request` 파트 내용입니다.
                                        닉네임과 새 이미지를 함께 변경할 때는 닉네임 JSON 파트와 `file` 파트를 함께 전송합니다.

                                        ### file 이미지 파트와 검증 조건
                                        - JPG/JPEG·PNG·WebP 정적 이미지만 허용합니다.
                                        - 파일 크기는 5 MiB 이하, 가로·세로는 각각 4,096픽셀 이하입니다.
                                        - 최대 픽셀 수와 실제 파일 시그니처·디코딩 결과도 검사합니다.
                                        - 확장자와 실제 내용이 일치해야 하며 손상·빈 파일 및 애니메이션은 허용하지 않습니다.
                                        - MIME 타입이 없거나 application/octet-stream이면 실제 파일 내용으로 형식을 검증합니다.
                                        - 구체적인 MIME 타입이 전달된 경우 파일의 실제 형식과 일치해야 합니다.
                                        - file 파트를 2개 이상 전달하면 400 INVALID_IMAGE_FILE을 반환합니다.
                                        - 이미지 URL이나 Cloudinary public ID를 프론트에서 직접 입력받지 않습니다.

                                        ### 닉네임 변경 정책
                                        - 변경할 닉네임은 기존 2~12자·완성형 한글/영문/숫자·금칙어 및 NFC 정책을 적용합니다.
                                        - 앞뒤 공백을 자동 제거하거나 허용하지 않는 문자를 임의로 제거하지 않습니다.
                                        - 닉네임 중복 여부는 대소문자를 구분하지 않고 확인하며, 본인 계정은 중복 검사에서 제외합니다.
                                        - 현재 닉네임과 완전히 동일한 값을 전달하면 닉네임 변경 없이 성공 처리할 수 있습니다.
                                        - 닉네임이 전달되지 않으면 기존 닉네임을 유지합니다.

                                        ### 프로필 변경 및 실패 처리
                                        - 외부 이미지 업로드 전 회원 상태와 닉네임 형식·중복 여부를 사전 확인합니다.
                                        - 이미지 검증·업로드는 기존 회원가입 이미지 처리 기능을 재사용하며 DB 트랜잭션 밖에서 수행합니다.
                                        - 이미지 검증 또는 업로드에 실패하면 DB 프로필을 변경하지 않습니다.
                                        - 사용자 행 잠금 아래 ACTIVE 상태와 닉네임 점유 여부를 다시 확인하고 요청된 항목만 DB에 반영합니다.
                                        - 업로드 후 DB 저장에 실패하면 기존 프로필을 유지하고 신규 업로드 이미지의 보상 삭제를 시도합니다.
                                        - DB 커밋 후 교체된 기존 이미지의 참조 여부를 확인하여 삭제하며 실패 시 기존 정기 정리 대상입니다.
                                        - 기본 이미지는 삭제하지 않고 복원 시 업로드 이미지 public ID를 null로 변경합니다.

                                        ### 성공 응답 및 프론트 연동
                                        - 성공 응답에는 `data`가 없으며 `success` 및 `meta`만 포함합니다.
                                        - 수정된 프로필 정보가 필요하면 `GET /api/v1/users/me`를 호출합니다.

                                        ### 오류 응답
                                        - `400 INVALID_REQUEST`: 요청 형식·닉네임 검증 실패, 변경 항목 누락 또는 이미지 작업 조건 충돌
                                        - `400 INVALID_IMAGE_FILE`: 빈 이미지·복수 파일 또는 이미지 내용 검증 실패
                                        - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
                                        - `403 PROFILE_UPDATE_FORBIDDEN`: 프로필을 수정할 수 없는 계정 상태인 경우
                                        - `409 RESOURCE_CONFLICT`: 닉네임 중복 또는 동시 변경 충돌이 발생한 경우
                                        - `413 IMAGE_FILE_TOO_LARGE`: 이미지 파일 크기가 5 MiB를 초과한 경우
                                        - `415 UNSUPPORTED_IMAGE_FORMAT`: 지원하지 않는 이미지 형식 또는 애니메이션 파일인 경우
                                        - `415 INVALID_REQUEST`: 요청 또는 JSON 파트의 Content-Type이 지원되지 않는 경우
                                        - `500 IMAGE_UPLOAD_FAILED`: 외부 이미지 저장소 업로드가 실패한 경우
                                        - `500 INTERNAL_SERVER_ERROR`: 기타 서버 내부 처리 오류
                                        """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "프로필 수정 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples =
                    @ExampleObject(
                        name = "프로필 수정 성공",
                        value =
                            """
                                                                      {
                                                                        "success": true,
                                                                        "meta": {
                                                                          "requestId": "example-request-id",
                                                                          "timestamp": "2026-12-04T00:00:00Z"
                                                                        }
                                                                      }
                                                                      """))),
    @ApiResponse(
        responseCode = "400",
        description = "요청 또는 이미지 검증 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "INVALID_REQUEST",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "INVALID_REQUEST",
                                                                                                        "message": "요청 필드 또는 도메인 검증 조건이 올바르지 않습니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """),
                  @ExampleObject(
                      name = "INVALID_IMAGE_FILE",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "INVALID_IMAGE_FILE",
                                                                                                        "message": "이미지 파일이 유효하지 않습니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """)
                })),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token 인증 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "INVALID_ACCESS_TOKEN",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "INVALID_ACCESS_TOKEN",
                                                                                                        "message": "accessToken이 없거나 형식이 올바르지 않거나 만료·폐기되었습니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """)
                })),
    @ApiResponse(
        responseCode = "403",
        description = "프로필 수정 권한 없음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "PROFILE_UPDATE_FORBIDDEN",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "PROFILE_UPDATE_FORBIDDEN",
                                                                                                        "message": "프로필을 수정할 권한이 없습니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """)
                })),
    @ApiResponse(
        responseCode = "409",
        description = "닉네임 또는 상태 충돌",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "RESOURCE_CONFLICT",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "RESOURCE_CONFLICT",
                                                                                                        "message": "현재 리소스 상태와 요청이 충돌합니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """)
                })),
    @ApiResponse(
        responseCode = "413",
        description = "이미지 크기 초과",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "IMAGE_FILE_TOO_LARGE",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "IMAGE_FILE_TOO_LARGE",
                                                                                                        "message": "이미지 파일 크기가 허용 용량을 초과했습니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """)
                })),
    @ApiResponse(
        responseCode = "415",
        description = "지원하지 않는 이미지 형식 또는 요청 Content-Type",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "UNSUPPORTED_IMAGE_FORMAT",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "UNSUPPORTED_IMAGE_FORMAT",
                                                                                                        "message": "지원하지 않는 이미지 형식입니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """),
                  @ExampleObject(
                      name = "INVALID_REQUEST",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "INVALID_REQUEST",
                                                                                                        "message": "요청 필드 또는 도메인 검증 조건이 올바르지 않습니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """)
                })),
    @ApiResponse(
        responseCode = "500",
        description = "이미지 업로드 또는 서버 오류",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "IMAGE_UPLOAD_FAILED",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "IMAGE_UPLOAD_FAILED",
                                                                                                        "message": "이미지 저장 중 오류가 발생했습니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """),
                  @ExampleObject(
                      name = "INTERNAL_SERVER_ERROR",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "INTERNAL_SERVER_ERROR",
                                                                                                        "message": "서버 처리 중 오류가 발생했습니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """)
                }))
  })
  CommonResponse<Void> updateProfile(
      @Parameter(hidden = true) String userId,
      @Parameter(description = "선택 application/json 요청 파트") UserProfileUpdateRequest profileRequest,
      @Parameter(description = "선택 프로필 이미지 파일") MultipartFile file,
      @Parameter(hidden = true) HttpServletRequest request);

  /**
   * OAuth 본인 확인 후 회원 탈퇴 API 명세.
   *
   * @param userId 인증된 사용자 ID
   * @param authentication Access Token의 세션 정보
   * @param body 탈퇴용 인가 코드와 PKCE 검증값
   * @param request HTTP 요청
   * @return 공통 성공 응답
   */
  @Operation(
      summary = "회원 탈퇴",
      description =
          """
                                        Google·Kakao 모두 탈퇴 전 소셜 OAuth 인증으로 기존 계정과 동일한지 확인합니다.

                                        ### 프론트 연동
                                        - `POST /api/v1/users/me/withdrawal`, `Authorization: Bearer {accessToken}`, `Content-Type: application/json`.
                                        - 탈퇴 전 삭제 범위를 안내하고 명시적인 사용자 확인을 받습니다.
                                        - Google은 탈퇴용 OAuth 요청에서 prompt=select_account와 기존 PKCE S256을 사용합니다.
                                        - Kakao는 지원 환경에서 prompt=login을 사용합니다(카카오톡 인앱 브라우저는 미지원).
                                        - state를 새로 생성하고 콜백에서 탈퇴 목적과 현재 TOMO 로그인 세션의 일치를 확인합니다.
                                        - 인증 취소·state 불일치 시 탈퇴 API를 호출하지 않습니다.
                                        - 기존 콜백을 재사용하되 일반 로그인 API를 호출하지 않고 새 인가 코드를 탈퇴 API에 전달합니다.
                                        - Google: {"authorizationCode":"google-code","codeVerifier":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
                                        - Kakao: {"authorizationCode":"kakao-code"}. codeVerifier는 보내지 않습니다.
                                        - redirectUri 및 제공자는 서버 설정과 DB 연결 정보를 사용합니다.
                                        - OAuth 계정 선택은 비밀번호 재입력 또는 사용자 화면 조작을 서버가 증명하는 강한 재인증은 아닙니다.

                                        ### 탈퇴 및 실패 처리
                                        - 기존 Access Token 세션과 현재 회원 상태를 검증하고 같은 회원의 중복 탈퇴를 분산락으로 방지합니다.
                                        - 새 OAuth 인가 코드를 교환하여 제공자 고유 ID를 확인합니다. 다른 계정은 연결 해제하지 않습니다.
                                        - Google Revoke 또는 Kakao Unlink 성공 후 DB 탈퇴를 진행합니다. 소셜 토큰은 저장하지 않습니다.
                                        - 현재 구현된 MVP 범위의 To-do(소프트 삭제된 항목 포함), 공부 카테고리, 집중 세션·회차·시간 구간, 회고·방해요소, 알림·알림 수신 설정, 약관 동의 이력 및 소셜 연결을 삭제합니다.
                                        - 약관 문서와 버전은 유지하며, 친구·집중방 등 미구현 기능은 현재 탈퇴 처리 범위에 포함하지 않습니다.
                                        - 별도의 개인정보 보관 기능이나 탈퇴 회원 데이터 복구 기능은 현재 구현 범위에 포함하지 않습니다.
                                        - 회원 행을 DELETE 상태로 전환하고 닉네임·프로필 이미지 URL·public ID를 초기화합니다.
                                        - 기존 닉네임 점유는 해제되며 동일 소셜 계정으로 재가입하더라도 기존 계정은 복구하지 않습니다.
                                        - 재가입 시 신규 사용자 ID를 발급하고 가입 필수 동의 및 프로필 등록 절차를 다시 진행합니다.
                                        - 사용자 행 잠금 아래 기존 로그인 세션을 다시 검증하고 모든 DB 로그인 세션을 삭제합니다.
                                        - DB 커밋 후 기존 Redis Refresh Token 폐기를 수행합니다. Redis 폐기에 실패하더라도 DB 세션이 삭제되어 기존 인증 토큰은 사용할 수 없습니다.
                                        - 분산 락 해제 중 장애가 발생해도 이미 확정된 탈퇴 결과는 변경하지 않으며 서버 로그에 기록합니다.
                                        - 집중 세션 Redis 정리는 기존 Outbox를 사용합니다. 정리 실패 시 기존 재시도 정책을 적용하며 한도를 초과하면 FAILED 상태로 보존됩니다.
                                        - DB 커밋 후 기존 업로드 이미지의 참조 여부를 확인하여 정리하며, 실패 시 기존 정기 정리 대상이 됩니다. 기본 이미지는 삭제하지 않습니다.
                                        - DB 필수 작업 실패 시 전체 롤백합니다. 외부 연결 해제 성공 이후 DB 장애는 자동 복구할 수 없습니다.
                                        - 외부 연결 해제 실패나 응답 불확실 시 탈퇴 성공으로 처리하지 않습니다. 다시 시도할 때는 새 OAuth 인가 코드가 필요합니다.
                                        - 200 success/meta 응답 후 프론트의 자체 Access·Refresh Token을 제거하고 로그인 화면으로 이동합니다.

                                        ### 오류 응답
                                        - `400 INVALID_REQUEST`: 인가 코드·PKCE 검증값 누락, 형식 또는 필드 조합 오류
                                        - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
                                        - `403 ACCOUNT_DELETION_FORBIDDEN`: 소셜 재인증 실패, 다른 소셜 계정 또는 탈퇴 권한이 없는 경우
                                        - `409 ACCOUNT_ALREADY_WITHDRAWN`: 이미 탈퇴 처리된 회원인 경우
                                        - `409 CONCURRENT_REQUEST_CONFLICT`: 동일 회원의 동시 탈퇴 요청 또는 데이터 변경 충돌이 발생한 경우
                                        - `415 INVALID_REQUEST`: 지원하지 않는 요청 Content-Type인 경우
                                        - `500 INTERNAL_SERVER_ERROR`: 외부 연결 해제 실패 또는 서버 내부 처리 오류

                                        이미 탈퇴한 계정의 토큰은 인증 필터에서 먼저 `401 INVALID_ACCESS_TOKEN`으로 거부될 수 있습니다.
                                        """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "회원 탈퇴 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples =
                    @ExampleObject(
                        name = "회원 탈퇴 성공",
                        value =
                            """
                                                                      {
                                                                        "success": true,
                                                                        "meta": {
                                                                          "requestId": "example-request-id",
                                                                          "timestamp": "2026-12-04T00:00:00Z"
                                                                        }
                                                                      }
                                                                      """))),
    @ApiResponse(
        responseCode = "400",
        description = "OAuth 요청값 오류",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "INVALID_REQUEST",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "INVALID_REQUEST",
                                                                                                        "message": "요청 필드 또는 도메인 검증 조건이 올바르지 않습니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """)
                })),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token 인증 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "INVALID_ACCESS_TOKEN",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "INVALID_ACCESS_TOKEN",
                                                                                                        "message": "accessToken이 없거나 형식이 올바르지 않거나 만료·폐기되었습니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """)
                })),
    @ApiResponse(
        responseCode = "403",
        description = "본인 계정 불일치 또는 탈퇴 권한 없음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "ACCOUNT_DELETION_FORBIDDEN",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "ACCOUNT_DELETION_FORBIDDEN",
                                                                                                        "message": "다른 사용자의 계정을 탈퇴시킬 권한이 없습니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """)
                })),
    @ApiResponse(
        responseCode = "409",
        description = "탈퇴 상태 또는 동시 요청 충돌",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "ACCOUNT_ALREADY_WITHDRAWN",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "ACCOUNT_ALREADY_WITHDRAWN",
                                                                                                        "message": "이미 탈퇴 처리된 회원입니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """),
                  @ExampleObject(
                      name = "CONCURRENT_REQUEST_CONFLICT",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "CONCURRENT_REQUEST_CONFLICT",
                                                                                                        "message": "동일한 리소스에 대한 요청이 동시에 처리되어 충돌이 발생했습니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """)
                })),
    @ApiResponse(
        responseCode = "415",
        description = "지원하지 않는 요청 Content-Type",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "INVALID_REQUEST",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "INVALID_REQUEST",
                                                                                                        "message": "요청 필드 또는 도메인 검증 조건이 올바르지 않습니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """)
                })),
    @ApiResponse(
        responseCode = "500",
        description = "외부 연결 해제 또는 서버 처리 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "INTERNAL_SERVER_ERROR",
                      value =
                          """
                                                                                                    {
                                                                                                      "success": false,
                                                                                                      "error": {
                                                                                                        "code": "INTERNAL_SERVER_ERROR",
                                                                                                        "message": "서버 처리 중 오류가 발생했습니다."
                                                                                                      },
                                                                                                      "meta": {
                                                                                                        "requestId": "example-request-id",
                                                                                                        "timestamp": "2026-12-04T00:00:00Z"
                                                                                                      }
                                                                                                    }
                                                                                                    """)
                }))
  })
  CommonResponse<Void> withdraw(
      @Parameter(hidden = true) String userId,
      @Parameter(hidden = true) Authentication authentication,
      UserWithdrawalRequest body,
      @Parameter(hidden = true) HttpServletRequest request);

  /**
   * 본인의 To-do 및 브라우저 푸시 수신 설정을 변경한다.
   *
   * @param userId 인증된 사용자 ID
   * @param body 수신 설정 요청
   * @param request HTTP 요청
   * @return data 없는 공통 성공 응답
   */
  @Operation(
      summary = "알림 수신 여부 변경",
      description =
          """
                              ### 요청 방법
                              - `PATCH /api/v1/users/me/notification-settings`, Access Token 인증 필수.
                              - Content-Type: application/json.
                              - To-do 수신 설정 변경: `{"notificationEnabled":false}`.
                              - 웹 푸시만 변경: `{"pushEnabled":true}`.
                              - 두 설정을 동시에 변경: `{"notificationEnabled":true,"pushEnabled":true}`.
                              - 요청 본문은 JSON 객체 하나만 허용합니다.
                              - notificationEnabled와 pushEnabled 중 하나 이상을 JSON Boolean으로 전달합니다. 생략한 필드는 유지하며, null·문자열·숫자·중복 키·미지원 필드·빈 객체는 거부합니다.

                              ### 처리 기준
                              - 신규 가입자의 To-do 수신 설정은 true, 브라우저 푸시 수신 설정은 false입니다.
                              - 푸시는 계정 단위이며, 브라우저 권한을 허용하고 등록한 모든 유효한 로그인 세션에 적용됩니다.
                              - 푸시 설정만 변경하면 기존 To-do 수신 설정 변경 시각은 보존합니다.
                              - 푸시를 활성화해도 이전 예약을 소급 발송하지 않습니다. 비활성화해도 기존 알림은 삭제하지 않습니다.
                              - 알림 권한 요청과 FCM 등록은 프론트에서 별도로 진행해야 합니다.
                              - To-do 수신을 활성화해도 지난 예약은 소급 생성하지 않습니다.
                              - 필수 시스템 알림의 서비스 내 수신 여부는 변경할 수 없습니다.
                              - 동일 설정 반복 요청도 200을 반환하며 수정 시각을 보존합니다.
                              - 변경 결과는 GET /api/v1/users/me에서 조회합니다.

                              ### 오류 응답
                              - `400 INVALID_REQUEST`: 요청 본문 누락, 변경할 수신 설정 필드 미전달, 명시적 null·Boolean 형식 오류, 중복 또는 지원하지 않는 필드가 전달된 경우
                              - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
                              - `415 INVALID_REQUEST`: 지원하지 않는 요청 Content-Type인 경우
                              - `409 CONCURRENT_REQUEST_CONFLICT`: 동시 요청으로 DB 잠금 경합이 발생한 경우. 최신 상태를 확인한 후 다시 요청할 수 있습니다.
                              - `500 INTERNAL_SERVER_ERROR`: 서버 내부 처리 오류
                              """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples =
                    @ExampleObject(
                        value =
                            """
                                                    {
                                                      "success": true,
                                                      "meta": {
                                                        "requestId": "example-request-id",
                                                        "timestamp": "2026-12-05T10:30:00Z"
                                                      }
                                                    }
                                                    """))),
    @ApiResponse(
        responseCode = "400",
        description = "요청 본문 또는 수신 설정값이 유효하지 않음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INVALID_REQUEST",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "INVALID_REQUEST",
                                        "message": "요청 필드 또는 도메인 검증 조건이 올바르지 않습니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token이 없거나 유효하지 않음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INVALID_ACCESS_TOKEN",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "INVALID_ACCESS_TOKEN",
                                        "message": "accessToken이 없거나 형식이 올바르지 않거나 만료·폐기되었습니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """))),
    @ApiResponse(
        responseCode = "415",
        description = "지원하지 않는 요청 Content-Type",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INVALID_REQUEST",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "INVALID_REQUEST",
                                        "message": "요청 필드 또는 도메인 검증 조건이 올바르지 않습니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """))),
    @ApiResponse(
        responseCode = "409",
        description = "동시 요청으로 알림 수신 설정 변경 충돌",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "CONCURRENT_REQUEST_CONFLICT",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "CONCURRENT_REQUEST_CONFLICT",
                                        "message": "동일한 리소스에 대한 요청이 동시에 처리되어 충돌이 발생했습니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """))),
    @ApiResponse(
        responseCode = "500",
        description = "서버 내부 오류",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INTERNAL_SERVER_ERROR",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "INTERNAL_SERVER_ERROR",
                                        "message": "서버 처리 중 오류가 발생했습니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """)))
  })
  CommonResponse<Void> updateNotificationSettings(
      @Parameter(hidden = true) String userId,
      NotificationSettingsUpdateRequest body,
      @Parameter(hidden = true) HttpServletRequest request);

  /**
   * 현재 로그인 세션의 브라우저 푸시 등록을 변경한다.
   *
   * @param userId 인증된 사용자 ID
   * @param authentication JWT에서 검증한 세션 정보
   * @param body 등록 변경 요청
   * @param request HTTP 요청
   * @return 다음 변경 요청의 서버 버전
   */
  @Operation(
      summary = "브라우저 푸시 등록·갱신·해제",
      description =
          """
                          ### 요청 방법
                          - `PATCH /api/v1/users/me/push-registration`, Access Token 인증 필수, Content-Type: application/json.
                          - 프론트에서 브라우저 권한을 허용하고 Firebase `register()` 및 `onRegistered()`로 얻은 FID를 전달합니다.
                          - 요청 본문은 JSON 객체 하나만 허용합니다.
                          - `fid`와 `expectedVersion`은 모두 필수 필드입니다. 등록 해제는 fid에 null을 전달합니다.
                          - 최초 등록: `{"fid":"c123456789012345678901","expectedVersion":null}`.
                          - 등록 해제: `{"fid":null,"expectedVersion":"2026-12-05T14:30:00.000001Z"}`.
                          - 버전은 GET /api/v1/users/me 또는 이 API 응답에서 받은 값을 그대로 사용합니다.
                          - 누락·중복·미지원 필드, 문자열이 아닌 값 및 잘못된 FID 형식은 거부합니다.

                          ### 처리 기준
                          - 등록은 현재 인증된 로그인 세션에만 연결되며 계정 ID·세션 ID는 본문으로 받지 않습니다.
                          - 이전 버전의 동일 상태 재전송은 현재 버전을 반환하며 DB 상태를 변경하지 않습니다.
                          - 최신 버전의 동일 FID 재확인은 최소 1초 간격으로 갱신 시각을 기록합니다.
                          - 이전 버전으로 다른 상태를 요청하면 409를 반환합니다. 프로필을 다시 조회하고 현재 브라우저 권한 및 세션을 확인하세요. 이전 요청을 그대로 자동 재시도하지 마세요.
                          - 최신 버전이 일치하면 FID 등록·교체·해제는 즉시 처리합니다. 등록 해제 직후에도 최신 버전으로 재등록할 수 있습니다.
                          - 같은 계정의 FID가 다른 유효 세션에 연결되어 있다면 더 새로운 세션만 기존 연결을 이전받을 수 있습니다. 만료된 연결은 이전할 수 있습니다.
                          - 다른 활성 계정에 연결된 FID는 가져올 수 없습니다. 이전 계정 로그아웃 또는 Firebase 설치 초기화 후 재등록하세요.
                          - 계정 푸시 OFF일 때도 등록 정보를 유지할 수 있지만 실제 발송하지 않습니다.
                          - 로그아웃·탈퇴·세션 만료 시 발송 대상에서 제외합니다. Access Token 재발급은 등록을 유지합니다.
                          - FCM 발송을 이미 요청한 메시지는 이후 변경에 따른 완전한 취소를 보장하지 않습니다.

                          ### 오류 응답
                          - `400 INVALID_REQUEST`: 요청 본문 누락, `fid` 또는 `expectedVersion` 필드 누락·형식 오류, 중복 또는 지원하지 않는 필드가 전달된 경우
                          - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
                          - `409 CONCURRENT_REQUEST_CONFLICT`: 등록 버전이 일치하지 않는 상태 변경 요청 또는 DB 잠금 경합이 발생한 경우
                          - `409 RESOURCE_CONFLICT`: 다른 로그인 세션의 설치 등록과 충돌한 경우
                          - `415 INVALID_REQUEST`: 지원하지 않는 요청 Content-Type인 경우
                          - `500 INTERNAL_SERVER_ERROR`: 서버 내부 처리 오류
                          """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "등록 상태 변경 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples = {
                  @ExampleObject(
                      name = "등록",
                      value =
                          """
                                                                  {
                                                                    "success": true,
                                                                    "data": {
                                                                      "version": "2026-12-05T14:30:00.000001Z"
                                                                    },
                                                                    "meta": {
                                                                      "requestId": "example-request-id",
                                                                      "timestamp": "2026-12-05T14:30:00Z"
                                                                    }
                                                                  }
                                                                  """),
                  @ExampleObject(
                      name = "변경 이력 없는 해제",
                      value =
                          """
                                                                  {
                                                                    "success": true,
                                                                    "data": {
                                                                      "version": null
                                                                    },
                                                                    "meta": {
                                                                      "requestId": "example-request-id",
                                                                      "timestamp": "2026-12-05T14:30:00Z"
                                                                    }
                                                                  }
                                                                  """)
                })),
    @ApiResponse(
        responseCode = "400",
        description = "푸시 등록 요청 필드가 유효하지 않음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INVALID_REQUEST",
                        value =
                            """
                                            {
                                              "success": false,
                                              "error": {
                                                "code": "INVALID_REQUEST",
                                                "message": "요청 필드 또는 도메인 검증 조건이 올바르지 않습니다."
                                              },
                                              "meta": {
                                                "requestId": "example-request-id",
                                                "timestamp": "2026-12-05T14:30:00Z"
                                              }
                                            }
                                            """))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token이 없거나 유효하지 않음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INVALID_ACCESS_TOKEN",
                        value =
                            """
                                            {
                                              "success": false,
                                              "error": {
                                                "code": "INVALID_ACCESS_TOKEN",
                                                "message": "accessToken이 없거나 형식이 올바르지 않거나 만료·폐기되었습니다."
                                              },
                                              "meta": {
                                                "requestId": "example-request-id",
                                                "timestamp": "2026-12-05T14:30:00Z"
                                              }
                                            }
                                            """))),
    @ApiResponse(
        responseCode = "409",
        description = "등록 상태 또는 동시 요청 충돌",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "CONCURRENT_REQUEST_CONFLICT",
                      summary = "등록 버전 충돌",
                      value =
                          """
                                                                  {
                                                                    "success": false,
                                                                    "error": {
                                                                      "code": "CONCURRENT_REQUEST_CONFLICT",
                                                                      "message": "동일한 리소스에 대한 요청이 동시에 처리되어 충돌이 발생했습니다."
                                                                    },
                                                                    "meta": {
                                                                      "requestId": "example-request-id",
                                                                      "timestamp": "2026-12-05T14:30:00Z"
                                                                    }
                                                                  }
                                                                  """),
                  @ExampleObject(
                      name = "RESOURCE_CONFLICT",
                      summary = "설치 등록 충돌",
                      value =
                          """
                                                                  {
                                                                    "success": false,
                                                                    "error": {
                                                                      "code": "RESOURCE_CONFLICT",
                                                                      "message": "현재 리소스 상태와 요청이 충돌합니다."
                                                                    },
                                                                    "meta": {
                                                                      "requestId": "example-request-id",
                                                                      "timestamp": "2026-12-05T14:30:00Z"
                                                                    }
                                                                  }
                                                                  """)
                })),
    @ApiResponse(
        responseCode = "415",
        description = "지원하지 않는 요청 Content-Type",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INVALID_REQUEST",
                        value =
                            """
                                            {
                                              "success": false,
                                              "error": {
                                                "code": "INVALID_REQUEST",
                                                "message": "요청 필드 또는 도메인 검증 조건이 올바르지 않습니다."
                                              },
                                              "meta": {
                                                "requestId": "example-request-id",
                                                "timestamp": "2026-12-05T14:30:00Z"
                                              }
                                            }
                                            """))),
    @ApiResponse(
        responseCode = "500",
        description = "서버 내부 오류",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INTERNAL_SERVER_ERROR",
                        value =
                            """
                                            {
                                              "success": false,
                                              "error": {
                                                "code": "INTERNAL_SERVER_ERROR",
                                                "message": "서버 처리 중 오류가 발생했습니다."
                                              },
                                              "meta": {
                                                "requestId": "example-request-id",
                                                "timestamp": "2026-12-05T14:30:00Z"
                                              }
                                            }
                                            """)))
  })
  CommonResponse<PushRegistrationResponse> updatePushRegistration(
      @Parameter(hidden = true) String userId,
      @Parameter(hidden = true) Authentication authentication,
      PushRegistrationRequest body,
      @Parameter(hidden = true) HttpServletRequest request);
}
