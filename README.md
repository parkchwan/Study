# Drive 시각자료 색인 (Drive Visual Index)

Google Drive의 **특정 폴더**를 지정하면, 그 폴더(하위 폴더 포함) 안의 모든 문서에서
**그림 · 표 · 플로우차트 · 차트 · 다이어그램 · 사진 · 스크린샷**을 찾아 색인하고,
검색 결과를 누르면 해당 **페이지를 2초 안에(보통 0.1초 이내)** 띄워 주는 웹 앱입니다.

## ⚡ 가장 쉬운 시작 (Google Cloud 설정 불필요)
1. **PC용 Google Drive** 설치·로그인: https://www.google.com/drive/download/
   → 탐색기에 `G:\내 드라이브` 같은 드라이브가 생깁니다.
2. Python 3.10+ 설치 (Windows: "Add Python to PATH" 체크)
3. 이 저장소를 받아서(초록색 **Code → Download ZIP** 후 압축 해제) **`start.bat` 더블클릭** (Mac: `start.sh`)
4. 메모장이 열리면 `GEMINI_API_KEY=` 뒤에 키 붙여넣고 저장 → 창 닫기
   (키 발급: https://aistudio.google.com/apikey , 선택으로 `OPENAI_API_KEY`도)
5. 브라우저가 열리면 폴더 칸에 **PC 경로**를 입력 (예: `G:\내 드라이브\건축시공기술사`) → **색인 시작**

> 로컬 모드에서는 PDF·이미지·Office 파일을 처리합니다. Google 문서/슬라이드 원본(.gdoc/.gslides)은
> 동기화 폴더에 바로가기로만 존재하므로, 필요하면 PDF로 저장해 두거나 아래 "Drive API 모드"를 쓰세요.

## ☁ 드라이브 방식: NAS 없이 태블릿에서 보기 (권장)
태블릿 앱이 **구글 로그인(드라이브 읽기 전용)**으로 내 드라이브에서 직접 데이터를 읽습니다. NAS·Tailscale이 필요 없습니다.
- 앱 화면(교재 내용 없음)은 무료 호스팅(Netlify 등)에 두고, 데이터는 내 드라이브의 `_drive_index_site` 에 둡니다
- PC `.env`: `EXPORT_DIR=G:\내 드라이브\_drive_index_site` → 색인·내보내기 결과가 G: 에 저장되고 구글 드라이브 프로그램이 올림
  - 원본 PDF는 복사하지 않음: 앱이 드라이브의 원본에서 **필요한 쪽만** 받아 보여 줌
  - 학습앱용 내보내기(책별 JSONL·그림 조각)는 `DEFAULT_FOLDER\_drive_index_export` 에 바로 씀
- 매일 밤 답안 골격 생성: PC가 맡음 → `register_nightly.bat` 을 한 번 실행 (매일 01:00, 절전 중이면 깨워서)
  - 지금 바로 돌려 보기: `nightly.bat` 더블클릭. 결과·로그는 드라이브 `gemini/_nas_status/`
- 앱 만들기: `python -m app.driveapp drive-app` → `drive-app` 폴더를 https://app.netlify.com/drop 에 끌어다 놓기
- 구글 클라우드 설정(처음 한 번): 프로젝트 → Google Drive API 사용 → OAuth 동의 화면(외부, 테스트 사용자에 내 계정)
  → OAuth 클라이언트 ID(웹 애플리케이션, 승인된 자바스크립트 원본 = 호스팅 주소) → 앱 첫 화면에 클라이언트 ID 입력
- 로그인 열쇠는 1시간짜리: 끝나 가면 화면을 누르는 순간 자동으로 새로 받음 (창이 잠깐 깜빡일 수 있음)
- 한 번 본 그림·데이터는 기기에 저장 → 다음부터 바로 뜨고, 인터넷이 끊겨도 받아 둔 것은 보임

## 📱 NAS로 휴대폰에서 24시간 보기 (Synology DS216play 등 Docker 안 되는 NAS)
DS216play는 32비트 ARM·1GB RAM이라 앱을 NAS에서 직접 돌릴 수 없습니다. 대신 **색인은 PC, 보기는 NAS**로 나눕니다.
NAS에는 검색 기능이 들어 있는 정적 웹페이지(`index.html` + `data.json` + 이미지)만 올라가고, 검색은 휴대폰 브라우저가 직접 처리합니다.

1. DSM **패키지 센터 → Web Station** 설치 → `web` 공유폴더가 생깁니다.
2. `web` 안에 `drive-index` 폴더를 만듭니다.
3. PC의 `.env`에 `EXPORT_DIR=\\PCHSNAS\web\drive-index` 추가 (NAS 이름 또는 IP)
   - 탐색기 주소창에 `\\PCHSNAS\web`을 입력해 열리는지 먼저 확인하세요.
4. PC에서 색인 → 끝나면 **자동으로 NAS에 내보내짐** (수동: 화면의 **NAS로 내보내기** 버튼, 또는 `python -m app.export`)
5. 휴대폰/태블릿에서 `http://NAS-IP/drive-index/` 접속 → 크롬 메뉴 **홈 화면에 추가**하면 앱처럼 사용
6. **(필수) 태블릿에서 의미 검색 켜기:** 화면 위 **🔑 키 입력** → Gemini API 키 붙여넣기.
   키는 그 태블릿 브라우저에만 저장되고 NAS 파일에는 들어가지 않습니다. 기기마다 한 번씩 입력하세요.
   (키 없이도 글자·동의어 검색은 되지만, '뜻이 비슷한 결과'는 키가 있어야 나옵니다)
7. 밖에서 보려면 NAS와 휴대폰에 **Tailscale** 설치(패키지 센터 또는 tailscale.com에서 DSM용 패키지) → 포트 개방 없이 안전하게 접속

> 바뀐 이미지만 NAS로 복사하므로 재내보내기는 빠릅니다. 보기 전용 사이트에는 로그인 기능이 없으니
> 공유기 포트포워딩으로 인터넷에 직접 열지 말고 Tailscale로만 외부 접속하세요.

## 🔗 학습 앱 연동 (검색 API · 드라이브 내보내기 · 야간 답안 골격)
- PC가 NAS의 `drive-index/api/` 에 다음을 만들어 둠 (바뀐 쪽만):
  - 1200px 페이지 이미지
  - 그림·표 조각 (800px, JPEG 70)
  - 책별 JSONL
- NAS는 다음 두 가지를 맡음:
  - 검색 API: `http://192.168.0.250:8765/drive-index/api/search?q=…&k=8`
  - 매일 01:00 작업: 드라이브 업로드(rclone)와 답안 골격 생성
- 설치 방법: [`nas/README.md`](nas/README.md)
- 끄려면 PC `.env` 에 `API_EXPORT=off`

## 📖 보기 화면
- 그림을 화면 가득 표시, 위쪽 막대 **← 이전 / 다음 →**, 그림 양옆 큰 **‹ ›** 버튼, 손가락으로 밀어 넘기기
- **ⓘ**를 누를 때만 AI 설명 표시
- **원본 열기**: NAS에 복사된 원본 PDF가 **그 쪽**으로 바로 열림 (pdf.js 내장, 큰 파일도 필요한 쪽만 받음)

## 🔎 똑똑한 검색
- **띄어쓰기 무시:** `타설속도` = `타설 속도`
- **동의어·영어·외래어·약어:** `타설 스피드`, `타설 speed` → 타설 속도 / `jumbo special pile` → JSP
  (색인이 끝나면 교재 용어로 AI가 동의어 사전을 자동으로 만듦 — 글자만 보내 수십 원 수준)
- **일부 단어만 맞아도:** `타설 적정 속도` → 콘크리트 타설속도 (관련도 순 정렬)
- **의미 검색:** 단어가 하나도 안 겹쳐도 뜻이 비슷하면 찾음 (`벽이 밀려나는 힘` → 측압 그래프). 결과에 "뜻 비슷" 표시
- **깊은 이해(①):** 색인할 때 AI가 페이지마다 요약·핵심 개념·"이 페이지가 답하는 질문"을 정리 → 표현이 달라도 찾음 (ⓘ에서 확인)
- **🎯 AI 정밀 검색(③):** 버튼을 켜면 상위 30개 후보를 AI가 질문의 뜻에 맞게 다시 골라 "AI 추천"으로 표시 (검색 1번에 약 1원, 같은 질문은 재사용)
- 이미 색인된 자료에도 적용: 새 버전에서 **색인 시작**을 한 번 누르면 동의어 사전·의미 검색이 만들어집니다.

## ✍️ 필기 인식
- `HANDWRITING=on`(기본): 손글씨가 있는 페이지는 AI가 **필기 내용을 받아 적어** 검색됩니다 (종류 필터 "필기").
- 태블릿 필기 PDF의 **펜 필기 주석**은 무료로 감지하고, **메모 주석의 글자**는 AI 없이 검색됩니다.
- 스캔한 손글씨 노트도 그림으로 감지돼 AI로 전송 → 받아 적기.
- 작은 글씨가 안 읽히면 `HANDWRITING_IMAGE_PX=1600`으로 올리세요 (비용 약간 증가). 끄려면 `HANDWRITING=off`.
- StarNote·삼성 노트 등은 앱에서 **PDF로 내보낸 파일**만 읽을 수 있습니다.

## 지원 파일
- PDF, 이미지(PNG/JPG/GIF/WebP 등)
- Google 문서 / 슬라이드 / 스프레드시트 / 드로잉 (PDF로 내보내 처리)
- 업로드된 Word·PowerPoint·Excel (LibreOffice가 설치돼 있으면 PDF로 변환)

## 크레딧 최소화 구조 (Gemini + ChatGPT 함께 사용)
| 단계 | 하는 일 | 비용 |
|---|---|---|
| 1. 로컬 분석 | PyMuPDF로 이미지·벡터도형·표 감지, “그림 3.”, “Table 2” 같은 캡션 추출 | **0원** |
| 2. 필터링 | 그림/표/도형이 없는 텍스트 페이지는 AI에 보내지 않음 | 호출 자체를 줄임 |
| 3. Gemini 우선 | 시각자료 페이지만 768px JPEG로 줄여 **Gemini Flash-Lite**(가장 저렴)에 분석 요청 | 매우 저렴 |
| 4. ChatGPT 폴백 | Gemini가 한도초과(429)/오류면 자동으로 **OpenAI(gpt-4.1-nano, low detail)** 로 전환 | 저렴 |
| 5. 캐시 | 같은 이미지는 해시로 캐시 → 다시 묻지 않음 | 재색인 0원 |
| 6. 증분 색인 | Drive의 md5/수정시각이 같으면 다운로드·분석 모두 생략 | 재색인 0원 |
| 7. 예산 상한 | `VISION_MAX_CALLS`로 1회 색인당 AI 호출 수 제한 | 폭주 방지 |

`VISION_PROVIDER=none`으로 두면 AI 없이 로컬 분석만으로도 동작합니다(완전 무료, 정확도는 낮음).

## 2초 이내 표시 비결
- 색인할 때 페이지를 **WebP로 미리 렌더링**해 저장 (요청 시 변환 없음)
- 검색은 로컬 SQLite → 수 ms
- 카드에 마우스를 올리면 전체 페이지를 **미리 받아두고**, 클릭 시 썸네일 → 고해상도 순으로 즉시 표시
- 이미지에 1년 캐시 헤더 → 다시 열 때 네트워크 없이 표시
- 뷰어에 실제 표시 시간이 나옵니다 (테스트 환경 측정: 0.01초)

## 설치 & 실행
```bash
python3 -m venv .venv && . .venv/bin/activate
pip install -r requirements.txt
cp .env.example .env      # 키 입력
uvicorn app.main:app --host 0.0.0.0 --port 8000
```
브라우저에서 http://localhost:8000 → 폴더 URL 붙여넣기 → **색인 시작**.
진행 중에도 결과가 점점 채워지고, 상단에 Gemini/OpenAI/캐시 호출 수가 표시됩니다.

### 1) (Drive API 모드) Google Drive 인증 — 폴더 URL로 색인할 때만 필요
- **서비스 계정(권장)**: Google Cloud 콘솔 → Drive API 사용 설정 → 서비스 계정 생성 → JSON 키를
  `service_account.json`으로 저장 → 색인할 Drive 폴더를 서비스 계정 이메일(`...@...iam.gserviceaccount.com`)과 **공유**(뷰어 권한).
- **OAuth**: OAuth 클라이언트(데스크톱 앱) JSON을 `credentials.json`으로 저장하고 `.env`에
  `GOOGLE_OAUTH_CLIENT_FILE=credentials.json` 설정 → 첫 실행 시 브라우저 로그인.

### 2) AI 키
- Gemini: https://aistudio.google.com/apikey → `GEMINI_API_KEY`
- OpenAI: https://platform.openai.com/api-keys → `OPENAI_API_KEY`
- 둘 중 하나만 있어도 됩니다. 모델명은 `GEMINI_MODEL`, `OPENAI_MODEL`로 바꿀 수 있습니다.

## 구조
```
app/
  main.py      FastAPI 서버 (API + 정적 이미지)
  drive.py     Drive 폴더 재귀 탐색, 다운로드/PDF 내보내기
  extract.py   로컬 분석(무료): 렌더링, 표/그림/도형 감지, 캡션 추출
  vision.py    Gemini → OpenAI 라우터, 캐시, 호출 상한
  indexer.py   백그라운드 색인 작업 (증분)
  db.py        SQLite 색인/검색
  export.py    NAS용 보기 전용 정적 사이트 내보내기
  static/index.html  검색·뷰어 화면
tests/test_app.py    Drive/AI 없이 전체 파이프라인 테스트
```

## 테스트
```bash
python -m pytest -q
```
