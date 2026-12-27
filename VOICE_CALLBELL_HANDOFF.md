# 보이스콜벨 (`VoiceCallBell`) 인수인계 문서 (`VOICE_CALLBELL_HANDOFF.md`)

> 최종 갱신: 2026-12-28 | 현재 빌드 버전: **`v0.5-smart-hybrid`** (`versionCode = 5`)  
> 로컬 저장소: `D:\Calling Voice Button`  
> 원격 저장소: `https://github.com/cook595200-code/Calling-Voice-Test.git` (`main` 브랜치)  
> 결과물 APK: `D:\결과물\보이스콜벨_v0.5-smart-hybrid.apk`

---

## 1. `v0.5-smart-hybrid` 핵심 고도화 내역

### (1) 원샷(One-Shot) 복합 발화 처리 (뒷말 잘림 원천 해결)
- **기존 문제 (`v0.4`)**: `onPartialResults`에서 `"사장님"`이 스치자마자 리스너를 즉시 끊고 `"네, 말씀하세요"`로 넘어가 `"사장님 물티슈 주세요"`의 뒷말이 잘림.
- **해결 구조 (`VoiceSessionController.kt`, `MainActivity.kt`)**:
  - `SLEEP` 중 부분인식에 호출어가 감지되어도 리스너를 즉시 끊지 않고 `WakeDetectedKeepListening`을 반환, `950ms` 발화 정산 타이머(`armOneShotSettleTimer`) + `onResults`로 문장 전체를 끝까지 수집.
  - **호출어 + 주문 키워드 동시 포함** (예: `"사장님 물티슈 주세요"`, `"여기 소주 한 병 더 줘"`): `"네, 말씀하세요"`를 건너뛰고 즉시 매칭 → **`"네, 물티슈 1개 확인했습니다."`** / **`"네, 소주 1병 확인했습니다."`** 한 번에 응답 + PC 주문 전송 후 `SLEEP` 복귀.
  - **호출어 단독** (예: `"사장님~"`, `"여기요!"`): 기존대로 `"네, 말씀하세요"` 출력 → `UtteranceProgressListener.onDone` + `300ms` 딜레이 뒤 `ACTIVE_LISTENING` (**무음 5초 자동 대기 전환**) 진입.

### (2) 2단계 하이브리드 매칭 (로컬 퍼지 매칭 + Gemini Flash 경량 AI Fallback)
- **1단계 — 0원 로컬 스마트 추출 (`LocalPhrase100Matcher.kt`)**:
  - 불용어/구어체 어미(`"아이고"`, `"먹고"`, `"가자"`, `"좀"`, `"더"`, `"주세요"`, `"갖다줘"`, `"하나요"` 등) 제거 정규화.
  - **긴 단어 우선 매칭(Longest-Match First)**: `"물티슈"`, `"물냉면"`이 짧은 `"물"`로 오매칭되지 않도록 길이 내림차순 + 범위 점유 보장.
  - **한글 자모 분해 + Levenshtein 퍼지 매칭**: `"물티시"`, `"된장지개"`, `"물티수"`, `"소쥬"`, `"고들쌀"`, `"된장꾹"` 등 뭉개진 발음도 0.1초 내 로컬 복원.
- **2단계 — 경량 클라우드 AI Fallback (`CloudAiFallbackClient.kt` / `GeminiCloudAiFallbackClient`)**:
  - 1단계 로컬 미매칭 문장만 Gemini 2.0 Flash JSON(`{품목, 수량, 요청사항, 짧은확인멘트}`)으로 해석.
  - **API 키 설정 위치 (Git 제외 보호)**: 프로젝트 루트 `D:\Calling Voice Button\.env` (또는 `local.properties`)에 `GEMINI_API_KEY=여기에_키_입력` 1줄을 넣고 다시 빌드하면 자동 활성화됨. (키 미설정 시에도 크래시 없이 최유사 후보 재확인 또는 정중한 안내 + `filesDir/voice_logs/fallback_failures/` 학습 로그 기록)

### (3) 오프라인 상시 호출 엔진 (`WakeWordEngine.kt`) 교체 슬롯
- `WakeWordEngine` 추상 인터페이스 + `SherpaOnnxKwsWakeWordEngine` (`AudioRecord` 16kHz 연속 스트리밍) 슬롯 + `WakeWordEngineSelector` 구현 완료.
- 현재 빌드에서는 네이티브 AAR/모델 미포함으로 APK 경량(~5.9MB) 및 무중단 빌드를 유지하며 `AndroidSpeechWakeWordEngine`(인스턴스 재사용 + 원샷 부분인식)으로 자동 동작.
- 향후 `app/libs/sherpa-onnx-*.aar` + `app/src/main/assets/sherpa_kws/`(`keywords.txt`, `tokens.txt`, `*.onnx`)만 배치하면 구조 수정 없이 즉시 오프라인 0ms 스트리밍 엔진으로 전환됨.

### (4) 화면 중앙 대형 해석 HUD 및 안전장치 유지
- 화면 중앙에 **`[방금 들은 원문]`** 과 **`[해석 결과: 품목 / 수량 / 로컬(정확·퍼지) or AI]`** 대형 표시 카드 추가.
- 상단 **`🛑 강제 정지 (OFF)`** 물리 스위치(0.1초 즉시 전면 차단), 하단 마이크 상태 배지(`🟢/🟡/🔵/🔴/⚫`) + 5줄 실시간 로그, 우측 하단 **`v0.5-smart-hybrid`** 표시 유지.

---

## 2. 다음 세션 시작용 한 줄 명령어

```text
D:\Calling Voice Button\VOICE_CALLBELL_HANDOFF.md 를 먼저 읽고, v0.5-smart-hybrid 실기기 테스트 결과 반영(또는 .env Gemini API 키 연동 / Sherpa-ONNX KWS 모델 탑재)을 이어서 진행해 줘.
```
