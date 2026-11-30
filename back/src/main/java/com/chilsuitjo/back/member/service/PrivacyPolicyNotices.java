package com.chilsuitjo.back.member.service;

import com.chilsuitjo.back.member.repository.MemberRepository;
import com.chilsuitjo.back.member.rule.SignupAcknowledgements;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.service.InAppNotifier;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 처리방침이 바뀌면 알리기만 한다(06 CONS-4c, 03 6-2). 처리방침은 확인 대상이 아니라 {@link TermsVersions}·약관 게이트와 상관없고 행동을 막지
 * 않는다. 지금 판은 {@code terms.version.privacy-policy}, 회원에게 알린 판은 {@code
 * member.privacy_policy_notified_version}이다(알림 행은 30일 뒤 지워져 기록으로 쓰지 않음).
 *
 * <p>로그인·재발급이 커밋된 <b>뒤</b> {@link #notifyIfChanged}를 부른다(decisions 2026-11-29, #332). 새 트랜잭션에서 알린
 * 판을 조건부로 바꾸고, 바뀌었을 때만 같은 트랜잭션에 알림을 남긴다. 둘은 함께 커밋되거나 함께 되돌아가서 "알렸다고 적었는데 알림이 없는" 일은 없다(#370 A-5의
 * 목적). 다만 실패해도 인증은 성공시킨다: 원인 행동이 서비스 안에 없는 계정 알림이라서이고, 다음 로그인·재발급 때 다시 시도한다. 이 예외는 이 알림에만 쓴다.
 */
@Service
public class PrivacyPolicyNotices {

  private static final Logger log = LoggerFactory.getLogger(PrivacyPolicyNotices.class);

  private final MemberRepository members;
  private final InAppNotifier inApp;
  private final TransactionTemplate transaction;
  private final String current;

  public PrivacyPolicyNotices(
      MemberRepository members,
      InAppNotifier inApp,
      PlatformTransactionManager transactionManager,
      @Value("${terms.version.privacy-policy}") String current) {
    Objects.requireNonNull(current, "terms.version.privacy-policy");
    if (current.isBlank() || current.length() > SignupAcknowledgements.TEXT_VERSION_MAX) {
      throw new IllegalStateException("terms.version.privacy-policy는 비지 않고 20자 이하여야 한다");
    }
    this.members = members;
    this.inApp = inApp;
    this.transaction = new TransactionTemplate(transactionManager);
    this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.current = current;
  }

  /** 이 회원에게 지금 처리방침 판을 아직 알리지 않았으면 서비스 안 알림을 남긴다. 예외를 던지지 않는다(실패는 경고 로그만, 판 기록도 되돌아가 다음에 다시 시도). */
  public void notifyIfChanged(UUID memberId) {
    Objects.requireNonNull(memberId, "memberId");
    try {
      transaction.executeWithoutResult(status -> {
        if (members.markPrivacyPolicyNotified(memberId, current) == 1) {
          inApp.notify(InfoCommand.account(memberId, InAppTopic.PRIVACY_POLICY_CHANGED));
        }
      });
    } catch (RuntimeException e) {
      // 이 트랜잭션은 회원 ID·판 글자만 다뤄 예외에 개인정보가 없다. 원인을 찾을 수 있게 예외를 함께 남긴다
      log.warn("처리방침 변경 알림을 남기지 못함(다음 로그인·재발급 때 다시): 회원 {}", memberId, e);
    }
  }

  /** 가입한 회원은 가입 화면에서 지금 처리방침을 봤으므로 지금 판을 알린 것으로 적는다. 가입 트랜잭션 안에서 부른다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void recordSeenAtSignup(UUID memberId) {
    members.recordPrivacyPolicySeenAtSignup(Objects.requireNonNull(memberId, "memberId"), current);
  }
}
