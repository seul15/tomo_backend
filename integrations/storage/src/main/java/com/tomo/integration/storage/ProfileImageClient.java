package com.tomo.integration.storage;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

/** 프로필 이미지 저장소의 업로드, 표시, 삭제 및 정리 계약. */
public interface ProfileImageClient {
  /**
   * 검증된 정적 이미지를 저장한다.
   *
   * @param bytes 이미지 데이터
   * @param contentType 실제로 확인한 이미지 MIME 타입
   * @return 영구 URL(없으면 null)과 파일 식별자
   * @throws IOException 저장 실패
   */
  UploadedImage upload(byte[] bytes, String contentType) throws IOException;

  /** 영구 URL을 저장하지 않는 비공개 저장소의 표시용 서명 계약. */
  @FunctionalInterface
  interface Signer {
    /**
     * 이미지 표시용 주소를 생성한다.
     *
     * @param publicId 사용자 이미지 식별자. 기본 이미지는 null
     * @return 응답에만 사용할 주소
     * @throws IOException 서명 실패
     */
    String signUrl(String publicId) throws IOException;
  }

  /**
   * 현재 환경의 사용자 이미지만 삭제한다.
   *
   * @param publicId 파일 식별자
   * @throws IOException 저장소 요청 실패
   */
  void delete(String publicId) throws IOException;

  /**
   * 조회한 객체의 세대를 지원하는 저장소에서는 같은 세대만 삭제한다.
   *
   * @param asset 정리 대상
   * @throws IOException 삭제 실패
   */
  default void deleteListed(Asset asset) throws IOException {
    delete(asset.publicId());
  }

  /**
   * 현재 환경의 사용자 이미지를 한 페이지 조회한다.
   *
   * @param nextCursor 첫 페이지는 null
   * @return 정리 대상 후보와 다음 페이지 위치
   * @throws IOException 목록 조회 실패
   */
  AssetPage list(String nextCursor) throws IOException;

  /**
   * 업로드 완료 파일 정보.
   *
   * @param url 영구 이미지 URL 또는 null
   * @param publicId 저장소 삭제·식별용 ID
   */
  record UploadedImage(String url, String publicId) {}

  /**
   * 정리 대상 판별에 필요한 저장소 파일 정보.
   *
   * @param publicId 저장소 public ID
   * @param createdAt 저장 시각
   * @param generation 정리 시 사용할 객체 세대 번호. Cloudinary는 null
   */
  record Asset(String publicId, Instant createdAt, Long generation) {}

  /**
   * 저장소 목록 조회 결과.
   *
   * @param assets 현재 페이지의 파일 목록
   * @param nextCursor 다음 페이지 조회용 cursor
   */
  record AssetPage(List<Asset> assets, String nextCursor) {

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
