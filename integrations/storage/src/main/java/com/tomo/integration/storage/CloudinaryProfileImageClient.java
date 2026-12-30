package com.tomo.integration.storage;

import com.cloudinary.Cloudinary;
import com.cloudinary.utils.ObjectUtils;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Cloudinary Java SDK 호출만 담당하는 프로필 이미지 연동 클래스. */
public final class CloudinaryProfileImageClient implements ProfileImageClient {
  /** 개발 계정에서 로컬 테스트 이미지에만 사용하는 폴더. */
  public static final String LOCAL_FOLDER = "tomo/local/profiles";

  /** 개발 서버의 업로드 및 주기적 정리 대상 폴더. */
  public static final String DEV_FOLDER = "tomo/profiles";

  private final String folder;
  private final String prefix;
  private final Cloudinary cloudinary;

  /**
   * 실행 환경의 Cloudinary 접속 정보를 설정한다.
   *
   * @param cloudName Cloudinary cloud name
   * @param apiKey Cloudinary API key
   * @param folder 환경별 프로필 폴더
   * @param apiSecret Cloudinary API secret
   */
  public CloudinaryProfileImageClient(
      String cloudName, String apiKey, String apiSecret, String folder) {
    this(
        new Cloudinary(
            ObjectUtils.asMap(
                "cloud_name", cloudName,
                "api_key", apiKey,
                "api_secret", apiSecret,
                "secure", true)),
        folder);
  }

  /**
   * Cloudinary SDK를 직접 전달받아 테스트에서 외부 통신을 대체한다.
   *
   * @param folder 환경별 프로필 폴더
   * @param cloudinary Cloudinary SDK 인스턴스
   */
  CloudinaryProfileImageClient(Cloudinary cloudinary, String folder) {
    if (!LOCAL_FOLDER.equals(folder) && !DEV_FOLDER.equals(folder)) {
      throw new IllegalArgumentException("허용되지 않은 프로필 이미지 경로입니다.");
    }
    this.folder = folder;
    this.prefix = folder + "/";
    this.cloudinary = Objects.requireNonNull(cloudinary);
  }

  /**
   * 검증 완료된 바이너리를 프로필 전용 폴더에 새 이미지로 업로드한다.
   *
   * @param contentType 검증된 이미지 MIME 타입
   * @param bytes 정적 이미지 바이트
   * @return Cloudinary 보안 URL과 삭제용 public ID
   * @throws IOException 네트워크 또는 Cloudinary 요청 실패
   */
  @Override
  public UploadedImage upload(byte[] bytes, String contentType) throws IOException {
    @SuppressWarnings("unchecked")
    Map<String, Object> result =
        cloudinary
            .uploader()
            .upload(
                bytes,
                ObjectUtils.asMap(
                    "public_id",
                    prefix + UUID.randomUUID(),
                    "asset_folder",
                    folder,
                    "resource_type",
                    "image",
                    "overwrite",
                    false,
                    "unique_filename",
                    false));
    Object url = result.get("secure_url");
    Object publicId = result.get("public_id");
    if (!(url instanceof String imageUrl)
        || imageUrl.isBlank()
        || !(publicId instanceof String id)
        || !isUserImage(id)) {
      throw new IOException("이미지 저장 응답에 필수 식별 정보가 없습니다.");
    }
    return new UploadedImage(imageUrl, id);
  }

  /**
   * 본 서비스 프로필 폴더에 속하는 파일 한 건을 삭제한다.
   *
   * @param publicId 저장소의 파일 식별자
   * @throws IllegalArgumentException 삭제 대상이 프로필 이미지 전용 경로에 속하지 않는 경우
   * @throws IOException Cloudinary 이미지 삭제 요청 실패 또는 외부 응답 오류
   */
  @Override
  public void delete(String publicId) throws IOException {
    if (!isUserImage(publicId)) {
      throw new IllegalArgumentException("프로필 이미지 삭제 범위를 벗어났습니다.");
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> result =
        cloudinary
            .uploader()
            .destroy(publicId, ObjectUtils.asMap("resource_type", "image", "invalidate", true));
    Object status = result.get("result");
    if (!"ok".equals(status) && !"not found".equals(status)) {
      throw new IOException("프로필 이미지 삭제 요청이 완료되지 않았습니다.");
    }
  }

  /**
   * 미연결 이미지 검사를 위해 전용 폴더의 파일 목록을 페이지 단위로 조회한다.
   *
   * @param nextCursor 이전 페이지의 cursor. 첫 페이지에서는 null
   * @return 현재 페이지와 다음 페이지 cursor
   * @throws IOException Cloudinary 파일 목록 또는 메타데이터 응답 형식이 올바르지 않은 경우
   */
  @Override
  public AssetPage list(String nextCursor) throws IOException {
    Map<String, Object> options =
        new HashMap<>(
            Map.of(
                "resource_type", "image", "type", "upload", "prefix", prefix, "max_results", 500));
    if (nextCursor != null && !nextCursor.isBlank()) {
      options.put("next_cursor", nextCursor);
    }
    Map<?, ?> result;
    try {
      result = cloudinary.api().resources(options);
    } catch (Exception exception) {
      throw new IOException("Cloudinary 이미지 목록 조회 실패", exception);
    }
    List<Asset> assets = new ArrayList<>();
    Object resources = result.get("resources");
    if (!(resources instanceof List<?> rows)) {
      throw new IOException("Cloudinary 파일 목록 응답 형식이 올바르지 않습니다.");
    }
    for (Object item : rows) {
      if (!(item instanceof Map<?, ?> row)
          || !(row.get("public_id") instanceof String id)
          || !(row.get("created_at") instanceof String createdAt)) {
        throw new IOException("Cloudinary 파일 메타데이터가 올바르지 않습니다.");
      }
      if (isUserImage(id)) {
        assets.add(new Asset(id, Instant.parse(createdAt), null));
      }
    }
    Object cursor = result.get("next_cursor");
    return new AssetPage(assets, cursor instanceof String value ? value : null);
  }

  private boolean isUserImage(String id) {
    if (id == null || !id.startsWith(prefix)) {
      return false;
    }
    String name = id.substring(prefix.length());
    return !name.isBlank() && !name.contains("/") && !name.equals("..") && !name.equals(".");
  }
}
