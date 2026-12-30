package com.tomo.user.service;

import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.integration.storage.ProfileImageClient;
import com.tomo.user.exception.ProfileImageErrorCode;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

/** 가입과 프로필 변경에서 같은 파일 검사·업로드·삭제 정책을 재사용한다. */
@Service
public class ProfileImageService {
  private static final Logger LOG = LoggerFactory.getLogger(ProfileImageService.class);
  private static final long MAX_SIZE_BYTES = 5L * 1024 * 1024;
  private static final int MAX_SIDE = 4096;

  private final ProfileImageClient client;
  private final String defaultImageUrl;
  private final ProfileImageClient.Signer signer;

  /**
   * 클라우드 저장소 연동과 기본 프로필 이미지 URL을 주입받는다.
   *
   * @param signer 비공개 저장소의 URL 서명 기능. 영구 URL을 사용하는 환경에서는 null
   * @param client 이미지 저장소 SDK 연동
   * @param defaultImageUrl 서비스가 제공하는 기본 프로필 이미지 URL. 비공개 저장소에서는 사용하지 않는다
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Spring이 관리하는 이미지 저장소 연동 Bean을 주입받으며 외부에 참조를 반환하지 않는다.")
  public ProfileImageService(
      ProfileImageClient client,
      @Value("${tomo.profile.default-image-url:}") String defaultImageUrl,
      @Nullable ProfileImageClient.Signer signer) {
    this.client = client;
    this.signer = signer;
    this.defaultImageUrl = signer == null ? defaultImageUrl : null;
  }

  /**
   * 선택 이미지가 없으면 기본 이미지 저장 정보를 반환하고, 있으면 검증 후 업로드한다.
   *
   * <p>비공개 저장소에서는 URL을 저장하지 않고 응답 시점에만 서명한다.
   *
   * @param file 검증할 선택 파일 정보. null은 정상적인 이미지 미등록
   * @return 영구 URL과 파일 식별자. 비공개 기본 이미지는 두 값 모두 null
   * @throws BusinessException 파일이 무효이거나 이미지 저장소에서 실패한 경우
   */
  public StoredImage uploadOrDefault(UploadFile file) {
    if (file == null) {
      return defaultImage();
    }
    byte[] bytes = file.bytes();

    if (bytes.length == 0) {
      throw new BusinessException(ProfileImageErrorCode.INVALID_IMAGE_FILE);
    }
    if (bytes.length > MAX_SIZE_BYTES) {
      throw new BusinessException(ProfileImageErrorCode.IMAGE_FILE_TOO_LARGE);
    }

    String verifiedType = validateFile(file.filename(), file.contentType(), bytes);
    try {
      ProfileImageClient.UploadedImage result = client.upload(bytes, verifiedType);
      return new StoredImage(result.url(), result.publicId());
    } catch (IOException | RuntimeException exception) {
      LOG.error("프로필 이미지 업로드 실패. type={}", exception.getClass().getSimpleName());
      throw new BusinessException(ProfileImageErrorCode.IMAGE_UPLOAD_FAILED);
    }
  }

  private StoredImage defaultImage() {
    if (defaultImageUrl != null && defaultImageUrl.isBlank()) {
      throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
    }
    return new StoredImage(defaultImageUrl, null);
  }

  /**
   * 인증 완료 회원의 기존 기본 이미지 대체 정책을 적용한다.
   *
   * @param url 저장된 이미지 주소
   * @param publicId 저장소 식별자
   * @return 표시용 주소. 서명 장애 시 null
   */
  public String loginUrl(String url, String publicId) {
    if ((url == null || url.isBlank()) && defaultImageUrl != null) {
      url = defaultImage().url();
    }
    return displayUrl(url, publicId);
  }

  /**
   * 비공개 저장소의 임시 주소는 응답에만 포함한다.
   *
   * @param url DB에 저장된 영구 주소
   * @param publicId 사용자 이미지 식별자 또는 null
   * @return 표시용 주소. 서명 실패 또는 기존 미등록 데이터는 null
   */
  public String displayUrl(String url, String publicId) {
    if (signer == null) {
      return url;
    }
    try {
      return signer.signUrl(publicId);
    } catch (IOException exception) {
      Throwable cause = exception.getCause();
      // 서명 URL과 IAM 응답에 포함될 수 있는 인증 정보를 로그에서 제외한다.
      LOG.warn(
          "프로필 이미지 URL 발급 실패. type={}, cause={}",
          cause == null ? exception.getClass().getSimpleName() : cause.getClass().getSimpleName(),
          cause == null || cause.getCause() == null
              ? "none"
              : cause.getCause().getClass().getSimpleName());
      return null;
    }
  }

