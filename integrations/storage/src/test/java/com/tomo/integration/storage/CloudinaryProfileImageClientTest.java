package com.tomo.integration.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cloudinary.Api;
import com.cloudinary.Cloudinary;
import com.cloudinary.Uploader;
import com.cloudinary.api.ApiResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class CloudinaryProfileImageClientTest {

  private static final String PUBLIC_ID = "tomo/profiles/test-id";
  private static final String IMAGE_URL = "https://example.com/test.png";

  @Mock private Cloudinary cloudinary;
  @Mock private Uploader uploader;
  @Mock private Api api;

  private CloudinaryProfileImageClient client;

  @BeforeEach
  void setUp() {
    client = new CloudinaryProfileImageClient(cloudinary, "tomo/profiles");
  }

  @Test
  void uploadsImageSuccessfully() throws Exception {
    when(cloudinary.uploader()).thenReturn(uploader);
    when(uploader.upload(any(byte[].class), anyMap()))
        .thenReturn(
            Map.of(
                "secure_url", IMAGE_URL,
                "public_id", PUBLIC_ID));

    CloudinaryProfileImageClient.UploadedImage result =
        client.upload(new byte[] {1, 2, 3}, "image/png");

    assertThat(result.url()).isEqualTo(IMAGE_URL);
    assertThat(result.publicId()).isEqualTo(PUBLIC_ID);
    verify(uploader)
        .upload(
            any(byte[].class),
            argThat(
                options ->
                    "tomo/profiles".equals(options.get("asset_folder"))
                        && options.get("public_id") instanceof String publicId
                        && publicId.startsWith("tomo/profiles/")
                        && Boolean.FALSE.equals(options.get("overwrite"))));
  }

  @Test
  void rejectsInvalidUploadResponse() throws Exception {
    when(cloudinary.uploader()).thenReturn(uploader);
    when(uploader.upload(any(byte[].class), anyMap())).thenReturn(Map.of("secure_url", IMAGE_URL));

    assertThatThrownBy(() -> client.upload(new byte[] {1}, "image/png"))
        .isInstanceOf(IOException.class);
  }

  @Test
  void rejectsUploadOutsideProfileFolder() throws Exception {
    when(cloudinary.uploader()).thenReturn(uploader);
    when(uploader.upload(any(byte[].class), anyMap()))
        .thenReturn(Map.of("secure_url", IMAGE_URL, "public_id", "other-folder/test"));

    assertThatThrownBy(() -> client.upload(new byte[] {1}, "image/png"))
        .isInstanceOf(IOException.class);
  }

  @Test
  void propagatesUploadFailure() throws Exception {
    when(cloudinary.uploader()).thenReturn(uploader);
    when(uploader.upload(any(byte[].class), anyMap())).thenThrow(new IOException("upload failed"));

    assertThatThrownBy(() -> client.upload(new byte[] {1}, "image/png"))
        .isInstanceOf(IOException.class);
  }

  @Test
  void deletesUploadedImage() throws Exception {
    when(cloudinary.uploader()).thenReturn(uploader);
    when(uploader.destroy(eq(PUBLIC_ID), anyMap())).thenReturn(Map.of("result", "ok"));

    client.delete(PUBLIC_ID);

    verify(uploader).destroy(eq(PUBLIC_ID), anyMap());
  }

  @Test
  void acceptsAlreadyDeletedImage() throws Exception {
    when(cloudinary.uploader()).thenReturn(uploader);
    when(uploader.destroy(eq(PUBLIC_ID), anyMap())).thenReturn(Map.of("result", "not found"));

    client.delete(PUBLIC_ID);

    verify(uploader).destroy(eq(PUBLIC_ID), anyMap());
  }

  @Test
  void rejectsDeleteOutsideProfileFolder() {
    assertThatThrownBy(() -> client.delete("other-folder/test"))
        .isInstanceOf(IllegalArgumentException.class);

    verifyNoInteractions(cloudinary);
  }

  @Test
  void rejectsFailedDeletion() throws Exception {
    when(cloudinary.uploader()).thenReturn(uploader);
    when(uploader.destroy(eq(PUBLIC_ID), anyMap())).thenReturn(Map.of("result", "error"));

    assertThatThrownBy(() -> client.delete(PUBLIC_ID)).isInstanceOf(IOException.class);
  }

  @Test
  void listsOnlyProfileAssets() throws Exception {
    ApiResponse response = org.mockito.Mockito.mock(ApiResponse.class);

    when(cloudinary.api()).thenReturn(api);
    when(api.resources(anyMap())).thenReturn(response);

    when(response.get("resources"))
        .thenReturn(
            List.of(
                Map.of("public_id", PUBLIC_ID, "created_at", "2026-11-28T00:00:00Z"),
                Map.of(
                    "public_id", "other-folder/image",
                    "created_at", "2026-11-28T00:00:00Z")));

    when(response.get("next_cursor")).thenReturn("next-page");

    CloudinaryProfileImageClient.AssetPage result = client.list(null);

    assertThat(result.assets()).hasSize(1);
    assertThat(result.assets().get(0).publicId()).isEqualTo(PUBLIC_ID);
    assertThat(result.assets().get(0).createdAt()).isEqualTo(Instant.parse("2026-11-28T00:00:00Z"));
    assertThat(result.nextCursor()).isEqualTo("next-page");
    verify(api).resources(argThat(options -> "tomo/profiles/".equals(options.get("prefix"))));
  }

  @Test
  void rejectsMalformedAssetList() throws Exception {
    ApiResponse response = org.mockito.Mockito.mock(ApiResponse.class);

    when(cloudinary.api()).thenReturn(api);
    when(api.resources(anyMap())).thenReturn(response);
    when(response.get("resources")).thenReturn("invalid");

    assertThatThrownBy(() -> client.list(null)).isInstanceOf(IOException.class);
  }

  @Test
  void rejectsMalformedAssetMetadata() throws Exception {
    ApiResponse response = org.mockito.Mockito.mock(ApiResponse.class);

    when(cloudinary.api()).thenReturn(api);
    when(api.resources(anyMap())).thenReturn(response);
    when(response.get("resources")).thenReturn(List.of(Map.of("public_id", PUBLIC_ID)));

    assertThatThrownBy(() -> client.list(null)).isInstanceOf(IOException.class);
  }

  @Test
  void assetPageKeepsDefensiveCopy() {
    var assets = new ArrayList<CloudinaryProfileImageClient.Asset>();

    assets.add(
        new CloudinaryProfileImageClient.Asset(
            PUBLIC_ID, Instant.parse("2026-11-28T00:00:00Z"), null));

    var page = new CloudinaryProfileImageClient.AssetPage(assets, null);

    assets.clear();

    assertThat(page.assets()).hasSize(1);
    assertThatThrownBy(() -> page.assets().clear())
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  @DisplayName("로컬에서 개발 이미지 삭제를 거부하고 로컬 경로에만 업로드한다")
  void localIsolation() throws Exception {
    // given
    var local = new CloudinaryProfileImageClient(cloudinary, "tomo/local/profiles");
    when(cloudinary.uploader()).thenReturn(uploader);
    when(uploader.upload(any(byte[].class), anyMap()))
        .thenReturn(Map.of("secure_url", IMAGE_URL, "public_id", "tomo/local/profiles/test"));
    // when
    var image = local.upload(new byte[] {1}, "image/png");
    // then
    assertThat(image.publicId()).isEqualTo("tomo/local/profiles/test");
    verify(uploader)
        .upload(
            any(byte[].class),
            argThat(
                options ->
                    "tomo/local/profiles".equals(options.get("asset_folder"))
                        && options.get("public_id").toString().startsWith("tomo/local/profiles/")));
    assertThatThrownBy(() -> local.delete(PUBLIC_ID)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> client.delete(image.publicId()))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
