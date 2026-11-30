package com.tomo.user.exception;

import com.tomo.common.response.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/** 프로필 이미지 업로드 용량 초과 오류를 공통 응답 형식으로 처리한다. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ProfileImageExceptionHandler {

  /**
   * multipart 요청의 업로드 용량 초과를 이미지 오류로 반환한다.
   *
   * @param exception 업로드 크기 제한 초과 예외
   * @param request 현재 HTTP 요청
   * @return HTTP 413 IMAGE_FILE_TOO_LARGE 응답
   */
  @ExceptionHandler(MaxUploadSizeExceededException.class)
  public ResponseEntity<ErrorResponse> handleMaxUploadSizeExceeded(
      MaxUploadSizeExceededException exception, HttpServletRequest request) {

    ProfileImageErrorCode errorCode = ProfileImageErrorCode.IMAGE_FILE_TOO_LARGE;

    return ResponseEntity.status(errorCode.httpStatus())
        .body(ErrorResponse.from(errorCode, request.getRequestId()));
  }
}
