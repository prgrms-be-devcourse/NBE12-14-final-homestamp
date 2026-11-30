# Postman 컬렉션 (로컬 API 시험)

`homestamp-local.postman_collection.json`은 로컬(`local` 프로필)에서 API를 손으로 시험하는 컬렉션이다. 서버는 `cd back && ./gradlew bootRun`으로 띄운다(`docs/setup.md` 7장).

## 처음 한 번

1. Postman → **Import** → 이 파일
2. 회원 한 명을 DB에 둔다. 가입 API는 휴대폰 인증이 필요해서 로컬에서는 행을 바로 넣는 게 빠르다
   ```sql
   INSERT INTO state.member (id, status, created_at, version)
   VALUES ('0190b6c6-0000-7000-8000-000000000001', 'ACTIVE', now(), 0);
   ```
3. 개발용 토큰을 만든다(24시간, `docs/setup.md` 7장 "개발용 토큰")
   ```
   cd back
   ./gradlew -q localAccessToken --args=0190b6c6-0000-7000-8000-000000000001
   ```
4. 컬렉션 **Variables**에서 `bearer_token_15h5`의 **Current value**에 그 토큰(`eyJ...`, `Bearer` 없이)을 넣고 저장한다

가입한 회원으로 하려면 2~4 대신 아래 "가입·로그인"을 따른다. **로그인**을 보내면 `bearer_token_15h5`가 그 회원의 토큰(15분)으로 바뀐다.

### 상대 측으로 시험할 때 (하자 응답 등)

하자 응답처럼 등록한 쪽의 **상대**가 부르는 API는 두 번째 회원이 필요하다. 초대·연결 API가 아직 없어서 DB에서 바로 연결한다.

1. 두 번째 회원을 넣는다
   ```sql
   INSERT INTO state.member (id, status, created_at, version)
   VALUES ('0190b6c6-0000-7000-8000-000000000002', 'ACTIVE', now(), 0);
   ```
2. **호실 만들기**를 보낸 뒤, 비어 있는 상대 자리(만든 사람의 반대 측)에 그 회원을 연결한다
   ```sql
   UPDATE state.party
   SET member_id = '0190b6c6-0000-7000-8000-000000000002', status = 'CONNECTED', connected_at = now()
   WHERE room_record_id = '<roomId>' AND member_id IS NULL;
   ```
3. `./gradlew -q localAccessToken --args=0190b6c6-0000-7000-8000-000000000002`로 토큰을 만들어 `counterpart_token`의 Current value에 넣는다

순서 예: 하자 등록(나) → 하자 응답 `NEED_MORE`(상대) → 보충하고 다시 확인 요청(나). 사이사이 **수리 건 상세**를 보내면 지금 누를 수 있는 버튼(`availableActions`)이 바뀌는 것을 볼 수 있다(상대 측으로 보려면 인증을 `counterpart_token`으로 바꾼다). 같은 수리 건에 보충은 7일에 한 번이라, 다시 시험하려면 하자를 새로 등록한다.

수리 진행 순서 예: 하자 등록(나) → 수리 시작(누구든) → 종료 요청(나) → 종료 확인 또는 아직 안 됐어요(상대). 종료 확인 본문의 `alsoAckDefect`는 하자가 아직 확인 기다림일 때 하자 맞아요까지 함께 남긴다(`seenVersionNo`는 상세의 `content.no`).

기본 설정(`photo.service=fake`)에서 하자 등록·보충의 `uploadTickets`는 임시 문자열을 받는다. 본문의 `{{$guid}}`가 보낼 때마다 새 값을 만든다. 실제 사진을 붙이려면 아래 "사진" 절을 따른다. 하자 등록은 사진이 한 장 이상 있어야 한다(없으면 `PHOTO_REQUIRED`).

## 가입·로그인 (01 auth · member)

순서대로 보낸다: **인증 문자 보내기** → (`verificationCode` 넣기) → **인증번호 확인** → **가입** → **로그인** → **토큰 재발급** / **로그아웃**

요청끼리 값은 변수로 넘어간다. 직접 넣는 것은 `verificationCode` 하나다.

