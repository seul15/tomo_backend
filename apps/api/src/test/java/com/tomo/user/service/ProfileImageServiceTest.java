package com.tomo.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.common.exception.BusinessException;
import com.tomo.integration.storage.ProfileImageClient;
import com.tomo.user.exception.ProfileImageErrorCode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

@ExtendWith(MockitoExtension.class)
class ProfileImageServiceTest {
  @Mock private ProfileImageClient client;
  @Mock private ProfileImageClient.Signer signed;

  @Test
  @DisplayName("이미지를 생략하면 업로드 없이 기본 URL을 반환한다")
  void returnsDefaultImage() {
    // given
    ProfileImageService service =
        new ProfileImageService(client, "https://example.com/default.png", null);

    // when
    ProfileImageService.StoredImage result = service.uploadOrDefault(null);

    // then
    assertThat(result.url()).isEqualTo("https://example.com/default.png");
    assertThat(result.publicId()).isNull();
    verifyNoInteractions(client);
  }

  @Test
  @DisplayName("실제 PNG 파일을 디코딩하고 저장소 업로드 결과를 반환한다")
  void uploadsValidPng() throws Exception {
    // given
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", output);
    byte[] bytes = output.toByteArray();
    MockMultipartFile file = new MockMultipartFile("file", "profile.png", "image/png", bytes);
    when(client.upload(any(byte[].class), eq("image/png")))
        .thenReturn(
            new ProfileImageClient.UploadedImage("https://img.example/p.png", "tomo/profiles/p"));
    ProfileImageService service =
        new ProfileImageService(client, "https://example.com/default.png", null);

    // when
    ProfileImageService.StoredImage result =
        service.uploadOrDefault(
            new ProfileImageService.UploadFile(
                file.getOriginalFilename(), file.getContentType(), file.getBytes()));

    // then
    assertThat(result.publicId()).isEqualTo("tomo/profiles/p");
    verify(client).upload(bytes, "image/png");
  }

  @Test
  @DisplayName("파일이 빈 경우 400 INVALID_IMAGE_FILE을 반환한다")
  void rejectsEmptyFile() {
    // given
    MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[0]);
    ProfileImageService service =
        new ProfileImageService(client, "https://example.com/default.png", null);

