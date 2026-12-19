# 건축시공기술사 교재 검색 앱 (drive-index) 정리

> 다른 대화에서 이 시스템을 이어서 다룰 때 붙여넣는 참고 문서. 2026-12-03 기준.
> **API 키·비밀번호는 이 문서에 넣지 않음** (Gemini 키는 PC `.env`와 각 기기 브라우저에만 있음).

---

## 1. 한눈에 보기

교재 PDF(구글 드라이브 `건축시공기술사` 폴더)를 PC가 분석해서 그림·표·필기·본문을 검색할 수 있게 만들고,
태블릿 앱이 **구글 드라이브에서 직접** 읽어 보여 줌. **NAS는 더 이상 쓰지 않음** (2026-11-29 드라이브 방식으로 전환, NAS는 초기화됨).

```
[교재 PDF] 구글 드라이브 '건축시공기술사' (PC에서는 G:\내 드라이브\건축시공기술사)
     │  PC 앱(start.bat)이 색인: 페이지 그림·AI 분석·요약·의미 벡터
     ▼
[PC 내보내기] ──► G:\내 드라이브\_drive_index_site      (보기 앱 데이터: data.json·그림)
             ──► G:\내 드라이브\건축시공기술사\_drive_index_export (학습실용: 책별 JSONL·그림 조각)
             ──► PC 안 data\api                         (밤 골격 생성용 색인·1200px 페이지)
     │  구글 드라이브 프로그램이 자동 업로드
     ▼
[태블릿 앱] https://grand-biscochitos-eba419.netlify.app  (구글 로그인 → 드라이브 읽기 전용)
[밤 01:00] PC 작업 스케줄러 → 답안 골격 생성 → gemini/out/골격_NNN회.json
[학습실]   claude.ai 아티팩트 '건축시공기술사 학습실' (https://claude.ai/artifact/LPzwrBioHETHT9rZzqRREy)
```

### 현재 규모
| 항목 | 값 |
|---|---|
| 색인한 파일 | 27개 |
| 페이지 | 11,825쪽 |
| 항목 | 27,510개 (그림 1,665 · 표 6,733 · 플로우차트 3,329 · 차트 886 · 다이어그램 7,415 · 사진 3,506 · 필기 3,325 · 본문 640) |
| 답안 골격 | 543문제 전부 완료 (120~140회, 2026-11-28) |

---

## 2. 구성 요소와 위치