| 요청 | 쓰는 변수 | 채우는 변수 |
|---|---|---|
| 인증 문자 보내기 | `signupPhone` | 보내기 전 `signupPhone`·`signupEmail`을 새로 만들고 `verificationCode`·`verificationTicket`을 비움, 201이면 `phoneVerificationId` |
| 인증번호 확인 | `phoneVerificationId`(주소), `verificationCode`(본문) | 200이면 `verificationTicket` |
| 가입 | `signupEmail`, `verificationTicket` | - |
| 로그인 | `signupEmail`(비밀번호는 `homestamp123`) | 200이면 `bearer_token_15h5`, `refreshToken` |

### 인증번호 알아내기

로컬은 문자를 보내지 않는다(가짜 발송기). 발급한 번호는 서버 메모리에만 있고 DB에는 해시(`code_hash`)만 남는다. 아래 둘 중 하나로 번호를 정하고, 컬렉션 **Variables**의 `verificationCode` Current value에 넣은 뒤 **인증번호 확인**을 보낸다. `<phoneVerificationId>`는 Variables에 들어 있는 값이다. 번호는 5분 안에 써야 한다(지나면 `CODE_EXPIRED`, 다시 보낸다).

- **A. 발급한 번호 찾기**: 해시를 읽어 local 고정 키(`application.yml`의 `app.keys.verify-code`)로 6자리를 모두 맞춰 본다. 저장소 루트의 Git Bash에서 (DB는 읽기만 한다)
  ```bash
  ID=<phoneVerificationId>
  HASH=$(cd back && docker compose exec -T postgres psql -U homestamp -d homestamp -tAc "SELECT code_hash FROM state.phone_verification WHERE id = '$ID'")
  node -e "const c=require('crypto');const[id,h]=process.argv.slice(1);for(let i=0;i<1e6;i++){const s=String(i).padStart(6,'0');if(c.createHmac('sha256','local-test-only-verify-code-key').update(id+':'+s).digest('hex')===h){console.log(s);break}}" "$ID" "$HASH"
  ```
  나온 6자리가 발급한 번호다. 아무것도 안 나오면 `ID`가 틀렸거나 그 행이 없다
- **B. 번호를 `123456`으로 바꾸기**: DB의 해시를 바꾼다. 그 뒤 `verificationCode`에 `123456`을 넣는다
  ```sql
  CREATE EXTENSION IF NOT EXISTS pgcrypto;  -- 처음 한 번
  UPDATE state.phone_verification
     SET code_hash = encode(hmac(id::text || ':123456', 'local-test-only-verify-code-key', 'sha256'), 'hex')
   WHERE id = '<phoneVerificationId>';
  ```

### 겹치지 않는 이메일·번호

