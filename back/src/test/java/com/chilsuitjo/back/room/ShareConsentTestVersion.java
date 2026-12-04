package com.chilsuitjo.back.room;

/**
 * 시험에서 쓰는 기록 공유 동의 문구 판(06 0-1 {@code terms.version.share-consent}). 지금 판으로 초대·연결하는 시험은 이 값을 쓰고, 판이
 * 바뀌면 여기와 설정만 고친다. 둘이 같은지는 {@code ShareConsentTestVersionTest}가 본다.
 */
public final class ShareConsentTestVersion {

  /** 지금 판. */
  public static final String CURRENT = "2026-12-03";

  /** 바로 앞 판. 이 판으로 남은 동의 기록은 그대로 두고, 이 판으로 새로 보내면 {@code VERSION_CONFLICT}다. */
  public static final String PREVIOUS = "v1";

  private ShareConsentTestVersion() {}
}
