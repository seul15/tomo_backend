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
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.multipart.MultipartFile;

/** 회원 계정 및 프로필 API 명세. */
@Tag(name = "User", description = "회원 계정, 프로필 및 알림·푸시 설정 API")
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
          Signup Token으로 기본 프로필과 필수 동의 3개를 저장해 회원가입을 완료하고 자동 로그인 토큰을 발급합니다.

          ### 요청 조건
          - `POST /api/v1/users/me/profile`로 요청하며 `Authorization: Bearer {signupToken}` 헤더가 필요하고 Access Token으로 대신 호출할 수 없으며 Path·Query Parameter는 없습니다.
          - `Content-Type: multipart/form-data`를 사용하며 필수 `request` 파트(`application/json` Blob)와 선택 `file` 파트(이미지 파일)를 전송합니다.
          - `request.nickname` (string, 필수): 완성형 한글·영문·숫자 2~12자의 닉네임입니다.
          - `request.agreements` (object, 필수): `age14OrOlder`(만 14세 이상 자기 확인), `termsAgreed`(서비스 이용약관 동의), `privacyAgreed`(개인정보 수집·이용 동의) 세 항목이 모두 `true`여야 하며 `agreementVersions`, 문서 ID, 문서 버전 번호는 전달하지 않습니다.
          - `file` (선택): JPG/JPEG·PNG·WebP 정적 이미지만 허용하며 5 MiB 이하, 가로·세로 각각 4,096픽셀 이하, 최대 픽셀 수·실제 파일 시그니처·디코딩 결과·확장자 일치를 검증합니다.
          - `file`은 손상·빈 파일·애니메이션 이미지를 허용하지 않고 2개 이상 전달하면 `400 INVALID_IMAGE_FILE`을 반환하며, MIME 타입이 없거나 `application/octet-stream`이면 실제 내용으로 검증하고 구체적인 MIME 타입이 있으면 실제 형식과 일치해야 합니다.
          - 이미지 URL이나 저장소 파일 식별자는 프론트에서 직접 입력받지 않으며 이미지 검증 오류는 400/413/415, 이미지 업로드 실패는 500으로 구분합니다.
          - 아래 JSON은 HTTP 전체 본문이 아니라 multipart의 `request` 파트 예시입니다.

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

          ### 처리 기준
          - Signup Token의 서명·만료·전용 타입을 검증하고 회원이 `PENDING` 상태인지 확인합니다.
          - 필수 확인·동의 항목 중 하나라도 명시적으로 `false`이면 가입 거부로 처리해 `PENDING` 계정과 소셜 식별 정보를 즉시 삭제하며, 값 누락은 명시적 거부로 보지 않습니다.
          - 가입을 완료하지 않은 `PENDING` 계정과 소셜 식별 정보는 최초 생성 시각부터 24시간이 지나면 주기적으로 삭제합니다.
          - 닉네임은 서비스 정책 1.0.2 §13의 형식·금칙어·중복 조건을 적용합니다.
          - 서버가 `AGE_14_OR_OLDER`, `TERMS_AGREED`, `PRIVACY_AGREED` 각각의 현재 승인 문서 버전을 조회하며 약관 시행일은 가입 가능 여부 검증에 사용하지 않습니다.
          - 프로필과 동의·확인 이력 세 건을 저장하고 모든 DB 처리가 성공한 경우에만 `ACTIVE`로 전환하며 이미 가입 완료된 계정의 중복 요청은 새 프로필·동의 이력을 만들지 않습니다.
          - `file`이 없으면 서비스 기본 프로필 이미지를 적용하며 서비스 기본 이미지 파일은 삭제하지 않습니다.
          - 운영 환경의 이미지 URL은 기본 1시간 동안 유효하며 서명 실패 시에도 가입은 성공하고 `profileImageUrl`은 `null`입니다.
          - 이미지 업로드는 회원 DB 트랜잭션 밖에서 수행해 성공 시 파일 식별자를 저장하고, 업로드 후 가입 DB 저장에 실패하면 신규 이미지를 보상 삭제하며 삭제 실패 파일은 미연결 파일 정리 대상으로 남깁니다.
          - 소셜 로그인에서 검증되어 저장된 이메일은 가입 완료 후 프로필 조회에서 반환되며 이메일이 없어도 가입할 수 있습니다.
          - 가입 완료 DB 커밋 후 기존 세션 발급 기능으로 자동 로그인을 처리하며, DB 커밋 후 로그인 토큰 발급에 실패해도 완료된 가입 상태는 유지되어 사용자는 기존 Google·Kakao 소셜 로그인으로 다시 인증할 수 있습니다.

          ### 응답 및 프론트 연동
          - `data`에는 `accessToken`, `refreshToken`, `accessTokenExpiresIn`(기본 3600초), `refreshTokenExpiresIn`(기본 604800초)과 `user`(`role`: `USER`, `nickname`, `profileImageUrl`)가 반환됩니다.
          - 프론트는 가입 완료 응답의 Access/Refresh Token 쌍을 저장해 이후 API에 사용하고 동일 Signup Token으로 가입 완료 요청을 다시 보내지 않습니다.
          - 사용자가 이미지 업로드를 생략해도 `request` JSON 파트는 반드시 `application/json` Blob 파트로 전송해야 하며 토큰 원문이나 이미지 파일 내용은 로그에 기록하지 않습니다.

          ### 오류 코드
          - `400 INVALID_REQUEST`: 가입 필수 JSON 파트·동의 세 값 누락 또는 올바르지 않은 요청
          - `400 INVALID_NICKNAME`: 닉네임 형식·금칙어 정책 위반
          - `400 INVALID_IMAGE_FILE`: 비어 있거나 손상된 이미지, 이미지 검증 조건 위반
          - `401 INVALID_SIGNUP_TOKEN`: 가입 토큰 검증 실패 또는 가입 완료/무효 계정
          - `403 PROFILE_CREATE_FORBIDDEN`: 가입 대상 프로필 변경 권한 없음 (명세상 정의)
          - `409 DUPLICATE_NICKNAME`: 이미 사용 중인 닉네임
          - `409 CONCURRENT_REQUEST_CONFLICT`: 가입 완료 중 동시 요청 충돌
          - `413 IMAGE_FILE_TOO_LARGE`: 업로드 허용 용량 초과
          - `415 UNSUPPORTED_IMAGE_FORMAT`: 허용하지 않는 확장자·이미지 포맷·애니메이션
          - `500 IMAGE_UPLOAD_FAILED`: 이미지 업로드 오류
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
                              "timestamp": "2026-11-29T00:00:00Z"
                            }
                          }
                          """),
                  @ExampleObject(
                      name = "DUPLICATE_NICKNAME",
                      value =
                          """
                          {
                            "success": false,
                            "error": {
                              "code": "DUPLICATE_NICKNAME",
                              "message": "이미 사용 중인 닉네임입니다."
                            },
                            "meta": {
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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

          ### 요청 조건
          - `GET /api/v1/users/me`로 요청하며 `Authorization: Bearer {accessToken}` 헤더가 필요하고 Path·Query·Body 입력값은 없습니다.
          - 사용자 ID는 인증된 Access Token에서 확인하며 다른 사용자의 ID를 지정하여 조회하는 API가 아닙니다.

          ### 처리 기준
          - `ACTIVE` 상태의 회원만 프로필을 조회할 수 있으며 사용자 정보와 연결된 소셜 계정 정보를 함께 조회합니다.
          - 인증 단계에서 `ACTIVE` 계정과 로그인 세션의 유효성을 확인하며 실패하면 `401 INVALID_ACCESS_TOKEN`을 반환합니다.
          - 인증 이후 프로필 조회 단계에서 `ACTIVE` 상태가 아닌 것으로 확인되면 `403 PROFILE_VIEW_FORBIDDEN`을 반환하고 사용자 또는 소셜 계정 연결 정보가 없으면 `404 RESOURCE_NOT_FOUND`를 반환합니다.
          - 운영 이미지 URL은 1시간 동안 유효하며 만료 시 내 정보를 다시 조회합니다.

          ### 응답 및 프론트 연동
          - `data`에는 `nickname`, `profileImageUrl`, `email`, `provider`(`GOOGLE` 또는 `KAKAO`), `notificationEnabled`, `pushEnabled`, `pushRegistrationVersion`이 포함되며 사용자 ID와 로그인 토큰은 포함되지 않습니다.
          - `profileImageUrl`은 기본 이미지 또는 업로드 이미지의 주소이며 서명 실패 또는 기존 데이터 누락 시 `null`일 수 있습니다.
          - `email`은 제공자가 검증한 이메일이 저장되며 저장된 이메일이 없거나 초기화된 경우 `null`일 수 있으므로 프론트에서는 `profileImageUrl`과 `email`의 `null` 상태를 처리해야 합니다.
          - `notificationEnabled`는 현재 To-do 알림 수신 설정으로 시스템 알림에는 적용하지 않으며 `pushEnabled`는 계정의 브라우저 푸시 수신 설정(기본 `false`)입니다.
          - `pushRegistrationVersion`은 현재 로그인 세션의 등록 변경 버전으로 변경 이력이 없으면 `null`이며 프론트에서 임의로 생성하지 않습니다.

          ### 오류 코드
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
                                "requestId": "req_01J9ABCDEF",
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
                                "requestId": "req_01J9ABCDEF",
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
                                "requestId": "req_01J9ABCDEF",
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
                                "requestId": "req_01J9ABCDEF",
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
                                "requestId": "req_01J9ABCDEF",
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

          ### 요청 조건
          - `PATCH /api/v1/users/me/profile`로 요청하며 `Authorization: Bearer {accessToken}` 헤더가 필요하고 Signup Token으로 대신 호출할 수 없으며 Path·Query Parameter는 없습니다.
          - `Content-Type: multipart/form-data`를 사용하며 선택 `request` 파트(`application/json` Blob)와 선택 `file` 파트(이미지 파일) 중 하나 이상을 전송합니다.
          - `request.nickname` (string, 선택): 변경할 닉네임으로 누락 또는 `null`이면 기존 값을 유지합니다.
          - `request.resetProfileImage` (boolean, 선택): `true`이면 기본 이미지로 복원하며 누락·`null`·`false`이고 `file`이 없으면 기존 이미지를 유지합니다.
          - 숫자 닉네임이나 문자열 Boolean 등의 암시적 타입 변환은 허용하지 않으며, 변경 요청이 없는 빈 요청·`{}`·`null` 닉네임만 전달·`false`만 전달 또는 `file`과 `resetProfileImage=true` 동시 전송은 `400 INVALID_REQUEST`를 반환합니다.
          - `file` (선택): JPG/JPEG·PNG·WebP 정적 이미지만 허용하며 5 MiB 이하, 가로·세로 각각 4,096픽셀 이하, 최대 픽셀 수·실제 파일 시그니처·디코딩 결과·확장자 일치를 검증합니다.
          - `file`은 손상·빈 파일·애니메이션을 허용하지 않고 2개 이상 전달하면 `400 INVALID_IMAGE_FILE`을 반환하며, MIME 타입이 없거나 `application/octet-stream`이면 실제 내용으로 검증하고 구체적인 MIME 타입이 있으면 실제 형식과 일치해야 합니다.
          - 이미지 URL이나 저장소 파일 식별자는 프론트에서 직접 입력받지 않으며 아래 JSON은 HTTP 전체 본문이 아닌 multipart의 `request` 파트 예시입니다.

          ```json
          {"nickname": "집중토모"}
          ```

          ```json
          {"resetProfileImage": true}
          ```

          ```json
          {"nickname": "집중토모", "resetProfileImage": true}
          ```

          ### 처리 기준
          - 변경할 닉네임은 2~12자·완성형 한글/영문/숫자·금칙어 및 NFC 정책을 적용하며 앞뒤 공백이나 허용하지 않는 문자를 임의로 제거하지 않습니다.
          - 닉네임 중복 여부는 대소문자를 구분하지 않고 확인하며 본인 계정은 중복 검사에서 제외하고 현재 닉네임과 완전히 동일한 값을 전달하면 닉네임 변경 없이 성공 처리할 수 있습니다.
          - 외부 이미지 업로드 전 회원 상태와 닉네임 형식·중복 여부를 사전 확인하며, 이미지 검증·업로드는 기존 회원가입 이미지 처리 기능을 재사용해 DB 트랜잭션 밖에서 수행하고 실패 시 DB 프로필을 변경하지 않습니다.
          - 사용자 행 잠금 아래 `ACTIVE` 상태와 닉네임 점유 여부를 다시 확인해 요청된 항목만 DB에 반영합니다.
          - 업로드 후 DB 저장에 실패하면 기존 프로필을 유지하고 신규 업로드 이미지의 보상 삭제를 시도하며, DB 커밋 후 교체된 기존 이미지의 참조 여부를 확인해 삭제하고 실패 시 기존 정기 정리 대상으로 남깁니다.
          - 기본 이미지는 삭제하지 않고 복원 시 업로드 이미지 public ID를 `null`로 변경합니다.

          ### 응답 및 프론트 연동
          - HTTP 200 응답에는 `data`가 없으며 `success` 및 `meta`만 포함합니다.
          - 닉네임과 새 이미지를 함께 변경할 때는 닉네임 JSON 파트와 `file` 파트를 함께 전송하며 수정된 프로필 정보가 필요하면 `GET /api/v1/users/me`를 호출합니다.

          ### 오류 코드
          - `400 INVALID_REQUEST`: 요청 형식·닉네임 검증 실패, 변경 항목 누락 또는 이미지 작업 조건 충돌
          - `400 INVALID_IMAGE_FILE`: 빈 이미지·복수 파일 또는 이미지 내용 검증 실패
          - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
          - `403 PROFILE_UPDATE_FORBIDDEN`: 프로필을 수정할 수 없는 계정 상태인 경우
          - `409 DUPLICATE_NICKNAME`: 이미 사용 중인 닉네임
          - `409 CONCURRENT_REQUEST_CONFLICT`: 동시 프로필 변경 충돌이 발생한 경우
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
                                "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
                              "timestamp": "2026-12-04T00:00:00Z"
                            }
                          }
                          """),
                  @ExampleObject(
                      name = "DUPLICATE_NICKNAME",
                      value =
                          """
                          {
                            "success": false,
                            "error": {
                              "code": "DUPLICATE_NICKNAME",
                              "message": "이미 사용 중인 닉네임입니다."
                            },
                            "meta": {
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
          Google·Kakao 소셜 OAuth 본인 확인 후 회원 탈퇴를 처리합니다.

          ### 요청 조건
          - `POST /api/v1/users/me/withdrawal`로 요청하며 `Authorization: Bearer {accessToken}` 헤더와 `Content-Type: application/json`이 필요합니다.
          - Google은 `authorizationCode`와 `codeVerifier`를 함께 전달합니다.
          - Kakao는 `authorizationCode`를 전달하고 `codeVerifier`는 보내지 않습니다.
          - `redirectUri`는 인가 코드 발급에 사용한 전체 URI로, 서버 허용 목록과 정확히 일치해야 합니다.
          - 허용 URI가 하나일 때만 `redirectUri`를 생략할 수 있습니다.
          - 제공자는 기존 DB 연결 정보로 판단합니다.

          ### 처리 기준
          - 기존 Access Token 세션과 현재 회원 상태를 검증하고 같은 회원의 중복 탈퇴를 분산락으로 방지합니다.
          - 새 OAuth 인가 코드를 교환해 제공자 고유 ID가 현재 계정과 일치하는지 확인하며 다른 계정은 연결 해제하지 않습니다.
          - Google Revoke 또는 Kakao Unlink 성공 후 DB 탈퇴를 진행하며 소셜 토큰은 저장하지 않습니다.
          - 현재 구현된 MVP 범위의 To-do(소프트 삭제된 항목 포함), 공부 카테고리, 집중 세션·회차·시간 구간, 회고·방해요소, 알림·알림 수신 설정, 약관 동의 이력 및 소셜 연결을 삭제합니다.
          - 약관 문서와 버전은 유지하며 친구·집중방 등 미구현 기능이나 별도 개인정보 보관·복구 기능은 현재 구현 범위에 포함하지 않습니다.
          - 회원 행을 `DELETE` 상태로 전환해 닉네임·프로필 이미지 URL·public ID를 초기화하고 기존 닉네임 점유를 해제하며, 동일 소셜 계정으로 재가입하더라도 기존 계정은 복구하지 않고 신규 사용자 ID 발급 및 가입 절차를 다시 진행합니다.
          - 사용자 행 잠금 아래 기존 로그인 세션을 다시 검증하고 모든 DB 로그인 세션을 삭제하며, DB 커밋 후 기존 Redis Refresh Token 폐기를 수행해 Redis 폐기 실패 시에도 DB 세션 삭제로 기존 토큰 사용을 차단합니다.
          - 탈퇴 트랜잭션에서 세션에 등록된 Firebase 설치 ID를 파기 Outbox에 보존하며, 다른 ACTIVE 회원의 유효 세션이 사용하는 설치 ID는 제외하고 DB 커밋 후 Firebase Admin SDK로 파기를 요청합니다.
          - Firebase 파기 실패는 설치 ID를 로그에 남기지 않고 지수형 간격으로 계속 재시도하며, 파기 작업이 끝날 때까지 해당 설치 ID의 재등록을 막습니다.
          - 분산 락 해제 중 장애가 발생해도 확정된 탈퇴 결과는 변경하지 않고 서버 로그에 기록하며, 집중 세션 Redis 정리는 기존 Outbox를 사용해 재시도 한도를 초과하면 `FAILED` 상태로 보존합니다.
          - DB 커밋 후 기존 업로드 이미지의 참조 여부를 확인해 정리하고 실패 시 기존 정기 정리 대상으로 남기며 기본 이미지는 삭제하지 않습니다.
          - DB 필수 작업 실패 시 전체 롤백하고 외부 연결 해제 성공 이후 DB 장애는 자동 복구할 수 없으며, 외부 연결 해제 실패나 응답 불확실 시 탈퇴 성공으로 처리하지 않으므로 재시도 시 새 OAuth 인가 코드가 필요합니다.

          ### 응답 및 프론트 연동
          - HTTP 200 응답으로 `data` 없이 `success`와 `meta`만 반환하며 응답 수신 후 프론트의 Access·Refresh Token을 제거하고 로그인 화면으로 이동합니다.
          - 탈퇴 전 삭제 범위를 안내하고 명시적인 사용자 확인을 받으며 OAuth 계정 선택은 비밀번호 재입력 또는 사용자 화면 조작을 서버가 증명하는 강한 재인증이 아님을 고려합니다.
          - Google은 탈퇴용 OAuth 요청에서 `prompt=select_account`와 기존 PKCE S256을 사용하고, Kakao는 지원 환경에서 `prompt=login`을 사용합니다(카카오톡 인앱 브라우저는 미지원).
          - `state`를 새로 생성해 콜백에서 탈퇴 목적과 현재 TOMO 로그인 세션의 일치를 확인하고 인증 취소·`state` 불일치 시 탈퇴 API를 호출하지 않으며, 기존 콜백을 재사용하되 일반 로그인 API 대신 새 인가 코드를 탈퇴 API에 전달합니다.
          - 이미 탈퇴한 계정의 토큰은 인증 필터에서 먼저 `401 INVALID_ACCESS_TOKEN`으로 거부될 수 있습니다.

          ### 오류 코드
          - `400 INVALID_REQUEST`: 인가 코드·PKCE 검증값 누락, 형식 또는 필드 조합 오류, `redirectUri` 검증 실패
          - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
          - `403 ACCOUNT_DELETION_FORBIDDEN`: 소셜 재인증 실패, 다른 소셜 계정 또는 탈퇴 권한이 없는 경우
          - `409 ACCOUNT_ALREADY_WITHDRAWN`: 이미 탈퇴 처리된 회원인 경우
          - `409 CONCURRENT_REQUEST_CONFLICT`: 동일 회원의 동시 탈퇴 요청 또는 데이터 변경 충돌이 발생한 경우
          - `415 INVALID_REQUEST`: 지원하지 않는 요청 Content-Type인 경우
          - `500 INTERNAL_SERVER_ERROR`: 외부 연결 해제 실패 또는 서버 내부 처리 오류
          """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH),
      requestBody =
          @RequestBody(
              description = "소셜 계정 회원 탈퇴 본인 확인 요청 본문",
              required = true,
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_VALUE,
                      schema = @Schema(implementation = UserWithdrawalRequest.class),
                      examples = {
                        @ExampleObject(
                            name = "Google 탈퇴 요청",
                            value =
                                """
                                {
                                  "redirectUri": "http://localhost:5173",
                                  "authorizationCode": "google-withdrawal-code",
                                  "codeVerifier": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                                }
                                """),
                        @ExampleObject(
                            name = "Kakao 탈퇴 요청",
                            value =
                                """
                                {
                                  "redirectUri": "http://localhost:5173",
                                  "authorizationCode": "kakao-withdrawal-code"
                                }
                                """)
                      })))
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
                                "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
          Access Token으로 인증된 본인의 To-do 알림 및 브라우저 푸시 수신 설정을 변경합니다.

          ### 요청 조건
          - `PATCH /api/v1/users/me/notification-settings`로 요청하며 `Authorization: Bearer {accessToken}` 헤더와 `Content-Type: application/json`이 필요합니다.
          - 요청 본문은 JSON 객체 하나만 허용하며 `notificationEnabled`와 `pushEnabled` 중 하나 이상을 JSON Boolean으로 전달해야 합니다.
          - 생략한 필드는 기존 값을 유지하며 `null`·문자열·숫자·중복 키·미지원 필드·빈 객체는 거부합니다.
          - To-do 수신 설정만 변경할 때는 `{"notificationEnabled":false}`, 웹 푸시만 변경할 때는 `{"pushEnabled":true}`, 두 설정을 동시에 변경할 때는 `{"notificationEnabled":true,"pushEnabled":true}` 형식을 사용합니다.

          ### 처리 기준
          - 신규 가입자의 To-do 수신 설정은 `true`, 브라우저 푸시 수신 설정은 `false`입니다.
          - 푸시 설정은 계정 단위로 적용되어 브라우저 권한을 허용하고 등록한 모든 유효한 로그인 세션에 반영됩니다.
          - 푸시 설정만 변경하면 기존 To-do 수신 설정 변경 시각은 보존하며 동일 설정 반복 요청도 200을 반환하고 수정 시각을 보존합니다.
          - 푸시나 To-do 수신을 활성화해도 지난 예약은 소급 생성·발송하지 않으며 비활성화해도 기존 알림은 삭제하지 않습니다.
          - 필수 시스템 알림의 서비스 내 수신 여부는 변경할 수 없습니다.

          ### 응답 및 프론트 연동
          - HTTP 200 응답으로 `data` 없이 `success`와 `meta`만 반환하며 변경 결과는 `GET /api/v1/users/me`에서 조회합니다.
          - 브라우저 알림 권한 요청과 FCM 등록은 프론트에서 별도로 진행해야 합니다.
          - `409 CONCURRENT_REQUEST_CONFLICT`가 발생하면 최신 상태를 확인한 후 다시 요청할 수 있습니다.

          ### 오류 코드
          - `400 INVALID_REQUEST`: 요청 본문 누락, 변경할 수신 설정 필드 미전달, 명시적 `null`·Boolean 형식 오류, 중복 또는 지원하지 않는 필드가 전달된 경우
          - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
          - `409 CONCURRENT_REQUEST_CONFLICT`: 동시 요청으로 DB 잠금 경합이 발생한 경우
          - `415 INVALID_REQUEST`: 지원하지 않는 요청 Content-Type인 경우
          - `500 INTERNAL_SERVER_ERROR`: 서버 내부 처리 오류
          """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH),
      requestBody =
          @RequestBody(
              description = "알림 수신 설정 변경 요청 본문",
              required = true,
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_VALUE,
                      schema = @Schema(implementation = NotificationSettingsUpdateRequest.class),
                      examples = {
                        @ExampleObject(
                            name = "To-do 알림만 변경",
                            value =
                                """
                                {
                                  "notificationEnabled": false
                                }
                                """),
                        @ExampleObject(
                            name = "브라우저 푸시만 변경",
                            value =
                                """
                                {
                                  "pushEnabled": true
                                }
                                """),
                        @ExampleObject(
                            name = "두 설정 동시 변경",
                            value =
                                """
                                {
                                  "notificationEnabled": true,
                                  "pushEnabled": true
                                }
                                """)
                      })))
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
                                "requestId": "req_01J9ABCDEF",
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
                                "requestId": "req_01J9ABCDEF",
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
                                "requestId": "req_01J9ABCDEF",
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
                                "requestId": "req_01J9ABCDEF",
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
                                "requestId": "req_01J9ABCDEF",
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
                                "requestId": "req_01J9ABCDEF",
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
          Access Token으로 인증된 현재 로그인 세션의 브라우저 푸시 설치 등록을 생성·갱신·해제합니다.

          ### 요청 조건
          - `PATCH /api/v1/users/me/push-registration`으로 요청하며 `Authorization: Bearer {accessToken}` 헤더와 `Content-Type: application/json`이 필요합니다.
          - 프론트에서 브라우저 권한을 허용하고 Firebase `register()` 및 `onRegistered()`로 얻은 FID를 전달합니다.
          - 요청 본문은 JSON 객체 하나만 허용하며 `fid`와 `expectedVersion`은 모두 필수 필드이고 등록 해제 시에는 `fid`에 `null`을 전달합니다.
          - 최초 등록은 `{"fid":"c123456789012345678901","expectedVersion":null}`, 등록 해제는 `{"fid":null,"expectedVersion":"2026-12-05T14:30:00.000001Z"}` 형식을 사용합니다.
          - 누락·중복·미지원 필드, 문자열이 아닌 값 및 잘못된 FID 형식은 거부합니다.

          ### 처리 기준
          - 등록은 현재 인증된 로그인 세션에만 연결되며 계정 ID·세션 ID는 본문으로 받지 않습니다.
          - 이전 버전의 동일 상태 재전송은 현재 버전을 반환하며 DB 상태를 변경하지 않고, 최신 버전의 동일 FID 재확인은 최소 1초 간격으로 갱신 시각을 기록합니다.
          - 최신 버전이 일치하면 FID 등록·교체·해제를 즉시 처리하며 등록 해제 직후에도 최신 버전으로 재등록할 수 있습니다.
          - 같은 계정의 FID가 다른 유효 세션에 연결되어 있다면 더 새로운 세션만 기존 연결을 이전받을 수 있으며 만료된 연결은 이전할 수 있습니다.
          - 다른 활성 계정에 연결된 FID는 가져올 수 없으므로 이전 계정 로그아웃 또는 Firebase 설치 초기화 후 재등록해야 합니다.
          - 계정 푸시 OFF일 때도 등록 정보를 유지할 수 있지만 실제 발송하지 않으며, 로그아웃·탈퇴·세션 만료 시 발송 대상에서 제외하고 Access Token 재발급은 등록을 유지합니다.
          - FCM 발송을 이미 요청한 메시지는 이후 변경에 따른 완전한 취소를 보장하지 않습니다.

          ### 응답 및 프론트 연동
          - HTTP 200 응답의 `data.version`에 다음 변경 요청에 사용할 서버 버전을 반환하며 변경 이력이 없는 해제 시 `null`을 반환합니다.
          - `expectedVersion`은 `GET /api/v1/users/me` 또는 이 API 응답에서 받은 값을 그대로 사용합니다.
          - 이전 버전으로 다른 상태를 요청해 `409 CONCURRENT_REQUEST_CONFLICT`가 반환되면 이전 요청을 그대로 자동 재시도하지 않고 프로필을 다시 조회해 현재 브라우저 권한 및 세션을 확인해야 합니다.

          ### 오류 코드
          - `400 INVALID_REQUEST`: 요청 본문 누락, `fid` 또는 `expectedVersion` 필드 누락·형식 오류, 중복 또는 지원하지 않는 필드가 전달된 경우
          - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
          - `409 CONCURRENT_REQUEST_CONFLICT`: 등록 버전이 일치하지 않는 상태 변경 요청 또는 DB 잠금 경합이 발생한 경우
          - `409 RESOURCE_CONFLICT`: 다른 로그인 세션의 설치 등록과 충돌한 경우
          - `415 INVALID_REQUEST`: 지원하지 않는 요청 Content-Type인 경우
          - `500 INTERNAL_SERVER_ERROR`: 서버 내부 처리 오류
          """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH),
      requestBody =
          @RequestBody(
              description = "브라우저 푸시 등록·갱신·해제 요청 본문",
              required = true,
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_VALUE,
                      schema = @Schema(implementation = PushRegistrationRequest.class),
                      examples = {
                        @ExampleObject(
                            name = "최초 등록",
                            value =
                                """
                                {
                                  "fid": "c123456789012345678901",
                                  "expectedVersion": null
                                }
                                """),
                        @ExampleObject(
                            name = "FID 교체",
                            value =
                                """
                                {
                                  "fid": "d987654321098765432109",
                                  "expectedVersion": "2026-12-05T14:30:00.000001Z"
                                }
                                """),
                        @ExampleObject(
                            name = "등록 해제",
                            value =
                                """
                                {
                                  "fid": null,
                                  "expectedVersion": "2026-12-05T14:30:00.000001Z"
                                }
                                """)
                      })))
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                                "requestId": "req_01J9ABCDEF",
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
                                "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                              "requestId": "req_01J9ABCDEF",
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
                                "requestId": "req_01J9ABCDEF",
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
                                "requestId": "req_01J9ABCDEF",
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
