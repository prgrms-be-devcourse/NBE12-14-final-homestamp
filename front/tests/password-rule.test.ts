import { describe, expect, it } from "vitest"
import { validPassword } from "../src/api/auth"

describe("비밀번호 규칙(06 0-1 password.rule)", () => {
  it("UTF-8 72바이트까지만 받아요", () => {
    expect(validPassword("가".repeat(23) + "a12")).toBe(true) // 72바이트
    expect(validPassword("가".repeat(23) + "a123")).toBe(false) // 73바이트
    expect(validPassword("12345678")).toBe(false)
  })
})
