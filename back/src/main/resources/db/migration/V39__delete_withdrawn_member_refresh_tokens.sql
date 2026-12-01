-- 이미 탈퇴한 회원의 리프레시 토큰 행을 지운다(#775, 06 KEEP-4). 이 판부터 탈퇴 트랜잭션이 그 회원의 행을 바로 지우지만
-- (AuthTokenService.deleteAllOf), 그 전 탈퇴는 폐기만 해서 만료(refresh.ttl 14d)까지 남는다. 탈퇴 파기 5일보다 길어 한 번 지운다.
-- 탈퇴한 회원의 토큰은 행이 없어도 재발급이 LOGIN_REQUIRED라 동작은 같다. 한 문장이라 같은 회원 안의 replaced_by_id 자기 참조는 문장 끝에 맞는다.
-- 전환 중 이전 판 앱이 처리한 탈퇴의 행은 만료 정리(RefreshTokenCleanup)가 지운다.
-- backfill:begin
DELETE FROM state.refresh_token t
USING state.member m
WHERE m.id = t.member_id
  AND m.status = 'WITHDRAWN';
-- backfill:end
