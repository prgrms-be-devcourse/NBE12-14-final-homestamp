# HomeStamp 프론트엔드

호실 기록, 수리, 입주·퇴거 점검과 정산 화면입니다. 화면은 늘 서버(HTTP)로 동작합니다. 서버 없이 브라우저 메모리로 돌던 목업 모드는 없앴습니다(#711).

## 실행

Node.js 22를 권장합니다. 자세한 환경은 [팀 설정 문서 7장](../docs/setup.md#7-로컬-실행-모두-필수)을 참고하세요. 화면을 보려면 백엔드를 먼저 띄웁니다.

```sh
cd back && ./gradlew bootRun   # 다른 터미널에서

cd front
npm ci
npm run dev                    # http://localhost:5173, /api는 백엔드(8080)로 넘어갑니다
```

계정은 화면에서 가입해 만듭니다. 로컬 서버는 문자를 보내지 않으니 인증번호는 `bootRun` 터미널 로그에서 찾습니다(`docs/setup.md` 7장 "지금 알아 둘 것"). 상대 쪽 화면은 다른 브라우저(또는 시크릿 창)에서 다른 계정으로 로그인해 봅니다.

## 서버 연결

기록은 `src/api/create-api.ts`, 계정·인증은 `src/api/auth.ts`가 만들고 둘 다 서버(`VITE_API_BASE_URL`, 기본은 같은 출처 `/api`)로 보냅니다.

화면은 `src/api/connected.ts`의 **연결을 마친 API 목록**에 있는 요청만 서버로 보냅니다. 목록에 없는 요청은 서버로 가지 않고 "아직 서버에 연결되지 않은 기능이에요"로 멈춥니다. 요청·응답 모양이 서버와 아직 다른 요청이 가서 400·404가 나거나 잘못 기록되지 않게 하려는 것입니다. 기능을 하나 연결할 때마다 이 목록에 한 줄씩 더합니다.

액세스 토큰(15분)이 만료돼 요청이 401(`LOGIN_REQUIRED`)이면 `src/api/http-client.ts`가 재발급한 뒤 같은 `Idempotency-Key`로 한 번만 다시 보냅니다. 계정 요청과 기록 요청이 `src/api/auth.ts`의 `session` 하나를 같이 써서, 동시에 401이 와도 재발급은 한 번만 갑니다(04 4-1 "동시 재발급"). 재발급도 401(`LOGIN_REQUIRED`·`REFRESH_REUSED`)이거나 다시 보낸 요청도 `LOGIN_REQUIRED`면 세션을 끝내 로그인 화면으로 보내고, 연결 오류·서버 오류는 로그아웃으로 보지 않습니다(#191). 로그인·로그아웃마다 세션 번호가 바뀌어, 그 전에 보낸 요청의 재시도나 늦게 온 재발급 결과는 버립니다(이전 계정의 요청이 새 계정 토큰으로 가지 않게).

바뀐 약관을 확인하기 전이라 상태를 바꾸는 요청이 403(`TERMS_UPDATE_REQUIRED`)이면 `session`이 알리고 화면이 내 정보를 다시 받아 약관 확인 창(`src/features/member/terms-reconfirm-dialog.tsx`)을 엽니다(CONS-4a). 거절된 요청은 그 화면이 오류로 안내하고, 확인한 뒤에도 다시 보내지 않습니다(사람이 다시 누름). 로그인·새로고침 복원 직후 `GET /api/me`의 `pendingAcknowledgements`가 비어 있지 않을 때도 확인 창을 먼저 띄우고, [나중에]로 닫으면 보기만 할 수 있습니다. 내 계정 창에서 [다시 확인]으로 다시 엽니다. 확인 전에도 문자 끄기와 비밀번호 바꾸기는 됩니다(이름 바꾸기·문자 켜기는 403으로 확인 창이 열림). 문구는 가입 화면의 약관 요약·처리 안내를 그대로 쓰고(`src/features/member/terms-text.ts`), 옛 판·바뀐 점은 제공된 문구가 없어 보여 주지 않습니다.

내 계정 창의 공유 내역 칸(`src/features/member/sharing-section.tsx`, 06 S-18 "공유 내역"·CONS-2·3, #747)은 `GET /api/me/sharing`을 `nextCursor`가 없을 때까지 받아 호실마다 지금 공유 상태와 내가 남긴 동의(문구 판)·그만두기·다시 공유 이력을 보여 줍니다. 상대가 공유를 그만둔 것은 상태 한 줄로만 보입니다. 읽기 전용이라 [공유 그만두기]·[다시 공유하기] 버튼과 결과 알림은 공유 중단 입구를 켤 때(#314) 더합니다.

내 계정 창 아래의 탈퇴 칸(`src/features/member/withdraw-section.tsx`, 06 S-18·KEEP-4c·4e)은 `GET /api/me/withdraw-preview`(#461, `sharedRooms`·`counterparts`·`soloRooms`·`deletedOnBothWithdrawn`·`openRepairs`)로 영향받는 호실·상대 수·진행 중인 수리 건을 보여 주고, 0인 줄은 숨깁니다. [내려받기]는 내 호실 목록(`/rooms`)으로 보내 호실마다 내려받게 합니다(S-19). [탈퇴하기]는 비밀번호를 다시 넣고 한 번 더 확인한 뒤 `POST /api/me/withdraw`(#432)로 보내고, `PASSWORD_MISMATCH`는 칸 오류로 알립니다. 성공하면 서버가 모든 기기 토큰을 폐기해서 로그아웃처럼 답 초안을 지우고 로그인 전 화면에 "탈퇴했어요."를 보입니다. 안내를 불러오는 중이거나 못 불러왔으면 [탈퇴하기]를 막아 둡니다(#464).

### 아직 서버에 연결하지 않은 기능

`src/api/connected.ts` 주석과 `notInSpec`(`grep -rn notInSpec src`)이 기준입니다. 이 기능들은 화면에서 "아직 서버에 연결되지 않은 기능이에요"·"준비 중"으로 보입니다.

- 상대 초대(`POST /api/rooms/{id}/invite`, ROOM-4): 요청 모양만 맞춤(#370 활성화 조건 뒤에 연결)
- 같은 집 기록 합류(ROOM-6)
- 지불 보충, 사진 지우기(PHO-5), 점검 사진·부위 사진
- 공유 그만두기·다시 공유

## 테스트

화면 테스트는 `tests/support/`의 대역을 씁니다. 화면 코드에는 대역이 없습니다.

| 파일                           | 하는 일                                                                                                     |
| ------------------------------ | ----------------------------------------------------------------------------------------------------------- |
| `tests/support/fake-server.ts` | HTTP API 아래의 요청 함수만 바꿔 끼우는 서버 대역. 빈 목록·302호(`room302`)·부위 서버(`partsServer`)를 줘요 |
| `tests/support/fake-auth.ts`   | 메모리 계정 대역(`createLocalAuth`). App 테스트가 `createAuth` 자리에 넣어요                                |
| `tests/support/demo.ts`        | 규칙 함수 테스트용 예시 기록(`createDemo`)                                                                  |

## 폴더와 역할

기준은 [`docs/rules/09-프로젝트-구조.md`](../docs/rules/09-프로젝트-구조.md) 5장입니다.

| 폴더                 | 하는 일                                                                                                                                                                                                                                                                                                  |
| -------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `pages/`             | 화면 하나에 파일 하나(공유 링크 화면 `share-page` 포함). 기록을 읽고 버튼은 `availableActions`로만 그립니다                                                                                                                                                                                              |
| `features/<도메인>/` | 그 도메인의 부품·훅·입력 창. 폴더 이름은 `.github/CODEOWNERS`의 도메인과 같습니다(`auth`, `member`, `room`, `inspection`, `repair`, `proposal`, `payment`, `settlement`, `photo`). 입력 창은 `…-form.tsx`로 자기 칸 상태·확인·보내기를 함께 가집니다. 다른 도메인 폴더는 사진 보기(`photo`)만 불러옵니다 |
| `components/common/` | 여러 도메인이 같이 쓰는 부품(응답 버튼, 보충 요청, 고친 내용 상자, 돈 안건 카드, 확인 없음 표시, 긴 글 펼치기, 입력 창 틀 `form-dialog`, 사진·구역 칸, 안내·빈 화면, 옆 메뉴·위쪽 막대·제목 줄)                                                                                                          |
| `components/ui/`     | shadcn 부품                                                                                                                                                                                                                                                                                              |
| `api/`               | 화면이 부르는 계약(`types.ts`, `repair-cases.ts`, `records.ts`, `available-actions.ts`), HTTP 구현(`http-*.ts`), 연결을 마친 API 목록(`connected.ts`)                                                                                                                                                    |
| `lib/`               | 규칙·문구 유틸(전화번호 `phone.ts`, 주소 이름 `region.ts` 등)                                                                                                                                                                                                                                            |

`App.tsx`는 화면 틀·주소 이동과 어느 입력 창을 열지만 정하고, 기록을 보내는 함수(`commit`·`act`·`send`, 모양은 `lib/record-commands.ts`)를 창에 넘깁니다. 받아 둔 기록에서 내가 볼 수 있는 것을 거르는 계산도 아직 `App.tsx`에 있습니다.

## 백엔드를 연결할 때 고칠 곳

화면 코드는 바꾸지 않고 `api/` 안만 고치는 것이 목표입니다. 기능 하나를 연결할 때마다 `api/connected.ts`에 그 API를 한 줄 더합니다.

1. **요청·응답 모양**: dev 백엔드와 다른 곳이 있습니다. 하자 사진 `uploadTickets`·보충 `{description, uploadTickets}`, 응답 결과 `AnswerResult`. 가입·휴대폰 인증은 `auth.ts`의 `createHttpAuth`가 서버 모양(`displayName`·`verificationTicket`·문구 판 `v1`, 인증 응답 `{id}`·`{ticket, expiresAt}`)으로 바꿔 보냅니다(#208). 호실은 `http-rooms.ts`가 서버 모양(`side` `TENANT`·`LANDLORD`, 목록 `{items, nextCursor}`, 상세)과 화면 모델을 바꾸고, 서버 값(`counterpartStatus`·`myStatus`·`joinedAway`·`availableActions` 등)은 `room.server`에 그대로 둡니다. 공유를 그만둔 상대·탈퇴한 상대는 `connection`이 `연결됨`이어도 `connectionText`로 따로 보입니다. 만들 때 상대 번호는 `counterpartPhone`으로 보내고 서버가 상대 자리를 `NUMBER_ONLY`로 저장만 합니다(초대·문자 없음, #163 후속). 서버는 저장한 번호를 가린 모양(`counterpartMaskedPhone`, 만든 측에만)으로만 돌려주고, 초대 창은 번호만 자리면 번호를 비워 보내 저장한 번호로 초대합니다(다른 번호를 넣으면 서버가 덮어씀, `invite-form.tsx`). 받은 초대는 `http-invitations.ts`가 자리 ID(`partyId`)를 `id`로 둔 호실 자리표로 바꾸고, 연결 응답의 `roomRecordId`로 연결한 호실에 들어갑니다. 연결·거절 본문에는 받은 초대 줄의 초대 회차 `inviteId`를 함께 보내고, 번호를 고쳐 다시 초대해 회차가 바뀌었으면 서버가 `INVALID_STATE`로 막아 받은 초대를 다시 받습니다(#437). 공유 동의 문구 판은 `v1`(`SHARE_CONSENT_VERSION`)로 보냅니다. 부위는 `http-parts.ts`가 호실마다 목록을 받아 두고, 수리 건·점검 기록은 부위 ID(`roomPartId`)로 가리킵니다. 화면 글자("구역 · 부위")는 ID로 목록에서 찾아 만들어 이름이 같은 방·욕실 "천장"을 가립니다. 고르는 칸(`components/common/part-field.tsx`)은 숨긴 부위·꺼 둔 설비·가전을 빼고, "기타 (직접 입력)"은 고른 구역에 부위를 더한 뒤 그 부위를 고릅니다(06 S-10, #356). 부위 숨기기·다시 보이기·켜고 끔은 호실 홈의 부위 관리 카드(`features/room/room-parts-card.tsx`)에서 하고, 버튼은 호실 상세 `availableActions`의 `parts`가 있을 때만 보입니다. 바꾸면 같은 호실의 부위 칸이 모두 목록을 다시 받습니다(`use-room-parts.ts`, #456).
2. **응답 변환**: `http-api.ts`, `http-records.ts`, `http-repair-cases.ts`의 `toNotices`·`toView` 등은 지금 `as`로만 맞춥니다. 서버 응답(OpenAPI)이 정해지면 화면 모델(`data/demo.ts`)로 바꾸는 함수로 채웁니다.
3. **읽기**: `http-records.ts`의 `load`는 호실(목록을 끝까지 받은 뒤 호실마다 상세)·받은 초대(`GET /api/invitations`)·알림만 받습니다. 알림은 아직 연결 전이라 빈 목록으로 둡니다. 입주 점검은 경과(`GET /api/rooms/{id}/timeline`)의 점검 시작 줄에서 ID를 찾아 상세를 받고, `http-inspection-view.ts`가 화면 모델로 바꿉니다(서버 값은 `room.moveIn.server`·항목 `server`). 점검 주소는 `inspectionIdIn(room, kind)`로 서버 점검 ID를 써서 만듭니다(받기 전이면 자리표 `inspectionIdOf`, #357). 사진을 함께 보내는 행동은 `postWithPhotos`로 만들고, `http-records.ts`가 보내기 전에 업로드 표로 올려 본문 `uploadTickets`에 넣습니다(연결 전 주소면 올리지 않음). 정산·퇴거 점검을 채워야 합니다.
4. **버튼**: `http-available-actions.ts`는 기록마다 붙은 `availableActions`를 읽습니다. 2번 변환에서 서버 값을 붙여 주면 됩니다. 입주 점검이 없을 때는 호실 상세의 `inspections`(입주 점검 시작만)가 시작 버튼입니다(정산 상세는 아직 빈 목록).
5. **06에 주소가 없는 행동**: `notInSpec(...)`으로 표시했습니다(`grep -rn notInSpec src`). 팀이 주소를 정하면 `post(endpoints...)`로 바꿉니다.
6. **사진**: 지금은 브라우저에서 data URL로 읽습니다(`lib/photos.ts`). 서버가 생기면 업로드 표(PHO-1) 번호를 보냅니다.

## 검증

```sh
npm run lint
npm run format:check
npm run build
npm test
```
