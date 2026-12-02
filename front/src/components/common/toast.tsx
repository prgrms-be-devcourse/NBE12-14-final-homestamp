import { AlertCircle, CircleCheck, X } from "lucide-react"
import { Button } from "@/components/ui/button"

const ERROR_MESSAGE =
  /못했어요|실패|오류|다시 시도|불안정|없어요|할 수 없어요|후에 기록할 수 있어요/

// 화면 아래에 잠깐 뜨는 한 줄 안내. 문구가 비면 보이지 않아요.
export function Toast({
  message,
  onClose,
}: {
  message: string
  onClose: () => void
}) {
  if (!message) return null
  const isError = ERROR_MESSAGE.test(message)
  return (
    <div className="toast" role={isError ? "alert" : "status"}>
      {isError ? (
        <AlertCircle size={19} aria-hidden />
      ) : (
        <CircleCheck size={19} aria-hidden />
      )}
      <span>{message}</span>
      <Button
        type="button"
        variant="ghost"
        size="icon-xs"
        className="text-white/80 hover:bg-white/15 hover:text-white"
        aria-label="알림 닫기"
        onClick={onClose}
      >
        <X aria-hidden />
      </Button>
    </div>
  )
}
