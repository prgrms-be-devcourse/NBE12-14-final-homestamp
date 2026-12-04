// 사진 제출 전 개인정보 확인의 이름·문구·확인(06 PHO-4a, F-3). 화면은 components/common/photo-privacy-check
export const PHOTO_PRIVACY_FIELD = "photoPrivacyChecked"
export const PHOTO_PRIVACY_QUESTION =
  "이름·주소·얼굴·신분증이 보이지 않나요? 다른 사람의 얼굴이나 연락처도요."
export const PHOTO_PRIVACY_MESSAGE =
  "사진에 개인정보가 보이지 않는지 확인하고 체크해 주세요."

// 창 안에 체크하지 않은 사진 개인정보 확인이 있나
export const photoPrivacyPending = (root: ParentNode | null | undefined) =>
  Boolean(
    root?.querySelector(`input[name="${PHOTO_PRIVACY_FIELD}"]:not(:checked)`),
  )