- **인증 문자 보내기**가 보낼 때마다 `signupPhone`(`010-xxxx-xxxx`)과 `signupEmail`(`seoyun+<시각>@example.com`)을 새로 만든다. 가입·로그인은 그 `signupEmail`을 쓴다. 그래서 가입할 때마다 문자 보내기부터 다시 하면 `EMAIL_TAKEN`·`RATE_LIMITED`에 걸리지 않는다
- 같은 번호로는 60초 안에 다시 받을 수 없고(`RATE_LIMITED`) 하루 5번까지다(`DAILY_LIMIT`). 이 오류를 일부러 시험할 때는 본문의 `{{signupPhone}}`을 고정 번호로 바꿔 두 번 보낸다
- 이미 가입한 회원으로 로그인만 할 때는 **로그인** 본문의 `{{signupEmail}}`을 그 이메일로 바꾼다
- 인증 표(`verificationTicket`)는 15분, 가입에 한 번만 쓴다. 같은 표로 다시 가입하면 `CODE_EXPIRED`다
- 리프레시 쿠키는 `Secure`라서 `http://localhost`에서는 Postman이 다시 보내지 않을 수 있다. 그래서 **로그인**·**토큰 재발급**이 쿠키 값을 `refreshToken`에 저장하고, **토큰 재발급**은 `Cookie` 머리로 직접 보낸다. `Origin: http://localhost:5173`(local `app.origin`)도 머리에 있다. 빠지면 `LOGIN_REQUIRED`다
- **로그아웃**은 `refreshToken`을 비운다. 그 뒤 재발급은 `LOGIN_REQUIRED`다(지운 쿠키를 다시 보내면 `REFRESH_REUSED`)
- 공개 API(인증·가입·로그인·재발급·비밀번호 재설정)는 요청의 Authorization을 **No Auth**로 둔다
- **내 정보**는 `bearer_token_15h5`의 회원을 돌려준다. 개발용 토큰 회원(DB에 바로 넣은 행)은 `email`·`displayName`·`phone`이 `null`이고, 가입한 회원으로 로그인한 뒤 보내면 값이 찬다. 토큰은 맞아도 그 회원 행이 DB에 없으면 401 `LOGIN_REQUIRED`다(위 "처음 한 번" 2번)
- **내 정보 수정**은 보낸 칸(`displayName`·`smsEnabled`)만 바꾸고 바뀐 내 정보를 돌려준다. 문자 설정만 바꿀 때는 `{"smsEnabled": false}`만 보낸다. 개발용 토큰 회원도 이름을 넣으면 그 뒤 **내 정보**에 보인다
- **비밀번호 변경**은 가입한 회원으로 **로그인**한 뒤 보낸다(개발용 토큰 회원은 비밀번호가 없어 `PASSWORD_MISMATCH`). 204면 다른 기기(다른 로그인)의 리프레시 토큰이 폐기되고, 지금 `refreshToken`은 그대로 쓴다. 다시 보내려면 본문의 두 비밀번호를 바꿔 넣는다. 예시 "400 현재 비밀번호가 틀림"은 성공 예시와 본문이 같아서, 성공(204) 뒤에 보내야 현재 비밀번호가 틀려 400이 된다(처음에 이것만 보내면 204)
- **비밀번호 재설정**은 **인증 문자 보내기** 본문의 `purpose`를 `RESET`으로 바꿔 보내고 **인증번호 확인**으로 `verificationTicket`을 받은 뒤 보낸다(로그인 없음). 204면 그 회원의 모든 리프레시 토큰이 폐기된다. 같은 표로 다시 보내면 `CODE_EXPIRED`다

## 호실·부위 (02 room)

순서대로 보내면 다음 요청이 쓸 ID가 변수로 넘어간다: **법정동 찾기** 또는 **법정동 단계 선택** → **호실 만들기** → **내 호실 목록** · **호실 상세** → **부위 목록** → **부위 추가** → **부위 숨기기** → **부위 다시 보이기** → **설비·가전 켜고 끄기**

| 요청 | 쓰는 변수 | 채우는 변수 |
|---|---|---|
| 법정동 찾기 | 주소의 `q`(동 이름 앞부분) | 200이면 `regionCode`(첫 줄) |
| 법정동 단계 선택 | `regionParent`(주소의 `parent`, 처음엔 꺼 둠) | 200이면 첫 줄 코드가 2·5자리면 `regionParent`, 10자리면 `regionCode` |
| 호실 만들기 | `regionCode`(비어 있으면 `1111010100` 청운동으로 채움) | 201이면 `roomId` |
| 내 호실 목록 | `roomCursor`(주소의 `cursor`, 처음엔 꺼 둠) | 200이면 `roomCursor`(마지막 쪽이면 비움), `roomId`가 비어 있으면 첫 줄 |
| 부위 목록 | `roomId` | 200이면 `partId`(지금 값이 목록에 없거나 숨겼으면 보이는 첫 부위), `togglePartId`(첫 설비·가전) |
| 부위 추가 | `roomId` | 201이면 `partId` |
| 부위 숨기기·다시 보이기 | `roomId`, `partId` | - |
| 설비·가전 켜고 끄기 | `roomId`, `togglePartId` | - |

