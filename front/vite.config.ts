import path from "node:path"
import tailwindcss from "@tailwindcss/vite"
import react from "@vitejs/plugin-react"
import { defineConfig, type Plugin } from "vite"

// 본문 글꼴 Gothic A1은 글자 칸이 위 0.798em·아래 0.202em인데 한글 획은 그보다 0.07em쯤 위에 그려져서,
// 버튼·탭·꼬리표처럼 상자 가운데에 놓은 글자가 1~1.5px 떠 보였어요. fontsource의 @font-face에
// 위아래 비율만 다시 적어(합은 100% 그대로라 줄 높이·상자 크기는 바뀌지 않음) 한글 획이 칸 가운데에 오게 해요
const gothicA1Metrics: Plugin = {
  name: "gothic-a1-metrics",
  transform(code, id) {
    if (!/\.css($|\?)/.test(id) || !code.includes("Gothic A1")) return
    return code.replace(/@font-face\s*\{[^}]*\}/g, (face) =>
      face.includes("Gothic A1") && !face.includes("ascent-override")
        ? face.replace(/\}$/, ";ascent-override:86.7%;descent-override:13.3%}")
        : face,
    )
  },
}

export default defineConfig({
  plugins: [react(), tailwindcss(), gothicA1Metrics],
  resolve: {
    alias: {
      "@": path.resolve(__dirname, "./src"),
    },
  },
  // 로컬 개발: 화면이 /api를 부르면 백엔드(bootRun, 8080)로 넘긴다. 운영은 nginx가 같은 일을 한다(04 3-2)
  server: {
    proxy: {
      "/api": "http://localhost:8080",
    },
  },
})
