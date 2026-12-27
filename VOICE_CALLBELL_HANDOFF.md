# 보이스콜벨 (`VoiceCallBell`) 인수인계 문서 (`VOICE_CALLBELL_HANDOFF.md`)

> 최종 갱신: 2026-12-27 | 현재 빌드 버전: **`v0.2-fix-loop`** (`versionCode = 2`)  
> 로컬 저장소: `D:\Calling Voice Button`  
> 원격 저장소: `https://github.com/cook595200-code/Calling-Voice-Test.git` (브랜치: `main`)

---

## 1. 이번 세션 완료 항목 (`v0.2-fix-loop`)

### (1) "예, 말씀하세요" 무한 루프 버그 근본 해결
- **기존 문제 원인 (`app/src/main/java/com/experiment/callingvoicetest/MainActivity.kt`)**:
  1. `triggerWakeUp()`에 호출어 감지기 잠금(Lock)과 `IDLE` 상태 검증이 없어, 중복 콜백이나 잔향으로 호출이 재실행됨.
  2. 파괴된 이전 `SpeechRecognizer`의 지연된 `onError`/`onResults` 콜백을 거르는 세션 토큰이 없어 새 상태를 덮어씀.
  3. TTS 완료 직후 대기 시간 없이 STT를 바로 생성해 `ERROR_RECOGNIZER_BUSY(8)`/`ERROR_CLIENT(5)`가 발생 → 즉시 `IDLE`로 초기화되어 호출어 루프 반복.
  4. `startContinuousListeningDelayed()`에서 `handler.removeCallbacksAndMessages(null)`로 모든 예약 작업을 지워 TTS·워치독 흐름이 끊김.
  5. 2026-11-26 로컬 편집 중 `MainActivity.kt`가 UTF-8 BOM + CP949 깨짐(1,651건) 및 중괄호 누락으로 컴파일 불가 상태였음.
- **해결 구조 (`VoiceSessionController.kt` + `MainActivity.kt` 전면 복구/리팩토링)**:
  - 명시적 상태 머신: `IDLE` → `WAKING_UP`("예, 말씀하세요" 1회 출력 + 호출 감지기 잠금 ON) → `350ms 에코 안정화` → `LISTENING`(주문 녹음·인식, 호출 잠금 유지) → `PROCESSING`(로컬 로그 저장 → 로컬 1차 매칭 → 미매칭 시 외부 AI Fallback) → `CLARIFYING_CHOICE` / `CONFIRMING_ORDER` → `COMPLETING_ORDER` → `IDLE`(1500ms 쿨다운 후 잠금 해제).
  - `recognitionSessionId` 세대 토큰으로 이전 STT 인스턴스의 지연 콜백 100% 무시.
  - `ERROR_RECOGNIZER_BUSY`/`ERROR_CLIENT` 발생 시 즉시 포기하지 않고 짧은 백오프 재시도(최대 2회), 무응답 시 최대 2회 재시도 후 안전하게 `IDLE` 복귀.

### (2) 2단계: 로컬 우선 저장 + 매장 전용 JSON 사전 (외부 AI 호출 0건)
- **로컬 로그 저장 (`LocalVoiceLogger.kt`)**:
  - 저장 경로(태블릿 앱 내부 저장소): `filesDir/voice_logs/`
    - `audio/order_<테이블>_<시각>.wav` (STT `onBufferReceived` PCM 16kHz 16-bit mono WAV, 최근 200개 자동 관리)
    - `transcripts/YYYY-MM-DD.jsonl` (모든 발화 원문, 오디오 경로, 매칭 단계, 외부 AI 사용 여부)
    - `fallback_failures/unmatched_YYYY-MM-DD.jsonl` (로컬 미매칭 발화 및 AI Fallback 결과 학습용 로그)
- **매장 전용 JSON 사전 (`app/src/main/assets/store_menu_dictionary.json` + `StoreMenuJsonDictionary.kt`)**:
  - 필수 메뉴 및 고소음 오인식 발음 완비: `꼬들살(고들살/꼬들쌀)`, `양념뽈살(뽈살/볼살/뻘살)`, `관자살(관자/관자쌀)`, `항정살(한정살)`, `삼겹살(삼겹쌀)`, `목살(목쌀)`, `생갈비(생갈삐)`, `양념갈비(갈삐)`, `모둠(모듬/모덤)`, `소주(쐬주/소쥬)`, `맥주(맥쥬)`, `불판 교체(불판 바까줘/가라줘)`, `된장국(된장꾹/된장찌게)`, `물티슈(물티수/물티쉬)` 등.
  - `MenuDictionary.kt`, `LocalVoiceRule.kt`, `DatabaseHelper.kt`(DB v4 비파괴 마이그레이션)에도 누락 메뉴(`양념뽈살`, `관자살`, `생갈비`, `양념갈비`) 동기화 완료.

