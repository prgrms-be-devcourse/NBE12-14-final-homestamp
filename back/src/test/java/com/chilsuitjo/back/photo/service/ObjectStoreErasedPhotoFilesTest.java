package com.chilsuitjo.back.photo.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.photo.repository.PhotoObjectStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 지운 사진 파일 한 쌍을 사진 저장소에서 지운다(06 PHO-5b). */
class ObjectStoreErasedPhotoFilesTest {

  private final List<String> deleted = new ArrayList<>();
  private final ObjectStoreErasedPhotoFiles files = new ObjectStoreErasedPhotoFiles(store(null));

  @Test
  void 원본을_먼저_썸네일을_그다음_지운다() {
    files.delete("photos/r/a/original.jpg", "photos/r/a/thumb.jpg");

    assertThat(deleted).containsExactly("photos/r/a/original.jpg", "photos/r/a/thumb.jpg");
  }

  @Test
  void 사진_폴더_밖의_키는_하나도_지우지_않는다() {
    assertThatThrownBy(() -> files.delete("pending/a/original.jpg", "photos/r/a/thumb.jpg"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> files.delete("photos/r/a/original.jpg", "audit/deletions/x.json"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(deleted).isEmpty();
  }

  @Test
  void 원본을_지우지_못하면_예외를_그대로_던져_작업자가_다시_시도하게_한다() {
    ObjectStoreErasedPhotoFiles failing =
        new ObjectStoreErasedPhotoFiles(store("photos/r/a/original.jpg"));

    assertThatThrownBy(() -> failing.delete("photos/r/a/original.jpg", "photos/r/a/thumb.jpg"))
        .isInstanceOf(IllegalStateException.class);
    assertThat(deleted).isEmpty();
  }

  private PhotoObjectStore store(String failOn) {
    return new PhotoObjectStore() {
      @Override
      public Optional<ObjectHead> head(String key) {
        throw new UnsupportedOperationException();
      }

      @Override
      public byte[] readStart(String key, String eTag, int bytes) {
        throw new UnsupportedOperationException();
      }

      @Override
      public void copy(String sourceKey, String targetKey, String eTag) {
        throw new UnsupportedOperationException();
      }

      @Override
      public void delete(String key) {
        if (key.equals(failOn)) {
          throw new IllegalStateException("S3 down");
        }
        deleted.add(key);
      }
    };
  }
}