- **법정동 단계 선택**: 처음엔 `parent` 없이 보내 시·도를 받는다. 그 뒤 Params에서 `parent`를 켜고 다시 보내면 `regionParent`에 저장된 첫 코드의 아래 단계를 받는다(서울 → 종로구 → 청운동). 다른 곳을 고르려면 `regionParent`를 직접 바꾼다. 세종(`36`)은 이름이 `null`인 시·군·구 `36110` 하나만 온다
- **내 호실 목록**의 다음 쪽은 Params에서 `cursor`를 켜고 보낸다. `cursor`를 켠 채 `roomCursor`가 비어 있으면 `VALIDATION_FAILED`다
- 부위 행동은 같은 상태로 두 번 보내면 409 `INVALID_STATE`다(이미 숨김, 숨기지 않음, 이미 그 값). 켜고 끄기는 뒤집기가 아니라 원하는 값을 보내므로, 다시 시험하려면 본문의 `enabled`를 바꾼다. 설비·가전이 아닌 부위(`toggleable: false`)를 켜고 끄면 400 `VALIDATION_FAILED`다
- 상대 측 토큰(`counterpart_token`)으로 연결 전의 호실을 부르면 호실 상세·부위 모두 404 `NOT_FOUND`다(남의 호실과 같다)
- 하자 등록(03 repair)의 `roomPartId`도 `partId`를 쓴다. **부위 목록**을 한 번 보내 두면 따로 넣지 않아도 된다

## 지불·부담 합의 (05 payment · proposal · settlement)

위 "상대 측으로 시험할 때"대로 두 번째 회원을 연결하고 **하자 등록**으로 `repairCaseId`를 채운 뒤, 순서대로 보낸다: **지불 기록**(나) → **지불 금액 맞아요**(상대) → **수리비 부담 제안 (금액 나누기)**(나) → **수리비 부담안 동의** 또는 **이견**(상대)

| 요청 | 쓰는 변수 | 채우는 변수 |
|---|---|---|
| 지불 기록 | `repairCaseId` | 201이면 `paymentId` |
| 지불 금액 맞아요·더 필요해요·이견 | `paymentId`, `counterpart_token` | - |
| 수리비 부담 제안 | `repairCaseId` | 201이면 `proposalId` |
| 내 수리비 부담안 바꾸기 | `repairCaseId`, `proposalId` | 201이면 새 `proposalId` |
| 수리비 부담안 동의·이견 | `proposalId`, `counterpart_token` | - |
| 내 수리비 부담안 철회 | `proposalId` | - |

- 금액이 있는 제안은 줄 금액의 합이 **확인된 지불 합계**(상대가 맞아요를 누른 지불의 금액 합, 받는 사람이 `COUNTERPART`인 지불은 뺌)와 같아야 한다. 다르면 422 `SUM_MISMATCH`다. 그래서 맞아요 전에 제안을 보내면 `SUM_MISMATCH`, 맞아요 뒤에 보내면 201이다. 예시 본문은 지불 82,000원 기준이다
- 같은 수리 건에 방향·금액이 같은 지불이 있으면 409 `DUPLICATE_PAYMENT`가 될 수 있고, `duplicateOf`에 먼저 남은 기록 ID가 온다
  - 상대가 남겼고 내가 아직 맞아요를 누르지 않은 기록이면 날짜와 상관없이 `similar: false`이고 `similarConfirmed`로도 넘길 수 없다(MONEY-1a)
  - 그 밖에 낸 날짜가 앞뒤 30일 안인 기록(내가 남긴 것, 또는 상대가 남겨 맞아요를 누른 것)이 있으면 `similar: true`다. 본문에 `"similarConfirmed": true`를 더하면 남는다(MONEY-1c)
  - 30일보다 멀면 그대로 201로 남는다
  - 다시 시험하려면 `amount`나 방향(`payer`·`payee`)을 바꾸거나, `"similarConfirmed": true`를 더하거나, 하자를 새로 등록한다
