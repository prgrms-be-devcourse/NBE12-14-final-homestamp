# ADR-21 API 계약과 오류 응답

- 상태: 채택
- 결정 시기: 2026-11-12 ~ 2026-11-18
- 묶은 결정: `decisions.md` 4줄 (아래 "관련 결정 전체")
- 정리: 2026-12-04, 결정이 난 뒤 `decisions.md`·규칙 문서·측정 기록을 모아 회고로 적음

## 맥락

화면은 오류 문장이 아니라 `code`를 보고 다음 동작을 정해야 한다. Spring 기본 오류 응답에는 `code`가 없었다.

## 고려한 선택지

| 선택지 | 판단 |
|---|---|
| HTTP 상태만으로 화면이 판단한다† | 같은 409라도 뜻이 여러 가지다 |
| 모든 오류를 Problem Details + `code`(06 4-10 목록)로 준다 | **채택** |

† 당시 `decisions.md`에 비교 기록이 없어 이번 정리에서 적은 대안이다. 표시가 없는 대안은 결정 줄의 이유 칸에 근거가 있다.

## 결정

예상 못 한 예외는 500 `INTERNAL_ERROR`, Spring이 직접 처리하는 예외도 상태에 맞는 `code`를 준다. 오류 코드는 06 4-10 목록에만 있는 것을 쓰고, 거절 순서도 06이 정한다. Swagger는 운영에서 끄고 local·test에서만 켠다.

## 이유

깨진 JSON·없는 주소 응답에 `code`가 없어 화면이 처리할 수 없었다. 운영에서 내부 API 구조를 드러내지 않으려고.

## 대가와 한계

새 오류마다 06 목록을 먼저 고쳐야 한다.

## 근거

`06-요구사항-명세.md` 4-10, PR #960(Swagger 정리)

## 관련 결정 전체

주제로 묶은 것이라 한 줄이 다른 ADR과도 관련될 수 있다. 원문은 줄 번호를 누르면 `decisions.md`에서 볼 수 있다.

| 날짜 | 결정 (앞부분) | 줄 |
|---|---|---|
| 2026-11-12 | 오류 코드에 SETTLED, SOURCE_IS_REPAIR를 더함 | [60](../decisions.md?plain=1#L60) |
| 2026-11-13 | 예상 못 한 예외는 500 INTERNAL_ERROR("문제가 생겨 처리하지 못했어요. 잠시 뒤에 다시 해 주세요")로 응답하고 오류 코드 목록(06 4-10)에 넣는다 | [68](../decisions.md?plain=1#L68) |
| 2026-11-13 | Spring이 직접 처리하는 예외도 HTTP 상태로 code를 정한다(400 VALIDATION_FAILED, 404 NOT_FOUND, 그 밖 4xx는 새 코드 UNSUPPORTED_REQUES… | [69](../decisions.md?plain=1#L69) |
| 2026-11-18 | springdoc-openapi(Swagger UI)는 기본으로 끄고 local·test 프로필에서만 켠다(application.yml 프로필 문서). 로컬 실행은 bootRun에만 local 프… | [183](../decisions.md?plain=1#L183) |
