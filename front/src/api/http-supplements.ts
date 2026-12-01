// 보충 한 번의 서버 모양(06 4-6 defect·payments[], 4-7 items[]의 supplements, #728). 점검 항목·하자·지불이 같아요
export interface ServerSupplement {
  side: "TENANT" | "LANDLORD"
  // 덧붙인 설명. 사진만 보충했으면 null
  description: string | null
  createdAt: string
}

// 서버 보충 목록 → 화면 보충(SupplementNotes). 사진은 기록 사진 묶음에 함께 보여서 따로 세지 않아요
export const supplementsOf = (list?: readonly ServerSupplement[] | null) =>
  (list ?? []).map((s) => ({
    text: s.description ?? "",
    photos: 0,
    at: s.createdAt,
  }))