  /**
   * 가입 실패 후 외부에 남은 신규 업로드 파일을 최선 노력으로 삭제한다.
   *
   * <p>삭제 실패는 원래 예외를 덮지 않으며 주기적 정리 작업에서 다시 탐색한다.
   *
   * @param publicId 삭제할 파일 ID. 기본 이미지(null)는 건너뜀
   */
  public void deleteQuietly(String publicId) {
    if (publicId == null) {
      return;
    }
    try {
      client.delete(publicId);
    } catch (Exception exception) {
      LOG.warn("프로필 이미지 보상 삭제 실패. 주기적 정리 대상. type={}", exception.getClass().getSimpleName());
    }
  }

  /**
   * 이미지 확장자, MIME 타입, 파일 내용 및 크기를 검증한다.
   *
   * @param filename 원본 파일명
   * @param contentType 요청에서 전달한 MIME 타입
   * @return 디코딩 결과와 일치하는 표준 MIME 타입
   * @param bytes 이미지 파일 바이트
   * @throws BusinessException 지원하지 않는 형식이거나 이미지가 유효하지 않은 경우
   */
  private static String validateFile(String filename, String contentType, byte[] bytes) {
    if (filename == null || filename.isBlank()) {
      throw new BusinessException(ProfileImageErrorCode.UNSUPPORTED_IMAGE_FORMAT);
    }
    String lower = filename.toLowerCase(Locale.ROOT);
    String expected;
    if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
      expected = "JPEG";
    } else if (lower.endsWith(".png")) {
      expected = "PNG";
    } else if (lower.endsWith(".webp")) {
      expected = "WEBP";
    } else {
      throw new BusinessException(ProfileImageErrorCode.UNSUPPORTED_IMAGE_FORMAT);
    }

    String declaredMime = contentType == null ? "" : contentType.trim();

    boolean hasSpecificMime =
        !declaredMime.isEmpty() && !"application/octet-stream".equalsIgnoreCase(declaredMime);

    if (hasSpecificMime) {
      boolean matches =
          ("JPEG".equals(expected) && "image/jpeg".equalsIgnoreCase(declaredMime))
              || ("PNG".equals(expected) && "image/png".equalsIgnoreCase(declaredMime))
              || ("WEBP".equals(expected) && "image/webp".equalsIgnoreCase(declaredMime));

      if (!matches) {
        throw new BusinessException(ProfileImageErrorCode.UNSUPPORTED_IMAGE_FORMAT);
      }
    }

    if (!hasSignature(expected, bytes)) {
      throw new BusinessException(ProfileImageErrorCode.UNSUPPORTED_IMAGE_FORMAT);
    }
    if ("WEBP".equals(expected) && hasWebpAnimation(bytes)
        || "PNG".equals(expected) && hasPngAnimation(bytes)) {
      throw new BusinessException(ProfileImageErrorCode.UNSUPPORTED_IMAGE_FORMAT);
    }

