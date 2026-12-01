package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.dto.SmsNoticeCommand;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.repository.InAppNotificationRepository;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import com.chilsuitjo.back.notification.repository.SmsGateway;
import com.chilsuitjo.back.notification.rule.DeliveryPollSchedule;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.rule.RenotifyKey;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.notification.service.InAppNotificationService;
import com.chilsuitjo.back.notification.service.InviteLinks;
import com.chilsuitjo.back.notification.service.LinkAddresses;
import com.chilsuitjo.back.notification.service.NoticeOutbox;
import com.chilsuitjo.back.notification.service.NoticeWaitStart;
import com.chilsuitjo.back.notification.service.OutboxWorker;
import com.chilsuitjo.back.notification.service.RecipientDirectory;
import com.chilsuitjo.back.notification.service.RenotifyWorker;
import com.chilsuitjo.back.notification.service.SmsOptOuts;
import com.chilsuitjo.back.notification.service.SmsSendGate;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 연결 회원에게 가는 재통지(SV-25, 03 1-1 "재통지도 서비스 안 알림으로"). 재통지 행동 하나에 서비스 안 알림(통지 {@code IN_APP} + 알림함 줄)이
 * 늘 가고, 문자는 지금 설정으로 정한다. 실제 작업자·pipeline·DB로 돈다. 수신 거부 목록은 지금 room이 채우지 않아(NOTI-8 전) 테스트 전용 스파이가 이
 * 호실에서만 {@code optedOut}을 참으로 바꾼다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "spring.datasource.hikari.connection-init-sql=SET search_path TO state, record, log, public",
      "app.outbox.worker.enabled=false"
    })
@ActiveProfiles("test")
class ConnectedRenotifyTest {

  /** 다른 테스트와 겹치지 않는 지역 코드(앞 두 자리 99는 시·도 '테스트'). */
  private static final String REGION = "9999999989";

  private static final Duration UNCONFIRMED = Duration.ofHours(24);

  /** 수신 거부로 볼 호실. */
  private static final Set<UUID> OPTED_OUT_ROOMS = ConcurrentHashMap.newKeySet();

  /** 잠근 뒤 확인이 읽은 자리 사실은 연결 회원인데 저장 때 회원이 이미 탈퇴한 경합을 흉내 낼 호실 → 그 회원. */
  private static final Map<UUID, UUID> STALE_CONNECTED = new ConcurrentHashMap<>();

  /** 문자 줄 넣기가 실패할 호실. */
  private static final Set<UUID> FAILING_OUTBOX_ROOMS = ConcurrentHashMap.newKeySet();

  @Autowired private RenotifyWorker worker;
  @Autowired private NoticeWaitStart waitStart;
  @Autowired private NoticeRepository notices;
  @Autowired private InAppNotificationRepository inApp;
  @Autowired private InAppNotificationService inbox;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private JdbcTemplate jdbc;
  @MockitoSpyBean private CounterpartReader counterparts;
  @MockitoSpyBean private NoticeOutbox noticeOutbox;
  @Autowired private OutboxRepository outboxRepository;
  @Autowired private InviteLinks inviteLinks;
  @Autowired private LinkAddresses linkAddresses;
  @Autowired private RecipientDirectory recipients;
  @Autowired private SmsOptOuts smsOptOuts;
  @Autowired private SmsGateway gateway;
  @Autowired private DeliveryPollSchedule deliveryPollSchedule;
  @Autowired private SmsSendGate sendGate;
  @Autowired private OutboxWorker outboxWorker;

  private Instant now;
  private UUID room;
  private UUID landlord;
  private UUID landlordMember;