- 지불 응답은 기록한 측의 상대만 한다. 같은 토큰으로 보내면 403 `NOT_COUNTERPART_SIDE`다. **지불 금액 더 필요해요**를 보내면 `state`는 `NEED_MORE`이고, 이후 같은 판에 **맞아요**를 보낼 수 있다. 맞아요가 끝난 지불에서 보류나 이견을 시험하려면 지불을 새로 기록한다
- **수리 건 상세**의 `money.status`로 제안 뒤 `PENDING`, 동의 뒤 `AGREED`, 이견 뒤 `DISPUTE`를 볼 수 있다

### 내 부담안 바꾸기·철회, 전체 금액 변경

- **수리비 부담 제안 (금액 나누기)** → **내 수리비 부담안 바꾸기** → **내 수리비 부담안 철회**를 모두 제안한 측으로 보낸다. 바꾸기는 지금 기다리는 안을 `seenProposalId`로 보내고, 성공하면 철회에 쓸 `proposalId`가 새 안으로 갱신된다. 바꾸기 전의 안 ID를 다시 보내면 409 `NOT_CURRENT_PROPOSAL`이다.
- 전체 금액 변경을 보려면 새 하자에서 **수리비 부담 제안 (비용 없음)** → **지불 기록** → **지불 금액 맞아요** 순서로 보낸다. **수리 건 상세**에서 `money.status`가 `PENDING`에서 `UNDECIDED`로 바뀌고, 닫힌 안에 동의하면 409 `NOT_CURRENT_PROPOSAL`이다. 양쪽 회원의 알림 목록(`GET /api/me/notifications`)에서 `REPAIR_TOTAL_CHANGED`를 확인할 수 있다.

## 사진 (06 photo)

- **사진 업로드 표 발급**은 실제 S3 폼을 주므로 서버에 `PHOTO_S3_BUCKET`과 AWS 자격 증명이 있어야 한다
- **사진 주소 받기**와 사진 상태 변경은 DB에 등록한 사진을 쓴다. `photo.service=jpa`로 서버를 띄우고, 발급 응답의 `original`·`thumb` 폼으로 JPEG 두 파일을 S3에 올린 뒤 `ticket`을 **하자등록** 본문의 `uploadTickets`에 넣어 사진을 붙인다. 기본값(`photo.service=fake`)으로 붙인 사진은 이 요청에서 404 `NOT_FOUND`다
- **수리 건 상세**의 `photos[].id` 또는 **호실 기록**(`GET /api/rooms/{{roomId}}/timeline`)의 `items[].photos[].photoId`에서 사진 ID를 골라 Variables의 `photoId`에 넣는다. 주소를 여러 장 한 번에 받으려면 본문의 `photoIds`에 ID를 더한다(1~50장, 같은 ID 두 번 ✕)
- 볼 수 없는 사진이 한 장이라도 섞이면 요청 전체가 404다. 상대 측 토큰으로 상대의 작성 중 점검 사진을 넣어 보면 확인할 수 있다

### 사진 공개·표시 바꾸기

사진을 올린 회원의 토큰으로 같은 `photoId`에 다음 순서로 보낸다. 네 요청 모두 본문 없이 200과 `{photoId, hiddenOnLink, markedWrongAt}`을 돌려준다.

- **사진 링크에서 숨기기** → **사진 링크에 다시 보이기**. `hiddenOnLink`가 `true` → `false`로 바뀐다. 링크에서 숨겨도 회원 화면에는 계속 보인다.
- **잘못 올린 사진 표시** → **잘못 올린 사진 표시 떼기**. `markedWrongAt`이 표시 시각 → `null`로 바뀐다.
- 새 멱등 키로 이미 적용된 상태를 요청하면 409 `INVALID_STATE`다. 볼 수 있는 상대 사진을 바꾸면 403 `NOT_UPLOADER`다.

## 변수