    try (ImageInputStream imageStream =
        ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
      if (imageStream == null) {
        throw new BusinessException(ProfileImageErrorCode.INVALID_IMAGE_FILE);
      }
      java.util.Iterator<ImageReader> readers = ImageIO.getImageReaders(imageStream);
      if (!readers.hasNext()) {
        throw new BusinessException(ProfileImageErrorCode.UNSUPPORTED_IMAGE_FORMAT);
      }
      ImageReader reader = readers.next();
      try {
        reader.setInput(imageStream);
        String decodedFormat = reader.getFormatName().toUpperCase(Locale.ROOT);
        if (!expected.equals(decodedFormat)) {
          throw new BusinessException(ProfileImageErrorCode.UNSUPPORTED_IMAGE_FORMAT);
        }
        int width = reader.getWidth(0);
        int height = reader.getHeight(0);
        if (width < 1 || height < 1 || width > MAX_SIDE || height > MAX_SIDE) {
          throw new BusinessException(ProfileImageErrorCode.INVALID_IMAGE_FILE);
        }
        int frameCount = reader.getNumImages(true);
        if (frameCount != 1) {
          throw new BusinessException(ProfileImageErrorCode.UNSUPPORTED_IMAGE_FORMAT);
        }
        BufferedImage decoded = reader.read(0);
        if (decoded == null) {
          throw new BusinessException(ProfileImageErrorCode.INVALID_IMAGE_FILE);
        }
        return "image/" + expected.toLowerCase(Locale.ROOT);
      } finally {
        reader.dispose();
      }
    } catch (BusinessException exception) {
      throw exception;
    } catch (IOException | RuntimeException exception) {
      throw new BusinessException(ProfileImageErrorCode.INVALID_IMAGE_FILE);
    }
  }

  /**
   * 이미지 파일의 실제 시그니처가 예상 형식과 일치하는지 확인한다.
   *
   * @param format 예상 이미지 형식
   * @param b 파일 바이트 배열
   * @return 시그니처가 일치하면 true
   */
  private static boolean hasSignature(String format, byte[] b) {
    if ("PNG".equals(format)) {
      return b.length >= 8
          && (b[0] & 255) == 137
          && b[1] == 'P'
          && b[2] == 'N'
          && b[3] == 'G'
          && b[4] == 13
          && b[5] == 10
          && b[6] == 26
          && b[7] == 10;
    }
    if ("JPEG".equals(format)) {
      return b.length > 3 && (b[0] & 255) == 255 && (b[1] & 255) == 216 && (b[2] & 255) == 255;
    }
    return b.length > 20 && matchAscii(b, 0, "RIFF") && matchAscii(b, 8, "WEBP");
  }

  /**
   * WebP 청크에서 애니메이션 정보를 확인한다.
   *
   * @param b WebP 파일 바이트 배열
   * @return 애니메이션 정보가 포함되어 있으면 true
   */
  private static boolean hasWebpAnimation(byte[] b) {
    // RIFF 청크를 따라가며 VP8X 애니메이션 비트 및 ANIM/ANMF만 검사한다.
    int offset = 12;
    while (offset + 8 <= b.length) {
      long chunkLength =
          (b[offset + 4] & 255L)
              | (b[offset + 5] & 255L) << 8
              | (b[offset + 6] & 255L) << 16
              | (b[offset + 7] & 255L) << 24;
      if ("VP8X".equals(readAscii(b, offset, 4))
          && chunkLength > 0
          && offset + 8 < b.length
          && (b[offset + 8] & 0x02) != 0) {
        return true;
      }
      if ("ANIM".equals(readAscii(b, offset, 4)) || "ANMF".equals(readAscii(b, offset, 4))) {
        return true;
      }
      long next = (long) offset + 8 + chunkLength + (chunkLength % 2);
      if (next > b.length || next <= offset) {
        break;
      }
      offset = (int) next;
    }
    return false;
  }

  /**
   * PNG 청크에서 APNG 애니메이션 정보를 확인한다.
   *
   * @param b PNG 파일 바이트 배열
   * @return 애니메이션 청크가 존재하면 true
   */
  private static boolean hasPngAnimation(byte[] b) {
    // PNG의 유효한 청크 헤더에 위치한 acTL만 애니메이션으로 처리한다.
    int offset = 8;
    while (offset + 12 <= b.length) {
      long chunkLength =
          (b[offset] & 255L) << 24
              | (b[offset + 1] & 255L) << 16
              | (b[offset + 2] & 255L) << 8
              | (b[offset + 3] & 255L);
      if ("acTL".equals(readAscii(b, offset + 4, 4))) {
        return true;
      }
      long next = (long) offset + 12 + chunkLength;
      if (next > b.length || next <= offset) {
        break;
      }
      offset = (int) next;
    }
    return false;
  }

  /**
   * 바이트 배열에서 지정한 구간을 ASCII 문자열로 읽는다.
   *
   * @param bytes 원본 바이트 배열
   * @param offset 읽기를 시작할 위치
   * @param length 읽을 바이트 수
   * @return ASCII 문자열
   */
  private static String readAscii(byte[] bytes, int offset, int length) {
    return new String(bytes, offset, length, java.nio.charset.StandardCharsets.US_ASCII);
  }

  /**
   * 바이트 배열의 지정 위치에서 ASCII 문자열 일치 여부를 확인한다.
   *
   * @param bytes 원본 바이트 배열
   * @param offset 비교 시작 위치
   * @param value 비교할 문자열
   * @return 지정 위치의 문자열이 일치하면 true
   */
  private static boolean matchAscii(byte[] bytes, int offset, String value) {
    for (int index = 0; index < value.length(); index++) {
      if ((char) bytes[offset + index] != value.charAt(index)) {
        return false;
      }
    }
    return true;
  }

  /**
   * HTTP MultipartFile에 의존하지 않고 이미지 바이트와 메타데이터를 전달한다.
   *
   * @param filename 원본 파일 이름
   * @param contentType 클라이언트가 선언한 MIME 타입
   * @param bytes 파일 내용. 외부 변조를 막기 위해 방어적으로 복사
   */
  public record UploadFile(String filename, String contentType, byte[] bytes) {
    /**
     * 파일 정보를 생성하고 바이트 배열을 방어적으로 복사한다.
     *
     * @param filename 원본 파일 이름
     * @param contentType 클라이언트가 전달한 MIME 타입
     * @param bytes 업로드 파일 바이트 배열
     */
    public UploadFile {
      bytes = bytes == null ? new byte[0] : bytes.clone();
    }

    /**
     * 내부 파일 바이트를 방어적 복사로 반환한다.
     *
     * @return 복사된 바이트 배열
     */
    @Override
    public byte[] bytes() {
      return bytes.clone();
    }
  }

  /**
   * 사용자 테이블에 함께 저장할 이미지 정보.
   *
   * @param url 영구 URL. 서명이 필요한 저장소에서는 null
   * @param publicId 업로드 파일 식별자. 기본 이미지는 null
   */
  public record StoredImage(String url, String publicId) {}
}