### PC
| 무엇 | 위치·방법 |
|---|---|
| 앱 폴더 | `start.bat`이 있는 폴더 (ZIP을 푼 `drive-index` 폴더) |
| 실행 | `start.bat` 더블클릭 → 브라우저 `http://localhost:8000` |
| 설정 파일 | 앱 폴더의 `.env` |
| 밤 작업 | `register_nightly.bat` 한 번 실행 → 작업 스케줄러 `drive-index nightly` (매일 01:00, 절전 중이면 깨움) |
| 밤 작업 지금 돌리기 | `nightly.bat` 더블클릭 |
| 밤 작업 로그 | 앱 폴더 `data\skeleton\nightly.log` (드라이브 `gemini\_nas_status\`에도 올라감) |

`.env` 핵심 줄:
```
EXPORT_DIR=G:\내 드라이브\_drive_index_site
DEFAULT_FOLDER=G:\내 드라이브\건축시공기술사
GEMINI_API_KEY=(본인 키 — 채팅에 붙여넣지 말 것)
```
- `EXPORT_DIR`에 '내 드라이브'가 들어 있으면 자동으로 드라이브 방식 (`SITE_MODE=drive`로 고정 가능)
- `.env`를 바꾸면 **start.bat 창을 닫고 다시 실행**해야 적용됨
- 모든 책의 **모든 쪽**을 그림으로 따로 저장 (기본 `FULL_PAGE_DIRS=*`, n 버전부터). 그림 있는 쪽만 저장하려면 `FULL_PAGE_DIRS=기출문제 및 서브노트`

### 구글 드라이브 폴더 (ID)
| 폴더 | 용도 | ID |
|---|---|---|
| `건축시공기술사` | 교재 원본 (색인 대상) | `178vCuhgR0QAgZGpYFFdYbiSqRSBUcFl9` |
| `_drive_index_site` (내 드라이브 바로 아래) | 태블릿 앱 데이터 (data.json, text.json, thesaurus.json, embeddings.bin, questions.json, img/pages, img/thumbs) | `1BwIDIso6MEbb1J5NFWL0UwYhj89KoLPc` |
| `건축시공기술사/_drive_index_export` | 학습실용 책별 JSONL | `16_iXVJWf10HFY2m6ahsdU58_Th3YYdlG` |
| └ `figs` | 그림·표 조각 800px | `1hoJF_Su0e2anSxVnfrMLs-YG2PaePs7v` |
| `_답안골격_교재그림/gemini` | 골격 입력 (gem_input.json, prompt.txt, type_1/2.txt, _우선순위.json, _사용자확인*.json) | `140-iMMlb8uuPEAeeix1OuvLoF-5KF7yK` |
| └ `out` | 골격 결과 `골격_NNN회.json` | `17ug_qbFi_RhaYQ3VTl55At6a6dk0HRRZ` |
| └ `_nas_status` | 밤 작업 상태 (last_run.json, nightly.log) — 이름은 예전 그대로 | `1AKquhQFTkwDdv7_Dluco_JcrHNlB6GLa` |
| `2_결과` | 학습실 쪽 결과 | `1lUSW6NgEuZwdOyBqjwku3JMb_DIYlMm8` |
| `_교재페이지` | 학습실 쪽 자체 폴더 | `10F9n1-HRbbj8OnWfef6f9cGc0sxTFKfU` |

### 앱 호스팅 (Netlify)
| 항목 | 값 |
|---|---|
| 주소 | https://grand-biscochitos-eba419.netlify.app |
| 공개 범위 | Public (교재 내용은 없음 — 앱 화면만) |
| 올리는 파일 | 앱 폴더의 `drive-app` 폴더 (12개 파일) |
| 업데이트 방법 | Netlify → 사이트 `grand-biscochitos-eba419` 누르기 → 오른쪽 위 **Drop new files** → `drive-app` 폴더 끌어다 놓기 → **Publish new version** |
| 주의 | 첫 화면 큰 "Drop files to deploy" 칸에 올리면 **새 사이트(새 주소)**가 생김. 관리 화면 안의 미리보기에서는 구글 로그인 안 됨(origin_mismatch) — 진짜 주소 탭에서 쓸 것 |

### 구글 클라우드
| 항목 | 값 |
|---|---|
| 프로젝트 | `drive-index` (ID `drive-index-516123`) |
| 사용 API | Google Drive API |
| OAuth 동의 화면 | 외부 · 테스트 모드 · 테스트 사용자 = 본인 계정 |
| 클라이언트 | "웹 클라이언트 1" (웹 애플리케이션) |
| 승인된 자바스크립트 원본 | `https://grand-biscochitos-eba419.netlify.app` |
| 권한 범위 | `drive.readonly` (읽기만, 고치거나 지우지 않음) |
| 클라이언트 ID 확인 | https://console.cloud.google.com/auth/clients → 웹 클라이언트 1 |

---

## 3. 평소 흐름

1. **교재를 넣거나 바꾼 날**: PC `start.bat` → **색인 시작** → 끝나면 자동 내보내기 (수동: **내보내기** 버튼)
2. 구글 드라이브 프로그램이 G: 의 결과를 올림 (작업 표시줄 드라이브 아이콘이 "최신 버전"이 되면 끝)
3. 태블릿 앱을 다시 열면 새 데이터가 보임
4. 매일 01:00 PC가 깨어나 답안 골격 생성 → 이미 만든 문제(드라이브 out에 `src_check`가 있는 것)는 건너뜀, **새 기출이 gem_input.json에 추가될 때만** 만듦 (한 번에 최대 100문제, `SKEL_MAX`)
5. PC는 **끄지 말고 절전**. 완전히 꺼져 있던 날은 다음에 켤 때 실행

---

## 4. 태블릿 설정 (기기마다 한 번)

1. 크롬에서 아래 주소 열기 (클라이언트 ID를 붙이면 입력 생략됨 — 카톡 '나에게 보내기'로 전달)
   `https://grand-biscochitos-eba419.netlify.app/?cid=<클라이언트ID>`
2. **구글 연결** → 계정 선택 → "확인하지 않은 앱" → **고급 → 이동** → **허용**
3. 🔑 **키 입력**: Gemini API 키 (의미 검색·AI 정밀 검색·사진 검색용, 그 기기에만 저장)
4. **📲 앱으로 설치** (또는 크롬 ⋮ → 홈 화면에 추가) → 다른 앱에서 '공유 → 시각자료 색인' 검색 가능

사용 중:
- 로그인 열쇠는 1시간짜리 → 끝나 가면 **화면을 누르는 순간 자동 갱신** (로그인 창이 잠깐 깜빡일 수 있음)
- 연결이 끊기면 화면 **맨 위 파란 막대 → 구글 연결**, 또는 오른쪽 아래 **☁ → 저장하고 연결**
- 한 번 본 그림·데이터는 기기에 저장 → 다음엔 바로, 인터넷 끊겨도 보임
- 원본 PDF는 드라이브에서 **필요한 부분만** 받아 해당 쪽을 보여 줌
- **원본 열기**: ☁ 설정에서 고름 — 이 앱 안의 PDF 보기(기본) / **빠른PDF 앱**(kr.family.bookfinder, v1.0.6부터) / 링크 직접 입력.
  빠른PDF: 안드로이드 크롬 intent 링크 `intent://open?path=<파일 이름>&page=<쪽>&pages=<전체 쪽수>#Intent;scheme=fastpdf;package=kr.family.bookfinder;S.browser_fallback_url=<앱 안 PDF 보기 주소>;end`
  (앱이 없거나 못 열면 앱 안 PDF 보기로). 지금 보고 있는 쪽으로 엶.
  직접 입력: `{id}` 드라이브 파일 ID, `{page}` 쪽, `{pages}` 전체 쪽수, `{path}` 내 드라이브 기준 경로, `{name}` 파일 이름, `{web}` 앱 안 PDF 보기 주소
- 검색 칸 오른쪽 ✕ = 검색어 한 번에 지우기
- 그림은 **책마다 묶음 파일**(`_drive_index_site/img/packs/` 62개 + `img/packs.json`)에서 필요한 부분만 받음 (2026-12-16, 앱 버전 u).
  느려지면 ☁ 설정 창 맨 아래 줄에서 앱 버전·그림 통계(저장된 것/묶음/개별/실패, 평균·가장 느림)를 확인
- 🎯 **AI 정밀 검색**: 기본 AI는 **Claude Sonnet 5.5** (키 막대의 "정밀 검색 AI"에서 Sonnet/Haiku/Opus/Gemini 중 고름).
  클로드 키(console.anthropic.com, Claude 구독과 별개)는 기기마다 "클로드 키 입력"으로 넣음. 키가 없거나 실패하면 Gemini로 대신 고름.
  후보 40쪽의 요약·그림 제목·**본문 중 검색어 부근**을 AI가 읽고 고름. 입력이 1.5초 멈췄을 때만 부르고, 같은 검색은 다시 부르지 않음.
  의미 검색(임베딩)은 계속 Gemini (클로드에는 임베딩 기능이 없음)

---

## 5. 학습실(claude.ai 아티팩트)과 주고받는 파일

| 파일 (드라이브) | 누가 쓰고 누가 읽나 |
|---|---|
| `gemini/gem_input.json` | 학습실 → 기출 문제 목록 (543문제, 120~140회). 밤 골격 생성 입력, 검색 앱 '오늘의 기출'(최근 21회) |
| `gemini/prompt.txt`, `type_1.txt`, `type_2.txt`, `model.txt` | 학습실 → 골격 프롬프트 (`{{Q}}`, `{{TYPE}}`, `{{REF}}`) |
| `gemini/_우선순위.json` `{"ids":[...]}` | 학습실 → 만들 순서 |
| `gemini/_사용자확인*.json` | 학습실 '검수에 보내기' → ok = 근거 있음으로 침, del = 프롬프트에 '쓰지 말 표현'으로 넣음 |
| `gemini/out/골격_NNN회.json` `{"items":{id:{...}}}` | PC 밤 작업 → 학습실. 학습실이 검수·수정한 내용은 덮어쓰지 않음 |
| `gemini/_nas_status/last_run.json` | PC 밤 작업 상태 (`running`이 true면 학습실 야간 검수가 건너뜀) |
| `_drive_index_export/<책>.jsonl`, `figs/*.jpg` | PC → 학습실 (전체 색인, 그림 조각). 골격의 `src_img`가 `figs/…`를 가리킴 |
| `gemini/_페이지요청.json` → `_drive_index_export/pages/` | 학습실이 특정 쪽 전체 그림 요청 (현재 비어 있음) |

검색 앱 바로 검색 링크: `https://grand-biscochitos-eba419.netlify.app/?q=<검색어>`

---

## 6. 문제 해결 (실제로 겪은 것)

| 증상 | 원인 | 해결 |
|---|---|---|
| 내보내기 실패 `[WinError 64] … \\PCHSNAS\web\drive-index` | `.env`가 예전 NAS 주소 | `EXPORT_DIR=G:\내 드라이브\_drive_index_site`로 고치고 start.bat 다시 실행 |
| 앱에 "데이터를 받지 못했어요 (404)" / "드라이브에 데이터가 아직 없어요" | data.json이 아직 드라이브에 안 올라감 | 드라이브 업로드 끝날 때까지 기다린 뒤 새로고침 |
| 로그인 "액세스 차단됨 … 403 access_denied" | 로그인한 계정이 테스트 사용자에 없음 | 구글 클라우드 → 대상 → 테스트 사용자에 그 계정 추가 |
| 로그인 "400 origin_mismatch" | Netlify 관리 화면 **미리보기**에서 눌렀음 | 실제 주소 탭(Visit app)에서 연결 |
| 특정 책의 페이지가 검은 화면 | PC에서 그 책의 페이지 그림(webp)이 없어짐 (폴더 정리 중 4권: 용어 VOCA 291제, Detil 용어설명 1000(하), Play Book+c 용어의 정석, 머신러닝 기출분석) | m 버전부터 **내보내기 때 자동으로 다시 그림** + 그림이 없으면 원본 PDF에서 바로 그려 보여 줌 |
| 옮긴 책의 '원본 열기'가 안 열림 | 예전 버전이 옮긴 파일 경로를 소문자로 저장 | l 버전부터 내보낼 때 원래 대소문자로 바로잡음 |
| 실행 창(Win+R)에 경로가 `G:\내`까지만 들어감 | 원격 입력에서 띄어쓰기 뒤가 잘림 | 탐색기에서 폴더를 직접 열고 검색칸 사용 |

확인 방법 모음:
- 드라이브 업로드 끝났나: 작업 표시줄 오른쪽 아래 구글 드라이브 아이콘 → "최신 버전"
- 학습실·골격용 페이지 이미지 다 만들었나: 앱 폴더 `data\api\pages` 파일 수 ≈ 11,825
- 밤 골격 결과: 드라이브 `gemini/_nas_status/last_run.json` (`made`, `left`, `stopped`)

---

## 7. 남은 일 / 주의

- [ ] 4권 페이지 그림 복구 확인: m 버전 적용 → 내보내기 → 드라이브 업로드 후 VOCA 574쪽이 열리는지
- [ ] 태블릿 설정 (위 4번) 마무리
- [ ] 학습실의 "교재에서 찾기" 링크를 **새 주소**(`https://grand-biscochitos-eba419.netlify.app/?q=…`)로 바꾸기 — 학습실 대화(연락장 `_연락장.md`)에 전달 필요
- [ ] rclone 연결 해제: https://myaccount.google.com/connections → rclone → 액세스 삭제 (NAS용이었고 이제 불필요)
- NAS: 초기화됨, 이 시스템과 무관. 예전 `web/drive-index`, `drive-index-nas` 폴더가 남아 있으면 지워도 됨
- 저작권 교재이므로 데이터 폴더(`_drive_index_site`)를 링크 공유로 공개하지 말 것 (앱은 본인 구글 로그인으로만 읽음)

---

## 8. 코드

- 저장소: `parkchwan/study`, 브랜치 `ccr-17ad30c8-25s8lj`
- 최신 배포 ZIP: `drive-index-1129-m.zip` (PC 앱 + `drive-app` 폴더)

| 파일 | 역할 |
|---|---|
| `app/indexer.py` | 색인 (옮긴 파일 알아보기, '기출문제 및 서브노트' 폴더는 글 페이지까지 '본문'으로) |
| `app/export.py` | 보기 데이터 내보내기 (드라이브 방식: 원본 복사 안 함, 빠진 페이지 그림 다시 그림) |
| `app/apiexport.py` | 학습실용 JSONL·그림 조각, 골격용 data/api |
| `app/driveapp.py` | `python -m app.driveapp drive-app` → Netlify에 올릴 앱 폴더 만들기 |
| `app/static/drive.js` | 구글 로그인(GIS 토큰), 설정 창, 자동 갱신 |
| `app/static/drive-sw.js` | 서비스 워커: 데이터·그림·원본 PDF를 Drive API로 받아 캐시, Range 부분 받기 |
| `nightly.py`, `nightly.bat`, `register_nightly.bat` | PC 밤 골격 작업 |
| `nas/skeleton.py` | 골격 생성 본체 (PC에서도 그대로 사용) |
| `tests/test_drive_mode.py`, `tests/drive_app_e2e.js` | 드라이브 방식 시험 (가짜 Drive API로 브라우저까지) |

---

## 9. 다른 대화에 붙여넣을 짧은 요약

> 건축시공기술사 교재 검색 앱(drive-index)은 NAS 없이 돌아간다. PC가 교재를 색인해 `G:\내 드라이브\_drive_index_site`(앱 데이터)와 `건축시공기술사/_drive_index_export`(학습실용 JSONL·figs)에 내보내고, 구글 드라이브 프로그램이 올린다. 태블릿 앱은 https://grand-biscochitos-eba419.netlify.app (구글 로그인, drive.readonly)에서 드라이브를 직접 읽는다. 검색 링크는 `?q=검색어`. 매일 01:00 PC 작업 스케줄러가 `gemini/gem_input.json`의 새 문제만 골라 답안 골격을 `gemini/out/골격_NNN회.json`에 만들고 상태를 `gemini/_nas_status/last_run.json`에 남긴다. 현재 543문제(120~140회) 골격 완료, 교재 27개·11,825쪽 색인.

---

## 10. 새 PC로 옮기기

핵심: **앱 폴더를 통째로 복사** (색인 결과 `data`와 설정 `.env`가 그 안에 있음 → 다시 색인·AI 비용 없음).
태블릿 앱·넷리파이·구글 클라우드 설정은 PC와 상관없어서 그대로.

**옛 PC에서**
1. 앱 폴더(`E:\AI 작업\시각자료 색인\drive-index`)의 검은 창(start.bat)을 닫음
2. 폴더를 통째로 외장하드/USB에 복사 (`.venv` 폴더는 빼도 됨 — 새 PC에서 자동으로 다시 만듦). `data`가 커서 시간이 걸림
3. 밤 작업을 썼다면: 작업 스케줄러 → `drive-index nightly` → 사용 안 함 (두 PC가 같이 돌지 않게)

**새 PC에서**
1. **구글 드라이브 프로그램**(Google Drive for desktop) 설치·같은 계정 로그인 → 탐색기에 **G:** 드라이브와 `G:\내 드라이브`가 보이는지 확인
   - 드라이브 글자가 G가 아니거나 폴더 이름이 `My Drive`(영문 윈도우)면 `.env`의 `EXPORT_DIR`, `DEFAULT_FOLDER`를 그 경로로 고침
   - 경로가 옛 PC와 같아야 색인을 다시 안 함 (다르면 파일을 새로 처리 — AI 결과는 저장돼 있어 비용은 거의 없지만 시간이 걸림)
2. **Python 3.10 이상** 설치 (설치 첫 화면에서 "Add python.exe to PATH" 체크)
3. 복사해 온 앱 폴더를 원하는 곳에 둠 (예: 같은 `E:\AI 작업\시각자료 색인\drive-index`)
4. `start.bat` 더블클릭 → 처음엔 프로그램 설치로 몇 분 → 브라우저에 앱이 뜨고 위쪽 숫자(시각자료 페이지 13,025)가 옛 PC와 같으면 성공
   - 검은 창 위쪽에 `내보내는 곳: G:\내 드라이브\_drive_index_site · 방식: drive`가 나오는지 확인
5. **내보내기** 한 번 → 문제없이 끝나면 완료
6. (선택) 새 기출 골격을 밤마다 자동으로 만들려면 `register_nightly.bat` 더블클릭 (아니면 필요할 때 `nightly.bat`)
7. 옛 PC의 앱 폴더는 새 PC가 잘 되는 걸 확인한 뒤 지움
