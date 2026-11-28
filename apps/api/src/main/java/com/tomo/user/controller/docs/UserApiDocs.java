package com.tomo.user.controller.docs;

import com.tomo.common.openapi.OpenApiConfig;
import com.tomo.common.response.CommonResponse;
import com.tomo.common.response.ErrorResponse;
import com.tomo.user.dto.request.SignupProfileRequest;
import com.tomo.user.dto.response.AuthenticatedUserResponse;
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
                  - `409 RESOURCE_CONFLICT`: 이미 점유된 닉네임 등 리소스 상태 충돌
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
                                                        "timestamp": "2026-11-29T00:00:00Z"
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
                                              "provider": "GOOGLE"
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
      @Parameter(hidden = true) HttpServletRequest request);
}
