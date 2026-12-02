package com.chilsuitjo.back;

import com.chilsuitjo.back.action.service.ActionChainVerifyCommand;
import com.chilsuitjo.back.auth.service.PhoneHmacPrintCommand;
import com.chilsuitjo.back.notification.service.AuditWriteConfirmCommand;
import com.chilsuitjo.back.notification.service.SmsHoldCommand;
import com.chilsuitjo.back.notification.service.SmsLookupCheckCommand;
import com.chilsuitjo.back.photo.service.PhotoThirdPartyCommand;
import com.chilsuitjo.back.repair.repository.RepairContentDigestSource;
import com.chilsuitjo.back.room.service.WithdrawalPurgeCommand;
import java.util.List;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class BackApplication {

  public static void main(String[] args) {
    // 일회성 명령(#652·#639·#686 조회 진단·#749 체인 검증·#775 탈퇴 삭제)은 Spring을 띄우기 전에 고른다. 모두 인자가 명령 하나가 아니면 종료
    // 2라, 섞어 주면
    // 어느 쪽으로 가도 거절된다
    if (PhoneHmacPrintCommand.isRequested(args)) {
      System.exit(PhoneHmacPrintCommand.execute(args));
      return;
    }
    if (AuditWriteConfirmCommand.isRequested(args)) {
      System.exit(AuditWriteConfirmCommand.execute(args));
      return;
    }
    if (SmsHoldCommand.isRequested(args)) {
      System.exit(SmsHoldCommand.execute(args));
      return;
    }
    if (SmsLookupCheckCommand.isRequested(args)) {
      System.exit(SmsLookupCheckCommand.execute(args));
      return;
    }
    if (ActionChainVerifyCommand.isRequested(args)) {
      // 내용 지문 포트는 판의 주인이 구현한다(action은 도메인을 모름). 지금은 수리 내용만, 나머지 판은 확인 안 함으로 센다
      System.exit(ActionChainVerifyCommand.execute(args, List.of(RepairContentDigestSource::new)));
      return;
    }
    if (WithdrawalPurgeCommand.isRequested(args)) {
      // 탈퇴 삭제 작업(#775). Purge 역할 접속으로만 돈다. 운영 타이머는 7번(D)이 연결한다
      System.exit(WithdrawalPurgeCommand.execute(args));
      return;
    }
    // 사진 속 다른 사람의 요청(#691)은 이 명령의 인자만 받는다. 다른 명령 인자와 섞이면 앞의 명령들이 먼저 종료 2로 거절한다
    if (PhotoThirdPartyCommand.isRequested(args)) {
      System.exit(PhotoThirdPartyCommand.execute(args, BackApplication.class));
      return;
    }
    if (MigrationMode.isRequested(args)) {
      int exitCode = MigrationMode.execute(args);
      if (exitCode != 0) {
        System.exit(exitCode);
      }
      return;
    }
    SpringApplication.run(BackApplication.class, args);
  }
}
