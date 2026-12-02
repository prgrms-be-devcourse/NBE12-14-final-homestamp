import { useState } from "react"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { ApiError } from "@/api/errors"
import { stopLink } from "@/api/link-view"

// 문자 링크 화면 맨 아래의 [문자 그만 받기](S-16, 06 NOTI-8a, 08 11장). 확인 창을 거쳐요.
// - 무효가 된 링크에서도 보여요. 서버가 무효 링크의 그만 받기도 받아요(불변식 5 예외)
// - 서버는 받은 번호가 회원이든 아니든 같은 빈 응답을 줘요. 그래서 "멈췄어요"라고 단정하지 않고,
//   회원이 아닌 번호에만 멈춘다는 것과 회원은 문자 설정으로 끈다는 것을 함께 알려요(03 K, NOTI-8b)
// - 실패하면 처리됐다고 보이지 않아요. 다시 누를 수 있게 둬요

type State =
  | { step: "idle" }
  | { step: "confirm" }
  | { step: "sending" }
  | { step: "done" }
  | { step: "failed"; message: string }

const CONFIRM =
  "이 번호로 오는 우리 서비스 문자가 모두 멈춰요. 가입하고 번호를 인증하면 다시 받을 수 있어요."
const DONE_TITLE = "문자 그만 받기를 받았어요"
const DONE_NOTE =
  "이 링크를 받은 번호가 회원 번호가 아니면 앞으로 우리 서비스 문자를 보내지 않아요. 회원이면 로그인한 뒤 내 정보의 문자 설정에서 끌 수 있어요."
const INVALID = "이 링크로는 문자 그만 받기를 할 수 없어요."
const TOO_MANY =
  "잠깐 사이에 너무 많이 눌렀어요. 1분쯤 뒤에 다시 시도해 주세요."
const FAILED = "잠시 문제가 생겨 처리하지 못했어요. 잠시 뒤 다시 시도해 주세요."

function failure(e: unknown): string {
  if (e instanceof ApiError) {
    if (e.code === "LINK_INVALID") return INVALID
    if (e.status === 429) return TOO_MANY
    if (e.status === 0) return e.message
  }
  return FAILED
}

export function StopSms({ token }: { token: string }) {
  const [state, setState] = useState<State>({ step: "idle" })

  const send = async () => {
    setState({ step: "sending" })
    try {
      await stopLink(token)
      setState({ step: "done" })
    } catch (e) {
      setState({ step: "failed", message: failure(e) })
    }
  }

  if (state.step === "done")
    return (
      <section className="guest-stop" role="status" aria-live="polite">
        <p className="font-medium">{DONE_TITLE}</p>
        <p className="muted">{DONE_NOTE}</p>
      </section>
    )

  return (
    <section className="guest-stop">
      {state.step === "failed" && (
        <p className="text-sm" role="alert">
          {state.message}
        </p>
      )}
      <Button
        variant="link"
        size="sm"
        className="muted"
        onClick={() => setState({ step: "confirm" })}
      >
        문자 그만 받기
      </Button>
      <Dialog
        open={state.step === "confirm" || state.step === "sending"}
        onOpenChange={(open) => {
          if (!open && state.step === "confirm") setState({ step: "idle" })
        }}
      >
        <DialogContent
          className="app-dialog sm:max-w-md"
          showCloseButton={false}
        >
          <DialogHeader>
            <DialogTitle>문자를 그만 받을까요?</DialogTitle>
            <DialogDescription>{CONFIRM}</DialogDescription>
          </DialogHeader>
          <div className="modal-footer">
            <Button
              variant="outline"
              disabled={state.step === "sending"}
              onClick={() => setState({ step: "idle" })}
            >
              취소
            </Button>
            <Button disabled={state.step === "sending"} onClick={send}>
              {state.step === "sending" ? "처리하는 중이에요" : "그만 받기"}
            </Button>
          </div>
        </DialogContent>
      </Dialog>
    </section>
  )
}
