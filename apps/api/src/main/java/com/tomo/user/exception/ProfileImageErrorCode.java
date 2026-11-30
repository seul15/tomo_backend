package com.tomo.user.exception;

import com.tomo.common.exception.ErrorCode;

/** 프로필 이미지 검증 및 저장 오류 코드. */
public enum ProfileImageErrorCode implements ErrorCode {
  /** 이미지 파일이 없거나 손상된 경우. */
  INVALID_IMAGE_FILE(400, "이미지 파일이 유효하지 않습니다."),

  /** 이미지 파일의 크기가 허용 용량을 초과한 경우. */
  IMAGE_FILE_TOO_LARGE(413, "이미지 파일 크기가 허용 용량을 초과했습니다."),

  /** 지원하지 않는 이미지 형식 또는 애니메이션 파일인 경우. */
  UNSUPPORTED_IMAGE_FORMAT(415, "지원하지 않는 이미지 형식입니다."),

  /** 외부 이미지 저장소 업로드가 실패한 경우. */
  IMAGE_UPLOAD_FAILED(500, "이미지 저장 중 오류가 발생했습니다.");

  private final int httpStatus;
  private final String message;

  /**
   * 이미지 오류 상태와 공개 메시지를 설정한다.
   *
   * @param httpStatus HTTP 상태 코드
   * @param message 클라이언트에 반환할 오류 메시지
   */
  ProfileImageErrorCode(int httpStatus, String message) {
    this.httpStatus = httpStatus;
    this.message = message;
  }

  /**
   * 이미지 오류 코드를 반환한다.
   *
   * @return 오류 코드 이름
   */
  @Override
  public String code() {
    return name();
  }

  /**
   * 이미지 오류 메시지를 반환한다.
   *
   * @return 외부 공개 메시지
   */
  @Override
  public String message() {
    return message;
  }

  /**
   * HTTP 상태 코드를 반환한다.
   *
   * @return HTTP 상태 코드
   */
  @Override
  public int httpStatus() {
    return httpStatus;
  }
}
