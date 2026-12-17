package com.tomo.integration.storage;

import com.cloudinary.Cloudinary;
import com.cloudinary.utils.ObjectUtils;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Cloudinary Java SDK 호출만 담당하는 프로필 이미지 연동 클래스. */
public final class CloudinaryProfileImageClient {
  private static final String FOLDER = "tomo/profiles";
  private static final String PREFIX = FOLDER + "/";
  private final Cloudinary cloudinary;

  /**
   * 실행 환경의 Cloudinary 접속 정보를 설정한다.
   *
   * @param cloudName Cloudinary cloud name
   * @param apiKey Cloudinary API key
   * @param apiSecret Cloudinary API secret
   */
  public CloudinaryProfileImageClient(String cloudName, String apiKey, String apiSecret) {
    this(
        new Cloudinary(
            ObjectUtils.asMap(
                "cloud_name", cloudName,
                "api_key", apiKey,
                "api_secret", apiSecret,
                "secure", true)));
  }

  /**
   * Cloudinary SDK를 직접 전달받아 테스트에서 외부 통신을 대체한다.
   *
   * @param cloudinary Cloudinary SDK 인스턴스
   */
  CloudinaryProfileImageClient(Cloudinary cloudinary) {
    this.cloudinary = Objects.requireNonNull(cloudinary);
  }

  /**
   * 검증 완료된 바이너리를 프로필 전용 폴더에 새 이미지로 업로드한다.
   *
   * @param bytes 정적 이미지 바이트
   * @return Cloudinary 보안 URL과 삭제용 public ID
   * @throws IOException 네트워크 또는 Cloudinary 요청 실패
   */
  public UploadedImage upload(byte[] bytes) throws IOException {
    @SuppressWarnings("unchecked")
    Map<String, Object> result =
        cloudinary
            .uploader()
            .upload(
                bytes,
                ObjectUtils.asMap(
                    "public_id",
                    PREFIX + UUID.randomUUID(),
                    "asset_folder",
                    FOLDER,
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
        || !id.startsWith(PREFIX)) {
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
  public void delete(String publicId) throws IOException {
    if (publicId == null || !publicId.startsWith(PREFIX)) {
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
   * @throws Exception Cloudinary Admin API 조회 실패
   */
  public AssetPage list(String nextCursor) throws Exception {
    Map<String, Object> options =
        ObjectUtils.asMap(
            "resource_type", "image", "type", "upload", "prefix", PREFIX, "max_results", 500);
    if (nextCursor != null && !nextCursor.isBlank()) {
      options.put("next_cursor", nextCursor);
    }
    Map<?, ?> result = cloudinary.api().resources(options);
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
      if (id.startsWith(PREFIX)) {
        assets.add(new Asset(id, Instant.parse(createdAt)));
      }
    }
    Object cursor = result.get("next_cursor");
    return new AssetPage(assets, cursor instanceof String value ? value : null);
  }

  /**
   * 업로드 완료 파일 정보.
   *
   * @param url HTTPS 이미지 URL
   * @param publicId 저장소 삭제·식별용 ID
   */
  public record UploadedImage(String url, String publicId) {}

  /**
   * 정리 대상 판별에 필요한 Cloudinary 파일 정보.
   *
   * @param publicId Cloudinary public ID
   * @param createdAt 저장 시각
   */
  public record Asset(String publicId, Instant createdAt) {}

  /**
   * Admin API 목록 조회 결과.
   *
   * @param assets 현재 페이지의 파일 목록
   * @param nextCursor 다음 페이지 조회용 cursor
   */
  public record AssetPage(List<Asset> assets, String nextCursor) {

    /**
     * 전달받은 파일 목록을 불변 목록으로 복사한다.
     *
     * @param assets 현재 페이지의 파일 목록
     * @param nextCursor 다음 페이지 조회용 cursor
     */
    public AssetPage {
      assets = List.copyOf(assets);
    }

    /**
     * 외부에서 내부 목록을 변경할 수 없도록 불변 목록을 반환한다.
     *
     * @return 현재 페이지의 불변 파일 목록
     */
    @Override
    public List<Asset> assets() {
      return List.copyOf(assets);
    }
  }
}
