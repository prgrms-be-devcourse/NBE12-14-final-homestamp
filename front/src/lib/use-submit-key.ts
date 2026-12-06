import { useCallback, useState } from "react"

// 입력 창 하나의 Idempotency-Key(06 4-0). 응답을 못 받아(연결 끊김) 다시 눌러도 같은 키로 보내
// 서버가 같은 기록을 두 번 만들지 않아요. 성공한 뒤에도 창이 열려 있으면 renew로 새 키를 받아 다음 기록을 보내요.
// 실패한 뒤 내용을 고쳐 다시 보내도 같은 키예요. 앞 요청이 사실은 서버에 닿았다면 서버는 고친 내용이 아니라 앞 결과를
// 돌려줘요(06 4-0, Idempotent-Replayed). 연결이 끊겼을 때만 생기는 일이라 기록이 두 번 남는 것보다 낫다고 보고 이렇게 둬요.
// 받는 사람이 바뀌는 칸(초대 번호)만 고칠 때 renew해요
export function useSubmitKey() {
  const [key, setKey] = useState(() => crypto.randomUUID())
  const renew = useCallback(() => setKey(crypto.randomUUID()), [])
  return { key, renew }
}
