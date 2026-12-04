import { expect, test } from "vitest"
import { ApiError, shouldReload } from "../src/api/errors"

const err = (code: string) =>
  new ApiError({
    status: 409,
    code,
    title: "",
    detail: "",
  } as ConstructorParameters<typeof ApiError>[0])

// F-17: 다른 기기에서 이미 맞아요로 답한 하자에 옛 화면이 이견·보류를 보내면(ACK_FINAL) 다시 불러와요
test("ACK_FINAL도 화면을 다시 불러오는 충돌이에요", () => {
  expect(shouldReload(err("ACK_FINAL"))).toBe(true)
  expect(shouldReload(err("VERSION_CONFLICT"))).toBe(true)
  expect(shouldReload(err("INVALID_STATE"))).toBe(true)
  expect(shouldReload(err("DUPLICATE_PAYMENT"))).toBe(false)
  expect(shouldReload(new Error("x"))).toBe(false)
})
