import { useContext, useEffect, useState } from "react"
import { Camera, ChevronLeft, ChevronRight, EyeOff, X } from "lucide-react"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { Art } from "@/components/common/blocks"
import type { PhotoMask } from "@/data/demo"
import { maskLabel } from "@/lib/photo-privacy"
import { showUnavailable } from "@/lib/photos"
import { ApiContext } from "@/api/context"
import type { HomeStampApi } from "@/api/types"
import { originalUsable, photoIdOfThumb } from "@/lib/photo-originals"

type Original = { url: string; expiresAt: string | null }
type OriginalState =
  | { state: "none" }
  | { state: "loading" }
  | { state: "ready"; url: string }
  | { state: "failed" }

// 확대한 사진의 원본 주소(06 PHO-2, F-9). 목록·작은 사진은 썸네일 그대로이고, 확대 보기에 띄운 한 장만 원본을 받아요.
// 주소가 만료됐으면(photo.url.short) 다시 보일 때 새로 받아요. 받지 못하면 썸네일로 보이고 그렇다고 알려요
function useOriginal(
  api: HomeStampApi | null,
  thumb: string | undefined,
  active: boolean,
): OriginalState {
  const photoId = active ? photoIdOfThumb(thumb) : undefined
  const [got, setGot] = useState<Record<string, Original | "failed">>({})
  const [, setTick] = useState(0)
  const cached = photoId ? got[photoId] : undefined
  const usable = cached !== "failed" && originalUsable(cached)
  useEffect(() => {
    if (!api || !photoId || usable || cached === "failed") return
    let live = true
    api.downloads
      .originalUrls([photoId])
      .then(([it]) => {
        if (!live) return
        setGot((g) => ({
          ...g,
          [photoId]: it?.url
            ? { url: it.url, expiresAt: it.expiresAt }
            : "failed",
        }))
      })
      .catch(() => {
        if (live) setGot((g) => ({ ...g, [photoId]: "failed" }))
      })
    return () => {
      live = false
    }
  }, [api, photoId, usable, cached])
  // 만료 시각이 지나면 다시 그려 새 주소를 받아요
  useEffect(() => {
    if (!cached || cached === "failed" || !cached.expiresAt) return
    const wait = Date.parse(cached.expiresAt) - Date.now() - 30_000
    const t = setTimeout(() => setTick((n) => n + 1), Math.max(wait, 0) + 50)
    return () => clearTimeout(t)
  }, [cached])
  if (!api || !photoId) return { state: "none" }
  if (cached === "failed") return { state: "failed" }
  if (cached && usable) return { state: "ready", url: cached.url }
  return { state: "loading" }
}

interface PhotoGalleryProps {
  photos: string[]
  title: string
  art?: string
  layout?: "cover" | "strip" | "compact"
  description?: string
  // photos와 같은 순서. 값이 있으면 개인정보 이유로 가린 사진이라 흐리게 보여요.
  masks?: (PhotoMask | undefined)[]
  redacted?: (boolean | undefined)[]
}

// 가린 사진: 원본 대신 흐리게 + "개인정보 이유로 가림" 표시
function Shown({
  src,
  alt,
  mask,
  art,
  className,
}: {
  src?: string
  alt: string
  mask?: PhotoMask
  art: string
  className?: string
}) {
  if (!src) return <Art art={art} large />
  if (!mask)
    return (
      <img
        className={className}
        src={src}
        alt={alt}
        loading="lazy"
        decoding="async"
        onError={showUnavailable}
      />
    )
  return (
    <span className="photo-masked" title={maskLabel(mask)}>
      <img
        className={className}
        src={src}
        alt=""
        aria-hidden
        loading="lazy"
        decoding="async"
        onError={showUnavailable}
      />
      <span className="photo-masked-label">
        <EyeOff size={14} aria-hidden />
        개인정보 이유로 가림
      </span>
      <span className="sr-only">
        {alt} · {maskLabel(mask)}
      </span>
    </span>
  )
}

