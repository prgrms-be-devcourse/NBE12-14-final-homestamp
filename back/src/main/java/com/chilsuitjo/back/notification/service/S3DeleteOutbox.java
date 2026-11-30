package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.entity.Outbox;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 지운 사진 파일을 S3에서 지울 줄({@code outbox} S3_DELETE, 06 PHO-5b, 05 2-9). 사진 지우기({@code ERASE_PHOTO})의
 * {@code StateStore.save} 안에서 부르고, 행동과 함께 커밋되거나 함께 롤백된다. 줄을 꺼내 실제로 지우는 작업자는 따로 만든다.
 *
 * <p>고아 확인 줄({@link OrphanCheckOutbox})과 달리 새 트랜잭션을 열지 않는다. 지우기가 롤백되면(가린 사본 검사 실패 등, PHO-5d) 파일도
 * 남아야 하기 때문이다.
 */
@Service
public class S3DeleteOutbox {

  private final OutboxRepository outbox;

  S3DeleteOutbox(OutboxRepository outbox) {
    this.outbox = outbox;
  }

  /**
   * @param originalKey {@code photos/…/original.jpg}
   * @param thumbKey {@code photos/…/thumb.jpg}
   * @param now 행동 시각. 작업자가 바로 꺼낼 수 있게 다음 시도 시각도 이 값이다
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void schedule(String originalKey, String thumbKey, Instant now) {
    outbox.save(Outbox.s3Delete(originalKey, thumbKey, now));
  }
}
