import { describe, expect, it } from "vitest"
import { endpoints } from "../src/api/endpoints"
import { regionName, skippedSigungu, steppedRegion } from "../src/lib/region"

// 법정동 찾기·단계 선택의 서버 규칙(앞부분 맞춤, VALIDATION_FAILED)은 백엔드 테스트가 봐요(#711).
// 여기서는 화면이 하는 일(주소 만들기, 세종 건너뛰기, 단계 선택 결과)만 봐요
describe("법정동 고르기(06 4-3, decisions 2026-11-13·2026-11-24)", () => {
  it("HTTP 주소: parent가 없을 때만 시·도, 빈 글자도 그대로 보내 서버가 막게 해요", () => {
    expect(endpoints.regions()).toBe("/api/regions")
    expect(endpoints.regions("")).toBe("/api/regions?parent=")
    expect(endpoints.regions("11")).toBe("/api/regions?parent=11")
  })
  it("세종은 이름 없는 시·군·구 한 칸을 주고, 화면은 그 칸을 저절로 골라요", () => {
    const sigungus = [{ code: "36110", name: null }]
    const skip = skippedSigungu(sigungus)
    expect(skip).toEqual({ code: "36110", name: null })
    expect(
      skippedSigungu([
        { code: "11110", name: "종로구" },
        { code: "11440", name: "마포구" },
      ]),
    ).toBeUndefined()

    const picked = steppedRegion(
      { code: "36", name: "세종특별자치시" },
      skip!,
      { code: "3611010100", name: "반곡동" },
    )
    expect(picked).toEqual({
      code: "3611010100",
      sido: "세종특별자치시",
      sigungu: null,
      dong: "반곡동",
    })
    expect(regionName(picked!)).toBe("세종특별자치시 반곡동")
  })
  it("단계 선택으로 고른 서울 주소는 찾기 결과와 같은 모양이에요", () => {
    expect(
      steppedRegion(
        { code: "11", name: "서울특별시" },
        { code: "11110", name: "종로구" },
        { code: "1111010100", name: "청운동" },
      ),
    ).toEqual({
      code: "1111010100",
      sido: "서울특별시",
      sigungu: "종로구",
      dong: "청운동",
    })
  })
})
