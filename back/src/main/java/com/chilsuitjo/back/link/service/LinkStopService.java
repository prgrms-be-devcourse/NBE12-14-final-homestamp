package com.chilsuitjo.back.link.service;

import com.chilsuitjo.back.action.dto.ActionBatch;
import com.chilsuitjo.back.action.dto.ActionStep;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionPipeline;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.link.dto.LinkRoom;
import com.chilsuitjo.back.link.dto.LinkStopRequest;
import com.chilsuitjo.back.link.entity.Link;
import com.chilsuitjo.back.link.repository.LinkRepository;
import com.chilsuitjo.back.link.repository.LinkStopStateStore;
import com.chilsuitjo.back.link.rule.LinkStopTransitions;
import com.chilsuitjo.back.link.rule.LinkToken;
import com.chilsuitjo.back.notification.rule.InvitePhoneClearResult;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 링크에서 문자 그만 받기({@code POST /api/public/links/stop}, 06 NOTI-8a, 03 K, #83).
 *
 * <p>없는 토큰만 {@code LINK_INVALID}다. 무효가 된 링크(재초대·연결·거주 종료 등)와 정산 완료·합류 전 기록인 호실에서도 받는다(불변식 5의 예외,
 * {@code ActionType.OPT_OUT}). 그 번호로 문자를 그만 보내는 것이 목적이라 링크가 지금 열리는지와 상관없다. 응답은 회원 번호든 아니든, 자리를 비웠든
 * 아니든 같다(번호가 회원인지·호실 상태가 드러나지 않게).
 *
 * <p>링크 행의 {@code phone_hmac}(발급 때 받은 번호, V23)이 근거다. 지금 자리의 번호가 아니라 그 링크를 받은 번호를 목록에 넣는다. 비어
 * 있으면(V23 전 발급, 발급 때 초대 번호가 없던 자리) 그 링크로 문자가 간 번호를 알 수 없어 아무것도 하지 않고 성공이다(짐작해 지금 번호로 채우지 않는다).
 *
 * <p>pipeline이 트랜잭션을 맡아 {@code @Transactional}을 두지 않는다(09 3-1). 결과별 처리:
 *
 * <ul>
 *   <li>{@code CLEARED}·{@code CLEARED_QUIET}: 목록 + 자리 번호 비움 + {@code OPT_OUT} 행동 한 줄(같은 링크는 키
 *       {@code link-stop:<링크>}로 한 줄. 다시 누르면 재생이고 목록·자리를 다시 바꾸지 않는다)
 *   <li>{@code UNCHANGED}: 목록만(회원 번호면 그것도 없음). 행동은 남기지 않는다(번호가 다른 옛 링크로 지금 자리 사람이 거부한 것처럼 보이지 않게)
 * </ul>
 *
 * <p>{@code CLEARED}면 링크를 발급한 회원에게 서비스 안 알림({@code COUNTERPART_OPTED_OUT})을 남긴다({@code
 * LinkStopStateStore#save}). 혼자 진행 이유 {@code OPTED_OUT}은 비운 자리를 {@code SoloRule.direct}가 읽어
 * 연다(#83).
 */
@Service
public class LinkStopService {

  private static final Logger log = LoggerFactory.getLogger(LinkStopService.class);

  private final LinkRepository links;
  private final LinkContentSource content;
  private final ActionPipeline pipeline;
  private final LinkStopStateStore stopStore;

  public LinkStopService(
      LinkRepository links,
      LinkContentSource content,
      ActionPipeline pipeline,
      LinkStopStateStore stopStore) {
    this.links = links;
    this.content = content;
    this.pipeline = pipeline;
    this.stopStore = stopStore;
  }

  public void stop(LinkStopRequest request) {
    String token = request == null ? null : request.token();
    if (token == null || token.isBlank()) {
      throw new BusinessException(ErrorCode.LINK_INVALID);
    }
    Link link =
        links
            .findByTokenHash(LinkToken.hash(token))
            .orElseThrow(() -> new BusinessException(ErrorCode.LINK_INVALID));
    if (link.getPhoneHmac() == null) {
      log.info("번호 HMAC이 없는 링크의 그만 받기: link={}", shortId(link));
      return;
    }
    // 행동 주체의 측(받는 자리의 측). 자리가 그 호실에 없으면(데이터 이상) 할 수 있는 것이 없다
    Optional<LinkRoom> room = content.room(link.getRoomRecordId(), link.getPartyId());
    if (room.isEmpty()) {
      log.warn("자리를 찾지 못한 링크의 그만 받기: link={}", shortId(link));
      return;
    }
    pipeline.executeAll(
        ActionBatch.of(
                link.getRoomRecordId(),
                Actor.link(link.getId(), room.get().recipientSide()),
                "link-stop:" + link.getId())
            .accessCheck(() -> lockLink(link))
            .step(
                ActionStep.of(
                        ActionType.OPT_OUT,
                        done -> ActionTarget.of(TargetKind.LINK, link.getId()),
                        stopStore,
                        LinkStopTransitions.INSTANCE)
                    .when(result -> result != InvitePhoneClearResult.UNCHANGED)));
  }

  /** 호실을 잠근 뒤 링크를 잠근다(#83 잠금 순서). 무효 링크도 받으므로 무효 여부는 보지 않는다. */
  private void lockLink(Link resolved) {
    Link current = links.findByIdForUpdate(resolved.getId()).orElseThrow();
    if (!current.getRoomRecordId().equals(resolved.getRoomRecordId())) {
      throw new IllegalStateException("링크의 호실이 바뀌었어요");
    }
  }

  private static String shortId(Link link) {
    return link.getId().toString().substring(0, 8);
  }
}