// Viewing state only: never changes a record, its photos, or service status.
export function PhotoGallery({
  photos: given,
  title,
  art = "wall",
  layout = "cover",
  description,
  masks: givenMasks,
  redacted,
}: PhotoGalleryProps) {
  const [selected, setSelected] = useState<number | null>(null)
  const api = useContext(ApiContext)
  // 가린 사진(목업 가림)은 원본을 받지 않아요. 순서를 바꾸기 전 값으로 미리 계산해요(훅은 조건 없이 불러요)
  const viewOrder = given
    .map((_, n) => n)
    .sort(
      (a, b) =>
        Number(Boolean(givenMasks?.[a])) - Number(Boolean(givenMasks?.[b])),
    )
  const viewIndex =
    selected === null
      ? null
      : Math.min(selected, Math.max(viewOrder.length - 1, 0))
  const viewN = viewIndex === null ? undefined : viewOrder[viewIndex]
  const original = useOriginal(
    api,
    viewN === undefined ? undefined : given[viewN],
    viewN !== undefined && !givenMasks?.[viewN],
  )
  if (!given.length && !art)
    return (
      <div className={`photo-gallery gallery-${layout}`}>
        <div className="photo-cover flex min-h-16 items-center justify-center gap-1.5 rounded-[10px] bg-soft p-2 text-xs text-sub">
          <Camera size={16} aria-hidden />
          사진 없음
        </div>
      </div>
    )
  // 가린 사진은 뒤로: 열려 있는 사진이 첫 장(대표 사진)이 되게 순서만 바꿔요(각 묶음 안의 순서는 그대로).
  const order = given
    .map((_, n) => n)
    .sort(
      (a, b) =>
        Number(Boolean(givenMasks?.[a])) - Number(Boolean(givenMasks?.[b])),
    )
  const photos = order.map((n) => given[n])
  const masks = givenMasks && order.map((n) => givenMasks[n])
  const images = photos.length ? photos : [undefined]
  const current = Math.min(selected ?? 0, images.length - 1)
  const move = (delta: number) =>
    setSelected((index) =>
      Math.max(0, Math.min((index ?? 0) + delta, images.length - 1)),
    )
  const currentMask = masks?.[current]

  return (
    <>
      <div
        className={`photo-gallery gallery-${layout}`}
        aria-label={`${title} 사진 목록`}
      >
        {(layout === "compact" ? images.slice(0, 1) : images.slice(0, 3)).map(
          (src, index) => (
            <Button
              key={index}
              variant="ghost"
              className={`photo-trigger ${index === 0 ? "photo-cover" : ""}`}
              aria-label={`${title} · 사진 ${index + 1}${redacted?.[order[index]] ? " · 가린 사본" : ""} 확대 보기`}
              onClick={() => setSelected(index)}
            >
              <Shown
                src={src}
                alt={`${title} · 사진 ${index + 1}`}
                mask={masks?.[index]}
                art={art}
                className="record-photo large"
              />
              {index === 0 && images.length > 1 && (
                <span className="photo-count">사진 {images.length}장</span>
              )}
              {redacted?.[order[index]] && (
                <span className="absolute top-1 left-1 rounded bg-ink px-1.5 py-0.5 text-[11px] text-white">
                  가린 사본
                </span>
              )}
            </Button>
          ),
        )}
        {layout !== "compact" && images.length > 3 && (
          <Button
            variant="outline"
            className="photo-more"
            onClick={() => setSelected(3)}
          >
            +{images.length - 3}장
          </Button>
        )}
      </div>
      {layout !== "compact" && photos.length > 3 && (
        <Button
          variant="link"
          className="photo-all"
          onClick={() => setSelected(0)}
        >
          전체 사진 보기 ({photos.length}장)
        </Button>
      )}
      <Dialog
        open={selected !== null}
        onOpenChange={(open) => {
          if (!open) setSelected(null)
        }}
      >
        <DialogContent
          className="photo-viewer"
          showCloseButton={false}
          onKeyDown={(event) => {
            if (event.key === "ArrowLeft" || event.key === "ArrowRight") {
              event.preventDefault()
              move(event.key === "ArrowLeft" ? -1 : 1)
            }
          }}
        >
          <DialogHeader className="photo-viewer-header">
            <DialogTitle>{title} · 사진 확대 보기</DialogTitle>
            <DialogDescription>
              좌우 버튼이나 방향키로 넘길 수 있어요.
            </DialogDescription>
          </DialogHeader>
          <div className="photo-viewer-stage">
            <Shown
              src={original.state === "ready" ? original.url : images[current]}
              alt={`${title} · 확대 사진 ${current + 1}`}
              mask={currentMask}
              art={art}
            />
          </div>
          {original.state === "loading" && (
            <p className="photo-masked-note" role="status">
              원본을 불러오는 중이에요
            </p>
          )}
          {original.state === "failed" && (
            <p className="photo-masked-note" role="status">
              원본을 불러오지 못해 작은 사진으로 보여요
            </p>
          )}
          {redacted?.[order[current]] && (
            <p className="photo-masked-note">가린 사본</p>
          )}
          {currentMask && (
            <p className="photo-masked-note">
              <EyeOff size={14} aria-hidden />
              {maskLabel(currentMask)}
              {currentMask.objections?.length
                ? ` · 이견 ${currentMask.objections.length}건`
                : ""}
            </p>
          )}
          <div className="photo-viewer-controls">
            <Button
              variant="outline"
              aria-label="이전 사진"
              disabled={current === 0}
              onClick={() => move(-1)}
            >
              <ChevronLeft />
              <span>이전</span>
            </Button>
            <p role="status" aria-live="polite" aria-label="현재 사진 번호">
              {current + 1} / {images.length}
            </p>
            <Button
              variant="outline"
              aria-label="다음 사진"
              disabled={current === images.length - 1}
              onClick={() => move(1)}
            >
              <span>다음</span>
              <ChevronRight />
            </Button>
          </div>
          {description && (
            <p className="photo-full-description">{description}</p>
          )}
          {images.length > 1 && (
            <div className="photo-viewer-thumbnails">
              {images.map((src, i) => (
                <Button
                  key={i}
                  variant={current === i ? "default" : "outline"}
                  aria-label={`전체 사진 ${i + 1} 선택`}
                  onClick={() => setSelected(i)}
                >
                  {src ? (
                    <Shown
                      src={src}
                      alt={`사진 ${i + 1} 썸네일`}
                      mask={masks?.[i]}
                      art={art}
                    />
                  ) : (
                    i + 1
                  )}
                </Button>
              ))}
            </div>
          )}
          <DialogClose
            render={
              <Button
                variant="ghost"
                size="icon"
                className="photo-viewer-close"
              />
            }
            aria-label="사진 확대 보기 닫기"
          >
            <X />
          </DialogClose>
        </DialogContent>
      </Dialog>
    </>
  )
}
