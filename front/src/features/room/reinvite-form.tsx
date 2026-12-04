import { useState } from "react"
import { Input } from "@/components/ui/input"
import { Notice } from "@/components/common/notice"
import { FormDialog } from "@/components/common/form-dialog"
import { ConsentList } from "@/components/common/consent-list"
import { post, withKey } from "@/api/records"
import { useSubmitKey } from "@/lib/use-submit-key"
import { endpoints } from "@/api/endpoints"
import { SHARE_CONSENT_VERSION } from "@/api/http-invitations"
import { SHARE_ROWS } from "@/features/room/invite-form"
import { other, type Role, type Room } from "@/data/demo"
import { issueInvite } from "@/lib/workflows"
import { type Commit } from "@/lib/record-commands"
import {
  isMobilePhone,
  maskPhone,
  MOBILE_PHONE_MESSAGE,
  normalizePhone,
} from "@/lib/phone"
import { SHARE_STOP_NOTE } from "@/lib/share-consent"

// POST /api/rooms/{id}/counterpart-phone 본문(06 4-3 ROOM-4·LINK-4). 받는 사람이 바뀌어 공유 동의를 다시 받아요
export interface CounterpartPhoneBody {
  phone: string
  consentVersion: string
}

type ReinviteFormProps = {
  room: Room
  role: Role
  sessionPhone: string
  commit: Commit
  onCancel: () => void
}

// 번호 고쳐 다시 초대(06 4-3 counterpart-phone, #430). 초대됨·거절됨 자리만이고, 번호만 자리는 초대 창의 [다른 번호로 초대]가 맡아요.
// 버튼은 호실의 availableActions에 counterpart-phone이 있을 때만 보여요(서버 RoomViewService.inviteActions와 같은 판단).
// 같은 번호는 서버가 VALIDATION_FAILED로 막아요. 서버 호실은 가린 번호만 있어 화면이 비교하지 않고, 목업 호실만 미리 막아요
export function ReinviteForm({
  room,
  role,
  sessionPhone,
  commit,
  onCancel,
}: ReinviteFormProps) {
  const [phoneInput, setPhoneInput] = useState("")
  const [error, setError] = useState("")
  // 번호를 고치면 새 키로 보내요(같은 키면 서버가 앞 번호의 결과를 돌려줄 수 있어서)
  const { key, renew } = useSubmitKey()
  const counterpart = other(role) === "임대인" ? "집주인" : "세입자"
  const rejected = room.server
    ? room.server.counterpartStatus === "REJECTED"
    : room.connection === "거절됨"
  const current = room.server
    ? (room.server.counterpartMaskedPhone ?? "")
    : maskPhone(room.phone || "")
  return (
    <FormDialog
      title={`${counterpart} 번호를 고쳐 다시 초대할까요?`}
      error={error}
      onError={setError}
      onCancel={onCancel}
      submitLabel="동의하고 다시 초대"
      onSubmit={(text) => {
        const phone = normalizePhone(text("phone"))
        if (!isMobilePhone(phone)) {
          setError(MOBILE_PHONE_MESSAGE)
          return
        }
        if (sessionPhone && phone === sessionPhone) {
          setError("내 계정 번호는 상대로 넣을 수 없어요.")
          return
        }
        if (!room.server && phone === normalizePhone(room.phone ?? "")) {
          setError("지금 초대한 번호와 같아요. 다른 번호를 넣어 주세요.")
          return
        }
        const body: CounterpartPhoneBody = {
          phone,
          consentVersion: SHARE_CONSENT_VERSION,
        }
        // 행동 기록에는 번호 값을 남기지 않아요. 서버 호실은 서버에서 다시 받고, 목업 호실만 화면이 대신 바꿔요
        return commit(
          withKey(post(endpoints.counterpartPhone(room.id), body), key),
          "상대 번호 고치기 · 이전 초대 링크 무효 · 새 번호로 다시 초대",
          (d) => {
            if (room.server) return
            const r = d.rooms.find((r) => r.id === room.id)
            if (r) issueInvite(r, role, phone, true)
          },
        )
      }}
    >
      {rejected && (
        <Notice>
          상대가 ‘제 집이 아니에요’로 거절한 번호예요. 같은 번호로는 다시 초대할
          수 없어요.
        </Notice>
      )}
      {current && <p className="muted">지금 초대한 번호 · {current}</p>}
      <div className="field">
        <label htmlFor="reinvite-phone">새 휴대폰 번호</label>
        <Input
          id="reinvite-phone"
          name="phone"
          type="tel"
          inputMode="numeric"
          value={phoneInput}
          onChange={(e) => {
            setPhoneInput(e.target.value)
            renew()
          }}
          placeholder="01012345678"
          required
        />
      </div>
      <p className="muted">
        번호를 고치면 이전 초대 링크는 더 이상 열리지 않고, 아직 보내지 않은
        문자도 보내지 않아요. 새 번호로 초대 문자를 다시 보내요.
      </p>
      <ConsentList
        rows={SHARE_ROWS(counterpart, maskPhone(phoneInput) || "번호 입력 후")}
      />
      <p className="muted">{SHARE_STOP_NOTE}</p>
    </FormDialog>
  )
}