  @BeforeEach
  void setUp() {
    now = Instant.now().truncatedTo(ChronoUnit.MICROS);
    jdbc.update(
        "INSERT INTO region (code, sido, dong) VALUES (?, '테스트', '연결재통지동') ON CONFLICT DO NOTHING",
        REGION);
    room = room();
    seat(room, "TENANT", member(true));
    landlordMember = member(true);
    landlord = seat(room, "LANDLORD", landlordMember);
    doAnswer(
            invocation -> {
              RoomParties real = (RoomParties) invocation.callRealMethod();
              UUID roomId = invocation.getArgument(0);
              PartyFacts c = real.counterpart();
              UUID stale = STALE_CONNECTED.get(roomId);
              if (stale != null) {
                return new RoomParties(
                    real.phase(),
                    real.mine(),
                    new PartyFacts(
                        c.partyId(),
                        stale,
                        com.chilsuitjo.back.notification.rule.PartyPresence.CONNECTED,
                        null,
                        true,
                        false,
                        c.maskedName()));
              }
              if (!OPTED_OUT_ROOMS.contains(roomId)) {
                return real;
              }
              return new RoomParties(
                  real.phase(),
                  real.mine(),
                  new PartyFacts(
                      c.partyId(),
                      c.memberId(),
                      c.presence(),
                      c.sharingStoppedAt(),
                      c.smsEnabled(),
                      true,
                      c.maskedName()));
            })
        .when(counterparts)
        .read(any(), any());
    // 스파이 대상이 트랜잭션 필수(MANDATORY)라 스텁을 거는 호출도 트랜잭션 안에서 한다
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(status ->
            doAnswer(
                    invocation -> {
                      SmsNoticeCommand command = invocation.getArgument(0);
                      if (FAILING_OUTBOX_ROOMS.contains(command.roomRecordId())) {
                        throw new IllegalStateException("테스트: 문자 줄 넣기 실패");
                      }
                      return invocation.callRealMethod();
                    })
                .when(noticeOutbox)
                .enqueueSms(any()));
  }

  @Test
  void 문자를_끈_회원에게는_서비스_안_알림으로만_재통지하고_만든_시각을_닿은_시각으로_본다() {
    smsEnabled(false);
    UUID request = dueRequest();
    inAppNotice(request, landlord, "REQUEST", "REQUESTED");

    worker.runOnce(50);

    List<Map<String, Object>> renotices = renotices(request);
    assertThat(renotices)
        .singleElement()
        .satisfies(n ->
            assertThat(n)
                .containsEntry("channel", "IN_APP")
                .containsEntry("status", "REQUESTED")
                .containsEntry("recipient_party_id", landlord)
                .containsEntry("link_id", null)
                .containsEntry("delivered_at", null));
    UUID notice = (UUID) renotices.getFirst().get("id");
    assertThat(notifications(request))
        .singleElement()
        .satisfies(n ->
            assertThat(n)
                .containsEntry("kind", "RESPONSE")
                .containsEntry("notice_id", notice)
                .containsEntry("member_id", landlordMember));
    Instant created = ((Timestamp) renotices.getFirst().get("created_at")).toInstant();
    assertThat(unconfirmedDue(request)).isEqualTo(created.plus(UNCONFIRMED));
    assertThat(renotifyActions())
        .singleElement()
        .satisfies(
            a -> assertThat(a).containsEntry("idempotency_key", RenotifyKey.of(request, null)));
  }

  @Test
  void 문자를_켠_회원에게는_알림과_문자가_한_행동으로_가고_먼저_읽은_알림이_미확인_기한을_정한다() {
    // 첫 통지 때는 문자를 껐다가(서비스 안 알림만) 재통지 전에 켰다: 재통지는 잠근 뒤 읽은 지금 설정을 따른다
    UUID request = dueRequest();
    inAppNotice(request, landlord, "REQUEST", "REQUESTED");

    worker.runOnce(50);

    assertThat(renotices(request))
        .extracting(n -> n.get("channel"))
        .containsExactlyInAnyOrder("IN_APP", "SMS");
    UUID sms = renotice(request, "SMS");
    assertThat(outboxRows(sms)).isEqualTo(1);
    assertThat(renotifyActions()).hasSize(1);
    assertThat(unconfirmedDue(request)).isNull();

    Instant before = Instant.now();
    read(renotifyNotification(request));
    Instant readAt = unconfirmedDue(request).minus(UNCONFIRMED);
    assertThat(readAt).isAfterOrEqualTo(before.truncatedTo(ChronoUnit.MICROS));
    assertThat(status(renotice(request, "IN_APP"))).isEqualTo("VIEWED");

    // 뒤늦은 문자 전달은 이미 정한 미확인 기한을 바꾸지 않는다
    reach(sms, Instant.now());
    assertThat(unconfirmedDue(request)).isEqualTo(readAt.plus(UNCONFIRMED));
  }

