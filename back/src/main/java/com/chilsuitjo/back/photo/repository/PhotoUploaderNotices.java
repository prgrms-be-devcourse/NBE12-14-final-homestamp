package com.chilsuitjo.back.photo.repository;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.notification.service.InAppNotifier;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 사진을 올린 측에게 그 사진의 서비스 안 알림을 남긴다(사진 속 다른 사람의 요청, 06 PHO-7·7a). 대상은 그 사진이다. 올린 측이 회원이 아니면(탈퇴 등) 남기지
 * 않는다. 원인 업무의 트랜잭션 안에서 부른다({@link InAppNotifier}).
 */
@Component
@RequiredArgsConstructor
public class PhotoUploaderNotices {

  private final CounterpartReader parties;
  private final InAppNotifier notifications;

  public boolean notify(UUID roomRecordId, PartySide uploadedBy, UUID photoId, InAppTopic topic) {
    PartyFacts uploader = parties.read(roomRecordId, uploadedBy).mine();
    if (uploader.memberId() == null) {
      return false;
    }
    return notifications.notify(
        new InfoCommand(
            uploader.memberId(), roomRecordId, topic, RequestTarget.of(TargetKind.PHOTO, photoId)));
  }
}