| 변수 | 값 | 채우는 법 |
|---|---|---|
| `baseUrl` | `http://localhost:8080` | 그대로 |
| `bearer_token_15h5` | 액세스 토큰 | 직접(개발용 토큰, 만료되면 다시 만들어 넣음) 또는 **로그인**·**토큰 재발급**을 보내면 자동 |
| `signupPhone` | 인증받을 휴대폰 번호 | **인증 문자 보내기**를 보낼 때마다 새로 자동 |
| `signupEmail` | 가입·로그인 이메일 | **인증 문자 보내기**를 보낼 때마다 새로 자동 |
| `phoneVerificationId` | 휴대폰 인증 ID | **인증 문자 보내기**를 보내면 자동 |
| `verificationCode` | 인증번호 6자리 | 직접(위 "인증번호 알아내기") |
| `verificationTicket` | 인증 표 | **인증번호 확인**을 보내면 자동 |
| `refreshToken` | 리프레시 토큰 | **로그인**·**토큰 재발급**을 보내면 자동, **로그아웃**하면 비움 |
| `regionCode` | 법정동 코드 10자리 | **법정동 찾기**·**법정동 단계 선택**을 보내면 자동, 비어 있으면 **호실 만들기**가 `1111010100`으로 채움 |
| `regionParent` | 단계 선택의 윗 단계 코드(2·5자리) | **법정동 단계 선택**을 보내면 자동 |
| `roomId` | 호실 ID | **호실 만들기**를 보내면 자동(비어 있으면 **내 호실 목록**도 채움) |
| `roomCursor` | 호실 목록 다음 쪽 커서 | **내 호실 목록**을 보내면 자동 |
| `photoId` | 사진 ID | 직접(수리 건 상세의 `photos[].id` 또는 호실 기록의 `items[].photos[].photoId`) |
| `partId` | 부위 ID | **부위 목록**·**부위 추가**를 보내면 자동 |
| `togglePartId` | 켜고 끌 수 있는 부위(설비·가전) ID | **부위 목록**을 보내면 자동 |
| `repairCaseId` | 수리 건 ID | **하자 등록**을 보내면 자동 |
| `paymentId` | 지불 ID | **지불 기록**을 보내면 자동 |
| `proposalId` | 제안 ID | **수리비 부담 제안**·**내 수리비 부담안 바꾸기**를 보내면 자동 |
| `counterpart_token` | 상대 측 회원의 개발용 토큰 | 직접(위 "상대 측으로 시험할 때") |

- **Initial value는 비워 둔다.** 파일로 내보내면 Initial value가 들어가서 저장소에 올라간다. 토큰과 각자 로컬 DB의 ID는 Current value에만 둔다(`baseUrl`만 예외).
- 요청 머리에 `Idempotency-Key`를 적지 않으면 컬렉션 스크립트가 요청마다 새 UUID를 붙인다. 같은 키로 다시 보내기를 시험할 때만 그 요청에 키를 직접 적는다(두 번째 응답에 `Idempotent-Replayed: true`, 06 4-0).
- 주소에 `//`가 보이면(예: `/api/rooms//repair-cases`) 변수가 비어 있다는 뜻이다. 이때 응답은 401 `LOGIN_REQUIRED`로 나와서 토큰 문제처럼 보인다.

## 폴더와 주인

폴더는 도메인별이고 주인은 `docs/rules/07-WBS.md` 0장(`.github/CODEOWNERS`)과 같다. 각자 자기 폴더에 API를 더하고, 이 파일을 다시 내보내 PR로 올린다.

| 폴더 | 주인 | 06 |
|---|---|---|
| 01 auth · member | A | 4-1 |
| 02 room | A | 4-3 |
| 03 repair | B | 4-6 |
| 04 inspection | A | 4-7 |
| 05 payment · proposal · settlement | C | 4-6·4-8 |
| 06 photo | C | 4-5 |
| 07 notification · link | D | 4-2·4-4·4-9 |

- 기본 토큰(Authorization)과 `Idempotency-Key` 스크립트는 **컬렉션**에 둔다. 기본 회원 요청은 Inherit, 상대 측으로 보내는 예시는 `{{counterpart_token}}`, 공개 요청은 No Auth로 둔다.
- 응답에서 ID를 저장하는 스크립트는 그 ID를 돌려주는 요청의 **Post-response**(Tests)에 둔다.
- 내보낼 때는 **Collection v2.1**, 파일 이름은 그대로(`homestamp-local.postman_collection.json`). 올리기 전에 토큰(`eyJ`)·실제 ID가 파일에 없는지 본다.