  @Test
  void 문자가_먼저_닿으면_그_시각이_미확인_기한이고_뒤의_알림_읽음은_바꾸지_않는다() {
    UUID request = dueRequest();
    smsNotice(request, landlord, "REQUEST", "DELIVERED");

    worker.runOnce(50);

    UUID sms = renotice(request, "SMS");
    Instant reachedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    reach(sms, reachedAt);
    assertThat(unconfirmedDue(request)).isEqualTo(reachedAt.plus(UNCONFIRMED));

    read(renotifyNotification(request));
    assertThat(status(renotice(request, "IN_APP"))).isEqualTo("VIEWED");
    assertThat(unconfirmedDue(request)).isEqualTo(reachedAt.plus(UNCONFIRMED));
  }

  @Test
  void 문자를_켰지만_번호가_수신_거부면_알림만_가고_읽을_때부터_미확인_기한을_센다() {
    OPTED_OUT_ROOMS.add(room);
    UUID request = dueRequest();
    inAppNotice(request, landlord, "REQUEST", "VIEWED");

    worker.runOnce(50);

    assertThat(renotices(request))
        .singleElement()
        .satisfies(n -> assertThat(n).containsEntry("channel", "IN_APP"));
    assertThat(unconfirmedDue(request)).isNull();

    read(renotifyNotification(request));
    assertThat(unconfirmedDue(request)).isNotNull();
  }

