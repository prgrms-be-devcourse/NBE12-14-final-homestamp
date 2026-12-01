import {
  Bell,
  Building2,
  Download,
  LogOut,
  SlidersHorizontal,
} from "lucide-react"
import { Button } from "@/components/ui/button"
import { Choice, Logo } from "@/components/common/blocks"
import { StatusTag } from "@/components/common/home-dashboard"
import type { Room } from "@/data/demo"
import type { Page } from "@/lib/router"
import { activeTabOf, nav, type NavTabId } from "@/components/common/app-nav"
import { connectionText } from "@/lib/workflows"
import type { RoomOption } from "@/lib/room-options"

// PC 전용 좌측 사이드바: 로고 + 알림 → 주 메뉴 4개 → 호실 도구(부위 목록·기록 내려받기) → 지금 보는 호실 → 내 계정
export function SideMenu({
  page,
  openCount,
  invitations,
  unread = 0,
  room,
  roomOptions,
  account,
  roleText,
  onRoom,
  onGo,
  onParts,
  onDownload,
  onNotifications,
  onAccount,
}: {
  page: Page
  openCount: number
  invitations: number
  unread?: number
  room?: Room
  // 호실 이름은 겹칠 수 있어서 값은 호실 ID로 골라요
  roomOptions: RoomOption[]
  account: { name: string; email: string } | null
  roleText: string
  onRoom: (roomId: string) => void
  onGo: (p: NavTabId) => void
  onParts?: () => void
  onDownload?: () => void
  onNotifications?: () => void
  onAccount: () => void
}) {
  const activeTab = page === "notifications" ? null : activeTabOf(page)
  return (
    <>
      <div className="side-top">
        <Logo />
        {onNotifications && (
          <Button
            variant="ghost"
            size="icon"
            className={`bell size-9 shrink-0 rounded-[10px] ${page === "notifications" ? "bg-brand-soft" : ""}`}
            aria-label={`알림 ${unread}개`}
            aria-current={page === "notifications" ? "page" : undefined}
            onClick={onNotifications}
          >
            <Bell size={18} />
            {unread > 0 && <span>{unread}</span>}
          </Button>
        )}
      </div>
      <nav aria-label="주 메뉴">
        {nav.map((n) => {
          const active = activeTab === n.id
          const badge =
            n.id === "repairs" ? openCount : n.id === "rooms" ? invitations : 0
          return (
            <Button
              variant="ghost"
              key={n.id}
              aria-current={active ? "page" : undefined}
              className={`nav-item ${active ? "active" : ""}`}
              onClick={() => onGo(n.id)}
            >
              <n.icon size={18} aria-hidden />
              {n.label}
              {badge > 0 && (
                <span
                  className="nav-count"
                  aria-label={
                    n.id === "repairs"
                      ? `진행 중 ${badge}건`
                      : `받은 초대 ${badge}건`
                  }
                >
                  {badge}
                </span>
              )}
            </Button>
          )
        })}
      </nav>
      {room && (onParts || onDownload) && (
        <div className="side-tools" aria-label="호실 도구">
          {onParts && (
            <Button variant="ghost" className="nav-item" onClick={onParts}>
              <SlidersHorizontal size={18} aria-hidden />
              부위 목록
            </Button>
          )}
          {onDownload && (
            <Button variant="ghost" className="nav-item" onClick={onDownload}>
              <Download size={18} aria-hidden />
              기록 내려받기
            </Button>
          )}
        </div>
      )}
      <div className="sidebar-bottom">
        {room && (
          <div className="side-room-box">
            <div className="side-room-head">
              <Building2 size={13} aria-hidden />
              <span>지금 보는 호실</span>
            </div>
            {roomOptions.length > 1 ? (
              <div className="side-room-select">
                <Choice
                  label="현재 호실 선택"
                  value={room.id}
                  values={roomOptions}
                  onChange={onRoom}
                />
              </div>
            ) : (
              <strong className="side-room-name">{room.name}</strong>
            )}
            <div className="badges mt-2">
              <StatusTag>{room.status}</StatusTag>
              <StatusTag>{connectionText(room)}</StatusTag>
            </div>
          </div>
        )}
        <Button variant="ghost" className="profile" onClick={onAccount}>
          <span className="avatar">{account?.name.slice(0, 1) || "나"}</span>
          <span>
            <strong>{account?.name} 님</strong>
            <small>{room ? `이 호실에서 ${roleText}` : account?.email}</small>
          </span>
          <LogOut size={16} aria-hidden />
        </Button>
      </div>
    </>
  )
}