    // when
    // then
    assertThatThrownBy(
            () ->
                service.uploadOrDefault(
                    new ProfileImageService.UploadFile(
                        file.getOriginalFilename(), file.getContentType(), file.getBytes())))
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex ->
                assertThat(ex.getErrorCode()).isEqualTo(ProfileImageErrorCode.INVALID_IMAGE_FILE));
    verifyNoInteractions(client);
  }

  @Test
  @DisplayName("파일 크기가 5MiB를 초과하면 413을 반환한다")
  void rejectsOversize() {
    // given
    byte[] bytes = new byte[5 * 1024 * 1024 + 1];
    MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", bytes);
    ProfileImageService service =
        new ProfileImageService(client, "https://example.com/default.png", null);

    // when
    // then
    assertThatThrownBy(
            () ->
                service.uploadOrDefault(
                    new ProfileImageService.UploadFile(
                        file.getOriginalFilename(), file.getContentType(), file.getBytes())))
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex ->
                assertThat(ex.getErrorCode())
                    .isEqualTo(ProfileImageErrorCode.IMAGE_FILE_TOO_LARGE));
    verifyNoInteractions(client);
  }

  @Test
  @DisplayName("확장자와 실제 파일 형식이 다르면 415를 반환한다")
  void rejectsMismatchedImageFormat() throws Exception {
    // given
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", output);
    MockMultipartFile file =
        new MockMultipartFile("file", "wrong.jpg", "image/jpeg", output.toByteArray());
    ProfileImageService service =
        new ProfileImageService(client, "https://example.com/default.png", null);

    // when
    // then
    assertThatThrownBy(
            () ->
                service.uploadOrDefault(
                    new ProfileImageService.UploadFile(
                        file.getOriginalFilename(), file.getContentType(), file.getBytes())))
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex ->
                assertThat(ex.getErrorCode())
                    .isEqualTo(ProfileImageErrorCode.UNSUPPORTED_IMAGE_FORMAT));
    verifyNoInteractions(client);
  }

  @Test
  @DisplayName("저장소 업로드 실패는 500 IMAGE_UPLOAD_FAILED를 반환한다")
  void handlesUploadFailure() throws Exception {
    // given
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", output);
    byte[] bytes = output.toByteArray();
    when(client.upload(any(byte[].class), eq("image/png"))).thenThrow(new IOException("저장소 연결 실패"));
    ProfileImageService service =
        new ProfileImageService(client, "https://example.com/default.png", null);

    // when
    // then
    assertThatThrownBy(
            () ->
                service.uploadOrDefault(
                    new ProfileImageService.UploadFile("photo.png", "image/png", bytes)))
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex ->
                assertThat(ex.getErrorCode()).isEqualTo(ProfileImageErrorCode.IMAGE_UPLOAD_FAILED));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"application/octet-stream", ""})
  @DisplayName("MIME 정보가 없거나 일반 바이너리인 정상 PNG는 업로드를 허용한다")
  void acceptsPngWithoutSpecificMime(String contentType) throws Exception {
    // given
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", output);
    byte[] bytes = output.toByteArray();

    when(client.upload(any(byte[].class), eq("image/png")))
        .thenReturn(
            new ProfileImageClient.UploadedImage(
                "https://img.example/profile.png", "tomo/profiles/profile"));

    ProfileImageService service =
        new ProfileImageService(client, "https://example.com/default.png", null);

    // when
    ProfileImageService.StoredImage result =
        service.uploadOrDefault(
            new ProfileImageService.UploadFile("profile.png", contentType, bytes));

    // then
    assertThat(result.url()).isEqualTo("https://img.example/profile.png");
    assertThat(result.publicId()).isEqualTo("tomo/profiles/profile");
    verify(client).upload(bytes, "image/png");
  }

  @Test
  @DisplayName("MIME 타입이 실제 이미지 형식과 다르면 415를 반환한다")
  void rejectsMismatchedMimeType() throws Exception {
    // given
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", output);

    ProfileImageService service =
        new ProfileImageService(client, "https://example.com/default.png", null);

    // when
    // then
    assertThatThrownBy(
            () ->
                service.uploadOrDefault(
                    new ProfileImageService.UploadFile(
                        "profile.png", "image/jpeg", output.toByteArray())))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(ProfileImageErrorCode.UNSUPPORTED_IMAGE_FORMAT));

    verifyNoInteractions(client);
  }

  @Test
  @DisplayName("이미지 가로 길이가 4096픽셀을 초과하면 400을 반환한다")
  void rejectsImageWidthOverLimit() throws Exception {
    // given
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(4097, 2, BufferedImage.TYPE_INT_RGB), "png", output);

    ProfileImageService service =
        new ProfileImageService(client, "https://example.com/default.png", null);

    // when
    // then
    assertThatThrownBy(
            () ->
                service.uploadOrDefault(
                    new ProfileImageService.UploadFile(
                        "wide.png", "image/png", output.toByteArray())))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(ProfileImageErrorCode.INVALID_IMAGE_FILE));

    verifyNoInteractions(client);
  }

  @Test
  @DisplayName("기본 이미지는 DB에 URL과 식별자를 남기지 않고 표시할 때만 서명한다")
  void signsDefaultOnlyOnRead() {
    // given
    ProfileImageService service = new ProfileImageService(client, "unused", signed);
    // when
    var stored = service.uploadOrDefault(null);
    // then
    assertThat(stored).isEqualTo(new ProfileImageService.StoredImage(null, null));
    verifyNoInteractions(signed);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = "key")
  @DisplayName("운영 URL은 저장된 주소를 재사용하지 않고 매번 서명한다")
  void signsEachRead(String key) throws IOException {
    // given
    ProfileImageService service = new ProfileImageService(client, "unused", signed);
    when(signed.signUrl(key)).thenReturn("first", "second");
    // then
    assertThat(service.displayUrl("old", key)).isEqualTo("first");
    assertThat(service.displayUrl(null, key)).isEqualTo("second");
  }

  @Test
  @DisplayName("저장소 조회 장애는 null로 처리하고 업무 코드의 오류는 전파한다")
  void handlesOnlyStorageFailures() throws IOException {
    // given
    ProfileImageService service = new ProfileImageService(client, "unused", signed);
    when(signed.signUrl("key"))
        .thenThrow(new IOException())
        .thenThrow(new IllegalArgumentException());
    // then
    assertThat(service.displayUrl(null, "key")).isNull();
    assertThatThrownBy(() -> service.displayUrl(null, "key"))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