  @Test
  void 두_번_돌려도_동시에_돌려도_재통지_알림은_기회당_한_벌이다() throws Exception {
    UUID request = dueRequest();
    inAppNotice(request, landlord, "REQUEST", "VIEWED");

    CountDownLatch go = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      List<Future<Integer>> runs = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        runs.add(
            pool.submit(() -> {
              go.await();
              return worker.runOnce(50);
            }));
      }
      go.countDown();
      for (Future<Integer> run : runs) {
        run.get(30, TimeUnit.SECONDS);
      }
    } finally {
      pool.shutdownNow();
    }
    worker.runOnce(50);

    assertThat(renotices(request)).hasSize(2); // IN_APP + SMS 한 벌
    assertThat(notifications(request)).hasSize(1);
    assertThat(renotifyActions()).hasSize(1);
  }

  @Test
  void 잠근_뒤_확인과_저장_사이에_받는_회원이_탈퇴했으면_알림도_문자도_행동도_남지_않는다() {
    UUID request = dueRequest();
    inAppNotice(request, landlord, "REQUEST", "VIEWED");
    // 자리 사실은 아직 연결 회원으로 읽히지만 회원 행은 이미 탈퇴: 저장에서 알림을 만들 수 없어 행동째 되돌린다
    jdbc.update(
        "UPDATE member SET status = 'WITHDRAWN', withdrawn_at = CURRENT_TIMESTAMP WHERE id = ?",
        landlordMember);
    STALE_CONNECTED.put(room, landlordMember);

    worker.runOnce(50);

    assertThat(renotices(request)).isEmpty();
    assertThat(notifications(request)).isEmpty();
    assertThat(renotifyActions()).isEmpty();
  }

  @Test
  void 답했거나_거둔_요청은_기한이_지나도_재통지가_없다() {
    UUID answered = dueRequest();
    inAppNotice(answered, landlord, "REQUEST", "VIEWED");
    jdbc.update("UPDATE response_request SET status = 'ANSWERED' WHERE id = ?", answered);
    UUID unconfirmed = dueRequest();
    inAppNotice(unconfirmed, landlord, "REQUEST", "VIEWED");
    jdbc.update(
        "UPDATE response_request SET status = 'UNCONFIRMED', unconfirmed_due_at = ? WHERE id = ?",
        Timestamp.from(now.minusSeconds(1)),
        unconfirmed);

    worker.runOnce(50);

    assertThat(renotices(answered)).isEmpty();
    assertThat(renotices(unconfirmed)).isEmpty();
    assertThat(notifications(answered)).isEmpty();
  }

  @Test
  void 공유를_그만둔_회원에게는_재통지가_없다() {
    jdbc.update(
        "UPDATE party SET status = 'SHARING_STOPPED', sharing_stopped_at = ? WHERE id = ?",
        Timestamp.from(now.minusSeconds(30)),
        landlord);
    UUID request = dueRequest();
    inAppNotice(request, landlord, "REQUEST", "VIEWED");

    worker.runOnce(50);

    assertThat(renotices(request)).isEmpty();
  }

  @Test
  void 초대_문자로_첫_통지가_닿은_뒤_연결된_회원에게도_재통지는_링크_없이_알림과_문자로_간다() {
    UUID request = dueRequest();
    UUID inviteNotice = smsNotice(request, landlord, "INVITE", "DELIVERED");
    UUID link = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO link (id, room_record_id, kind, party_id, token_hash, issued_by_member_id,
          invalidated_at, invalidated_reason, created_at, version)
        VALUES (?, ?, 'INVITE', ?, ?, ?, CURRENT_TIMESTAMP, 'CONNECTED', ?, 0)
        """,
        link,
        room,
        landlord,
        "hash-" + link,
        member(true),
        Timestamp.from(now.minus(Duration.ofDays(3))));
    jdbc.update("UPDATE notice SET link_id = ? WHERE id = ?", link, inviteNotice);

    worker.runOnce(50);

    assertThat(renotices(request))
        .extracting(n -> n.get("channel") + ":" + n.get("link_id"))
        .containsExactlyInAnyOrder("IN_APP:null", "SMS:null");
    assertThat(renotifyActions())
        .singleElement()
        .satisfies(
            a -> assertThat(a).containsEntry("idempotency_key", RenotifyKey.of(request, link)));
  }

  @Test
  void 초대_단계에서_이미_재통지한_뒤_연결해도_연결은_새_기회가_아니라_다시_보내지_않는다() {
    UUID request = dueRequest();
    UUID link = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO link (id, room_record_id, kind, party_id, token_hash, issued_by_member_id,
          invalidated_at, invalidated_reason, created_at, version)
        VALUES (?, ?, 'INVITE', ?, ?, ?, CURRENT_TIMESTAMP, 'CONNECTED', ?, 0)
        """,
        link,
        room,
        landlord,
        "hash-" + link,
        member(true),
        Timestamp.from(now.minus(Duration.ofDays(3))));
    UUID invite = smsNotice(request, landlord, "INVITE", "DELIVERED");
    UUID oldRenotify = smsNotice(request, landlord, "RENOTIFY", "DELIVERED");
    jdbc.update(
        "UPDATE notice SET link_id = ?, created_at = ? WHERE id IN (?, ?)",
        link,
        Timestamp.from(now.minus(Duration.ofHours(50))),
        invite,
        oldRenotify);
    jdbc.update(
        "UPDATE notice SET created_at = ? WHERE id = ?",
        Timestamp.from(now.minus(Duration.ofHours(30))),
        oldRenotify);

    worker.runOnce(50);

    assertThat(renotices(request)).extracting(n -> n.get("id")).containsExactly(oldRenotify);
    assertThat(notifications(request)).isEmpty();
    assertThat(renotifyActions()).isEmpty();
  }

  @Test
  void 그_자리에_간_요청_통지가_취소된_것뿐이면_재통지가_없다() {
    UUID request = dueRequest();
    inAppNotice(request, landlord, "REQUEST", "REQUESTED");
    jdbc.update("UPDATE notice SET status = 'CANCELLED' WHERE response_request_id = ?", request);

    worker.runOnce(50);

    assertThat(renotices(request)).isEmpty();
    assertThat(renotifyActions()).isEmpty();
  }

  @Test
  void 번호를_고쳐_새_기회가_된_뒤_연결하면_새_기회에서_한_번_재통지하고_옛_기회의_재통지는_세지_않는다() {
    UUID request = dueRequest();
    UUID oldLink = inviteLink("REINVITED", now.minus(Duration.ofDays(5)));
    UUID oldInvite = smsNotice(request, landlord, "INVITE", "DELIVERED");
    UUID oldRenotify = smsNotice(request, landlord, "RENOTIFY", "DELIVERED");
    UUID newLink = inviteLink("CONNECTED", now.minus(Duration.ofDays(3)));
    UUID newInvite = smsNotice(request, landlord, "INVITE", "DELIVERED");
    jdbc.update(
        "UPDATE notice SET link_id = ?, created_at = ? WHERE id IN (?, ?)",
        oldLink,
        Timestamp.from(now.minus(Duration.ofDays(4))),
        oldInvite,
        oldRenotify);
    jdbc.update(
        "UPDATE notice SET link_id = ?, created_at = ? WHERE id = ?",
        newLink,
        Timestamp.from(now.minus(Duration.ofHours(50))),
        newInvite);

    worker.runOnce(50);
    worker.runOnce(50);

    assertThat(renotices(request))
        .extracting(n -> n.get("channel") + ":" + n.get("link_id"))
        .containsExactlyInAnyOrder("SMS:" + oldLink, "IN_APP:null", "SMS:null");
    assertThat(renotifyActions())
        .singleElement()
        .satisfies(
            a -> assertThat(a).containsEntry("idempotency_key", RenotifyKey.of(request, newLink)));
  }

  @Test
  void 운영_disabled에서는_재통지_문자가_보내지지_않아_알림을_읽기_전에는_미확인_기한이_없다() {
    UUID request = dueRequest();
    smsNotice(request, landlord, "REQUEST", "DELIVERED");

    worker.runOnce(50);
    UUID sms = renotice(request, "SMS");
    disabledOutboxWorker().runOnce();

    // disabled는 줄만 끝내고 통지는 발송 요청 그대로다(전달도 실패도 아님)
    assertThat(status(sms)).isEqualTo("REQUESTED");
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM outbox WHERE dedupe_key = ?", String.class, "sms:" + sms))
        .isEqualTo("FAILED");
    assertThat(unconfirmedDue(request)).isNull();

    read(renotifyNotification(request));
    assertThat(unconfirmedDue(request)).isNotNull();
  }

  @Test
  void 첫_통지_때_문자를_켰다가_재통지_전에_끄면_재통지는_알림만이고_만든_시각이_닿은_시각이다() {
    UUID request = dueRequest();
    smsNotice(request, landlord, "REQUEST", "DELIVERED");
    smsEnabled(false);

    Instant before = Instant.now().truncatedTo(ChronoUnit.MICROS);
    worker.runOnce(50);

    assertThat(renotices(request))
        .singleElement()
        .satisfies(n -> assertThat(n).containsEntry("channel", "IN_APP"));
    Instant created = ((Timestamp) renotices(request).getFirst().get("created_at")).toInstant();
    assertThat(created).isAfterOrEqualTo(before);
    assertThat(unconfirmedDue(request)).isEqualTo(created.plus(UNCONFIRMED));
    // 이미 닿았던 첫 문자 통지는 그대로다(설정을 끈 시각을 새 전달로 만들지 않음)
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM notice WHERE response_request_id = ? AND kind = 'REQUEST'"
                    + " AND status = 'DELIVERED'",
                Integer.class,
                request))
        .isEqualTo(1);
  }

  @Test
  void 첫_응답_필요_알림을_재통지_뒤에_읽어도_재통지의_증거가_아니다() {
    UUID request = dueRequest();
    UUID first = inAppNotice(request, landlord, "REQUEST", "REQUESTED");
    UUID firstNotification = responseNotification(request, first);

    worker.runOnce(50);
    read(firstNotification);

    assertThat(status(first)).isEqualTo("VIEWED");
    assertThat(unconfirmedDue(request)).isNull();

    read(renotifyNotification(request));
    assertThat(unconfirmedDue(request)).isNotNull();
  }

  @Test
  void 답했거나_닫힌_요청의_재통지_알림을_읽으면_읽음만_남는다() {
    UUID request = dueRequest();
    inAppNotice(request, landlord, "REQUEST", "VIEWED");
    worker.runOnce(50);
    UUID renotify = renotifyNotification(request);
    jdbc.update("UPDATE response_request SET status = 'ANSWERED' WHERE id = ?", request);

    read(renotify);

    assertThat(
            jdbc.queryForObject(
                "SELECT read_at IS NOT NULL FROM in_app_notification WHERE id = ?",
                Boolean.class,
                renotify))
        .isTrue();
    assertThat(unconfirmedDue(request)).isNull();
    assertThat(status(renotice(request, "IN_APP"))).isEqualTo("REQUESTED");
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM response_request WHERE id = ?", String.class, request))
        .isEqualTo("ANSWERED");
  }

  @Test
  void 문자_줄을_넣지_못하면_알림도_통지도_행동도_남지_않는다() {
    FAILING_OUTBOX_ROOMS.add(room);
    UUID request = dueRequest();
    inAppNotice(request, landlord, "REQUEST", "VIEWED");

    worker.runOnce(50);

    assertThat(renotices(request)).isEmpty();
    assertThat(notifications(request)).isEmpty();
    assertThat(renotifyActions()).isEmpty();
    assertThat(unconfirmedDue(request)).isNull();

    // 실패가 풀리면 같은 기회에서 다시 한 번 간다
    FAILING_OUTBOX_ROOMS.remove(room);
    worker.runOnce(50);
    assertThat(renotifyActions()).hasSize(1);
  }

  // ---- 돕는 것 ----

  private UUID inviteLink(String invalidatedReason, Instant createdAt) {
    UUID link = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO link (id, room_record_id, kind, party_id, token_hash, issued_by_member_id,
          invalidated_at, invalidated_reason, created_at, version)
        VALUES (?, ?, 'INVITE', ?, ?, ?, CURRENT_TIMESTAMP, ?, ?, 0)
        """,
        link,
        room,
        landlord,
        "hash-" + link,
        member(true),
        invalidatedReason,
        Timestamp.from(createdAt));
    return link;
  }

  /** 첫 통지의 응답 필요 알림(#492가 만드는 모양: 통지 한 줄을 가리킴). */
  private UUID responseNotification(UUID request, UUID noticeId) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO in_app_notification (id, member_id, room_record_id, kind, response_request_id,
          notice_id, created_at, expires_at, version)
        VALUES (?, ?, ?, 'RESPONSE', ?, ?, ?, ?, 0)
        """,
        id,
        landlordMember,
        room,
        request,
        noticeId,
        Timestamp.from(now.minus(Duration.ofHours(50))),
        Timestamp.from(now.plus(Duration.ofDays(20))));
    return id;
  }

  // #100: 같은 번호로 다른 사람이 가입해 번호가 풀린 회원(Member.releasePhone). 이 테스트의 회원은 번호가 없어 실제 번호 조회가
  // UnverifiedMember로 판정한다(문자 설정은 켬)

  @Test
  void 번호가_풀린_회원에게_갈_요청_문자는_취소하고_응답_필요_알림을_만든_시각부터_기다린다() {
    UUID request = waitingRequest();
    Instant shown = now.minus(Duration.ofMinutes(3));
    UUID alert = inAppNoticeAt(request, landlord, "REQUEST", shown);
    UUID sms = enqueue(request, NoticeKind.REQUEST);

    drain(sms);

    assertThat(status(sms)).isEqualTo("CANCELLED");
    assertThat(outboxStatus(sms)).isEqualTo("CANCELLED");
    // 문자를 끈 회원과 같은 시작점(03 1-1): 알림을 만든 시각. 알림은 읽은 것이 아니라 열람으로 바꾸지 않는다
    assertThat(time(request, "first_notified_at")).isEqualTo(shown);
    assertThat(time(request, "renotify_due_at")).isEqualTo(shown.plus(Duration.ofHours(48)));
    assertThat(status(alert)).isEqualTo("REQUESTED");
  }

  @Test
  void 번호가_풀린_회원에게_갈_재통지_문자는_취소하고_재통지_알림을_만든_시각을_닿은_시각으로_본다() {
    UUID request = dueRequest();
    smsNotice(request, landlord, "REQUEST", "DELIVERED");
    worker.runOnce(50);
    UUID sms = renotice(request, "SMS");
    Instant created =
        ((Timestamp)
                renotices(request).stream()
                    .filter(n -> "IN_APP".equals(n.get("channel")))
                    .findFirst()
                    .orElseThrow()
                    .get("created_at"))
            .toInstant();
    assertThat(unconfirmedDue(request)).isNull();

    drain(sms);

    assertThat(status(sms)).isEqualTo("CANCELLED");
    assertThat(unconfirmedDue(request)).isEqualTo(created.plus(UNCONFIRMED));
  }

  @Test
  void 번호가_풀린_회원이라도_요청이_이미_닫혔으면_취소만_하고_기다림을_시작하지_않는다() {
    UUID request = waitingRequest();
    inAppNoticeAt(request, landlord, "REQUEST", now.minus(Duration.ofMinutes(3)));
    UUID sms = enqueue(request, NoticeKind.REQUEST);
    jdbc.update(
        "UPDATE response_request SET status = 'CLOSED', closed_reason = 'SHARING_STOPPED',"
            + " closed_at = ? WHERE id = ?",
        Timestamp.from(now),
        request);

    drain(sms);

    assertThat(status(sms)).isEqualTo("CANCELLED");
    assertThat(time(request, "first_notified_at")).isNull();
  }

  @Test
  void 짝은_문자를_만든_때까지의_알림이고_뒤에_만든_알림의_시각을_끌어오지_않는다() {
    UUID request = waitingRequest();
    Instant shown = now.minus(Duration.ofMinutes(3));
    inAppNoticeAt(request, landlord, "REQUEST", shown);
    UUID sms = enqueue(request, NoticeKind.REQUEST);
    inAppNoticeAt(request, landlord, "REQUEST", Instant.now().plus(Duration.ofMinutes(5)));

    drain(sms);

    assertThat(time(request, "first_notified_at")).isEqualTo(shown);
  }

  @Test
  void 응답_필요_알림이_없는_요청_문자는_취소만_하고_시각을_꾸며내지_않는다() {
    UUID request = waitingRequest();
    UUID sms = enqueue(request, NoticeKind.REQUEST);

    drain(sms);

    assertThat(status(sms)).isEqualTo("CANCELLED");
    assertThat(time(request, "first_notified_at")).isNull();
  }

  private UUID enqueue(UUID request, NoticeKind kind) {
    return new TransactionTemplate(transactionManager)
        .execute(status ->
            noticeOutbox.enqueueSms(new SmsNoticeCommand(room, landlord, kind, request, null)));
  }

  /** 다른 테스트가 남긴 줄이 있어도 이 통지의 줄이 처리될 때까지 돌린다. */
  private void drain(UUID notice) {
    for (int i = 0; i < 20 && "PENDING".equals(outboxStatus(notice)); i++) {
      outboxWorker.runOnce();
    }
  }

  private String outboxStatus(UUID notice) {
    return jdbc.queryForObject(
        "SELECT status FROM outbox WHERE dedupe_key = ?", String.class, "sms:" + notice);
  }

  private Instant time(UUID request, String column) {
    Timestamp at =
        jdbc.queryForObject(
            "SELECT " + column + " FROM response_request WHERE id = ?", Timestamp.class, request);
    return at == null ? null : at.toInstant();
  }

  /** 아직 첫 통지가 닿지 않은 기다리는 요청. */
  private UUID waitingRequest() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO response_request (id, room_record_id, kind, requested_by_side, status,
          created_at, version)
        VALUES (?, ?, 'CORRECTION_CONFIRM', 'TENANT', 'WAITING', ?, 0)
        """,
        id,
        room,
        Timestamp.from(now.minus(Duration.ofMinutes(3))));
    return id;
  }

  private UUID inAppNoticeAt(UUID request, UUID party, String kind, Instant at) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO notice (id, room_record_id, response_request_id, recipient_party_id, kind,
          channel, status, created_at, version)
        SELECT ?, r.room_record_id, r.id, ?, ?, 'IN_APP', 'REQUESTED', ?, 0
        FROM response_request r WHERE r.id = ?
        """,
        id,
        party,
        kind,
        Timestamp.from(at),
        request);
    return id;
  }

  /** 운영과 같은 {@code app.sms.mode=disabled} 아웃박스 작업자. 다른 줄은 건드리지 않게 이 테스트 줄만 꺼낼 때 쓴다. */
  private OutboxWorker disabledOutboxWorker() {
    return new OutboxWorker(
        outboxRepository,
        notices,
        inviteLinks,
        linkAddresses,
        recipients,
        smsOptOuts,
        gateway,
        java.time.Clock.systemUTC(),
        transactionManager,
        50,
        List.of(Duration.ofMinutes(1)),
        Duration.ofDays(3),
        deliveryPollSchedule,
        sendGate,
        "disabled");
  }

  private void read(UUID notificationId) {
    inbox.read(landlordMember, notificationId);
  }

  private void reach(UUID noticeId, Instant at) {
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(status -> {
          waitStart.lockRoomOf(noticeId);
          Notice notice = notices.findForUpdate(noticeId).orElseThrow();
          notice.markSent(
              "fake-" + noticeId,
              at.minusSeconds(2),
              at.minusSeconds(1),
              at.plus(Duration.ofDays(3)));
          notice.markDelivered(at);
          waitStart.reached(notice, at);
        });
  }

  private UUID room() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO room_record (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, ?, '연결 재통지 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        id,
        REGION);
    return id;
  }

  private UUID member(boolean smsEnabled) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO member (id, status, sms_enabled, created_at, version)"
            + " VALUES (?, 'ACTIVE', ?, CURRENT_TIMESTAMP, 0)",
        id,
        smsEnabled);
    return id;
  }

  private void smsEnabled(boolean on) {
    jdbc.update("UPDATE member SET sms_enabled = ? WHERE id = ?", on, landlordMember);
  }

  private UUID seat(UUID roomId, String side, UUID memberId) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO party (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, 'CONNECTED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        id,
        roomId,
        side,
        memberId);
    return id;
  }

  /** 첫 통지가 49시간 전에 닿아 기다림이 시작됐고 재통지 기한이 지난 요청(입주일 고친 내용 확인처럼 호실 기록 요청). */
  private UUID dueRequest() {
    UUID id = UUID.randomUUID();
    Instant due = now.minusSeconds(60);
    jdbc.update(
        """
        INSERT INTO response_request (id, room_record_id, kind, requested_by_side, status,
          first_notified_at, renotify_due_at, created_at, version)
        VALUES (?, ?, 'CORRECTION_CONFIRM', 'TENANT', 'WAITING', ?, ?, ?, 0)
        """,
        id,
        room,
        Timestamp.from(due.minus(Duration.ofHours(48))),
        Timestamp.from(due),
        Timestamp.from(now.minus(Duration.ofDays(3))));
    return id;
  }

  private UUID inAppNotice(UUID request, UUID party, String kind, String status) {
    UUID id = UUID.randomUUID();
    Instant at = now.minus(Duration.ofHours(50));
    jdbc.update(
        """
        INSERT INTO notice (id, room_record_id, response_request_id, recipient_party_id, kind,
          channel, status, viewed_at, created_at, version)
        SELECT ?, r.room_record_id, r.id, ?, ?, 'IN_APP', ?, ?, ?, 0
        FROM response_request r WHERE r.id = ?
        """,
        id,
        party,
        kind,
        status,
        status.equals("VIEWED") ? Timestamp.from(at.plusSeconds(60)) : null,
        Timestamp.from(at),
        request);
    return id;
  }

  private UUID smsNotice(UUID request, UUID party, String kind, String status) {
    UUID id = UUID.randomUUID();
    Instant sentAt = now.minus(Duration.ofHours(50));
    jdbc.update(
        """
        INSERT INTO notice (id, room_record_id, response_request_id, recipient_party_id,
          kind, channel, status, sent_at, delivered_at, provider_message_id,
          batch_lead_id, delivery_check_due_at, created_at, version)
        SELECT ?, r.room_record_id, r.id, ?, ?, 'SMS', ?, ?, ?, ?, ?, ?, ?, 0
        FROM response_request r WHERE r.id = ?
        """,
        id,
        party,
        kind,
        status,
        Timestamp.from(sentAt),
        Timestamp.from(sentAt.plusSeconds(60)),
        "fake-" + id,
        id,
        Timestamp.from(sentAt.plus(Duration.ofDays(3))),
        Timestamp.from(sentAt.minusSeconds(1)),
        request);
    return id;
  }

  private List<Map<String, Object>> renotices(UUID request) {
    return jdbc.queryForList(
        "SELECT id, status, channel, recipient_party_id, link_id, delivered_at, created_at"
            + " FROM notice WHERE response_request_id = ? AND kind = 'RENOTIFY'",
        request);
  }

  private UUID renotice(UUID request, String channel) {
    return jdbc.queryForObject(
        "SELECT id FROM notice WHERE response_request_id = ? AND kind = 'RENOTIFY' AND channel = ?",
        UUID.class,
        request,
        channel);
  }

  private String status(UUID noticeId) {
    return jdbc.queryForObject("SELECT status FROM notice WHERE id = ?", String.class, noticeId);
  }

  private List<Map<String, Object>> notifications(UUID request) {
    return jdbc.queryForList(
        "SELECT id, kind, notice_id, member_id FROM in_app_notification"
            + " WHERE response_request_id = ?",
        request);
  }

  private UUID renotifyNotification(UUID request) {
    return (UUID) notifications(request).getFirst().get("id");
  }

  private int outboxRows(UUID noticeId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM outbox WHERE dedupe_key = ?", Integer.class, "sms:" + noticeId);
  }

  private List<Map<String, Object>> renotifyActions() {
    return jdbc.queryForList(
        "SELECT idempotency_key FROM record.action WHERE room_record_id = ? AND type = 'RENOTIFY'",
        room);
  }

  private Instant unconfirmedDue(UUID request) {
    Timestamp due =
        jdbc.queryForObject(
            "SELECT unconfirmed_due_at FROM response_request WHERE id = ?",
            Timestamp.class,
            request);
    return due == null ? null : due.toInstant();
  }
}
