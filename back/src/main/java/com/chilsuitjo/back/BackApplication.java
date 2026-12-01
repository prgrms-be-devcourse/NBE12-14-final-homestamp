package com.chilsuitjo.back;

import com.chilsuitjo.back.auth.service.PhoneHmacPrintCommand;
import com.chilsuitjo.back.notification.service.SmsHoldCommand;
import com.chilsuitjo.back.notification.service.SmsLookupCheckCommand;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class BackApplication {

  public static void main(String[] args) {
    // 일회성 명령(#652·#639·#686 조회 진단)은 Spring을 띄우기 전에 고른다. 셋 다 인자가 명령 하나가 아니면 종료 2라, 섞어 주면 어느 쪽으로 가도
    // 거절된다
    if (PhoneHmacPrintCommand.isRequested(args)) {
      System.exit(PhoneHmacPrintCommand.execute(args));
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