### (3) 3단계: 외부 AI Fallback (`AiFallbackClient.kt`)
- 로컬 JSON 사전 + 110+ 로컬 규칙 + SQLite 학습 DB 모두 실패한 복합 질문에만 동작.
- API 키/엔드포인트는 코드에 절대 넣지 않고 `SharedPreferences`(`ai_fallback_endpoint`, `ai_fallback_api_key`, `ai_fallback_model`) 설정 시에만 호출.
- 미설정/오프라인 상태에서도 크래시 없이 친절한 안내 멘트 출력 + 메인 PC 알림 + `fallback_failures/` 로그 기록.

### (4) 태블릿 빌드 버전 표시 & Git 형상관리 정리
- `activity_main.xml` 우측 하단에 `tvBuildVersion` (`v0.2-fix-loop`) 추가 (`app/build.gradle`: `versionCode 2`, `versionName "0.2-fix-loop"`).
- `.gitignore` 신설: `.env`, `local.properties`, `*.wav`, `voice_logs/`, `.gradle/`, `app/build/`, `__pycache__/`, `.idea/`, `*.apk`, 키스토어 파일 Git 추적 차단.
- 백업 브랜치 2개 보존:
  - `backup/origin-main-dbde6a9` (기존 GitHub `origin/main` 원본)
  - `backup/pre-fix-working-tree-20261227` (수정 전 로컬 작업 파일 스냅샷)
- 단위 테스트(`VoiceScriptEngineTest`, `VoiceLoopAndDictionaryTest`) 및 디버그 APK(`app/build/outputs/apk/debug/app-debug.apk`) 빌드 검증 완료.

---

## 2. 태블릿 설치 및 실기기 테스트 순서 (3단계)

1. **USB 케이블 연결**: 태블릿을 PC에 USB 케이블로 연결하고, 태블릿 화면에 `USB 디버깅 허용` 창이 뜨면 **[허용]**을 누릅니다.
2. **원클릭 설치 실행**: `D:\Calling Voice Button\태블릿_앱_원클릭_설치.bat` 파일을 더블클릭합니다. (이미 최신 `v0.2-fix-loop` APK가 빌드되어 있어 10초 내외로 덮어쓰기 설치 및 자동 실행됩니다.)
3. **구버전 구분 및 동작 확인**:
   - 앱 화면 **우측 하단에 `v0.2-fix-loop`** 글씨가 보이면 최신 버전 설치 성공입니다.
   - `"사장님"` 호출 → `"예, 말씀하세요"` 1회 출력 후 중앙 버튼이 **`주문 듣는 중`**으로 바뀌는지, 이어서 `"꼬들살 2인분, 양념뽈살 1인분, 불판 교체"`를 말했을 때 바로 재확인 응답이 나오는지 테스트합니다.
   - (참고) PC 수신기 실행: `D:\Calling Voice Button\run_pc_receiver.bat` 실행 후 우측 상단 IP:8888을 태블릿 좌측 상단 `테이블 번호` 설정에 입력합니다.

---

## 3. 남은 과제 (다음 세션 진행 예정)

1. **실매장 고소음 실기기 테스트 피드백 반영**: 태블릿 설치 후 `filesDir/voice_logs/fallback_failures/` 로그를 추출(`adb shell run-as com.experiment.callingvoicetest ls files/voice_logs/fallback_failures`)하여 실제 오인식 발음을 `store_menu_dictionary.json`에 추가.
2. **외부 AI Fallback 설정 UI (선택)**: 필요 시 `dialog_table_config.xml`에 외부 AI 엔드포인트/키 입력란 또는 PC 중계(PC Receiver 경유 AI 호출) 구조 연결.
3. **오디오 녹음 강화 (선택)**: 특정 태블릿 STT 엔진이 `onBufferReceived` PCM을 제공하지 않을 경우, 필요 시 `LISTENING` 구간 전용 경량 오디오 기록 옵션 검토.

---

## 4. 다음 세션 시작용 한 줄 명령어

```text
D:\Calling Voice Button\VOICE_CALLBELL_HANDOFF.md 를 먼저 읽고, 태블릿 실기기 테스트 결과 반영과 다음 과제 작업을 이어서 진행해 줘.
```
