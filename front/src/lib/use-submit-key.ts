import { useCallback, useState } from "react"

// 입력 창 하나의 Idempotency-Key(06 4-0). 응답을 못 받아(연결 끊김) 다시 눌러도 같은 키로 보내
// 서버가 같은 기록을 두 번 만들지 않아요. 성공한 뒤에도 창이 열려 있으면 renew로 새 키를 받아 다음 기록을 보내요
export function useSubmitKey() {
  const [key, setKey] = useState(() => crypto.randomUUID())
  const renew = useCallback(() => setKey(crypto.randomUUID()), [])
  return { key, renew }
}
