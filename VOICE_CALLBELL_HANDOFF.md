# 보이스콜벨 (`VoiceCallBell`) 인수인계 문서 (`VOICE_CALLBELL_HANDOFF.md`)

> 최종 갱신: 2026-12-27 | 현재 빌드 버전: **`v0.3-reset-100`** (`versionCode = 3`)  
> 로컬 저장소: `D:\Calling Voice Button`  
> 원격 저장소: `https://github.com/cook595200-code/Calling-Voice-Test.git` (`main` 브랜치)  
> 결과물 APK: `D:\결과물\보이스콜벨_v0.3-reset-100.apk`

---

## 1. `v0.3-reset-100` 전면 개편 내역

### (1) 정지 먹통 근본 원인 해결 + 0.1초 즉시 `[강제 정지 (OFF)]` 물리 스위치
- **기존 문제 원인**:
  - 화면에 음성 인식·TTS를 강제 종료하는 `[강제 정지(OFF)]` 스위치와 마스터 정지 플래그(`STOPPED`) 자체가 없었고, `IDLE` 재시작(`onError → 600ms`)과 `ACTIVE` 무응답 재시도(6.5초 + 재시도 2회 + 경고 TTS)가 맞물려 멈추지 않았음.
- **개편 결과 (`MainActivity.kt`, `VoiceSessionController.kt`, `activity_main.xml`)**:
  - 상단 최우선 위치에 **`🛑 강제 정지 (OFF)` ↔ `▶ 대기 시작 (ON)`** 물리 스위치(`btnForceStop`) 구현.
  - 누르는 즉시 `isForceStopped.set(true)` (`AtomicBoolean`) + `sessionController.forceStop()` + `handler.removeCallbacksAndMessages(null)` + `tts.stop()` + `toneGenerator.stopTone()` + `speechRecognizer.stopListening() / cancel() / destroy()` + 스트림 음소거 복구를 0.1초 내 동기 실행.
  - `STOPPED` 상태에서는 지연 도착하는 어떤 IPC 콜백도 최상단 게이트에서 즉시 폐기.

### (2) 3초 무음 자동 꺼짐 & 3초 내 즉각 재호출 상태 머신
- **`SLEEP` (절전 대기)**: 화면이 어두운 톤(`#050505`)으로 전환되며 오직 호출어(`"사장님"`, `"여기요"`, `"저기요"` + 유사 발음)만 감지. 외부 AI API 절대 호출 금지(비용 0원).
- **`WAKING_UP → ACTIVE_LISTENING`**: 호출 감지 즉시 마이크 파괴·잠금 → TTS `"네, 말씀하세요"` 1회 출력 → **`UtteranceProgressListener.onDone` 이후 정확히 `300ms` 딜레이 뒤에** 주문 마이크 오픈(자가 음성 유입 원천 차단).
- **3초 무음 자동 꺼짐 (`SILENCE_AUTO_SLEEP_MS = 3000L`)**: `ACTIVE_LISTENING`/`CLARIFYING_CHOICE`/`CONFIRMING_ORDER` 중 3초 침묵(또는 `ERROR_SPEECH_TIMEOUT`/`ERROR_NO_MATCH`) 시 추가 경고 TTS 없이 즉시 주문 마이크를 닫고 어두운 `SLEEP` 상태로 자동 꺼짐.
- **즉각 재호출**: 무음 자동 꺼짐 시 쿨다운 `0ms`로 바로 대기 복귀하므로, 꺼진 뒤 1~3초 안에 손님이 다시 `"사장님"`/`"여기요"`를 불러도 즉시 켜짐.

### (3) 식당 현장 핵심 표현 100가지 로컬 우선 사전 (`app/src/main/assets/local_phrases_100.json`)
- 8개 분야 **정확히 100개 표현 + 고소음 오인식 유사 발음** 내장 (`LocalPhrase100Matcher.kt`):
  - 호출 **10** / 고기주문 **20** (모둠구이·꼬들살·뽈항정·양념뽈살·관자살·삼겹살·생삼겹살·목살·항정살·가브리살·생갈비·양념갈비·돼지갈비·돼지껍데기·차돌박이·우삼겹·등심덧살·고기추가·반근·한근) / 식사·사이드 **15** (공깃밥·된장찌개·된장국·계란찜·물냉면·비빔냉면·볶음밥·쌈무·콘샐러드·김치찌개·열무국수·라면·짜파게티·누룽지·묵사발) / 주류·음료 **15** (소주·참이슬·처음처럼·진로·새로·맥주·카스·테라·켈리·생맥주·막걸리·청하·콜라·제로콜라·사이다) / 불판·숯 **10** (불판 교체·숯 추가·불 줄이기·불 세게·불 빼기·집게·가위·배기통 조절·고기 커팅·불 꺼주세요) / 반찬·쌈 리필 **12** (상추·깻잎·고추·마늘·쌈장·김치·양파절임·소금·와사비·기름장·파채·콩나물) / 식기·편의 **10** (물·물티슈·휴지·앞치마·앞접시·소주잔·맥주잔·수저·빨대·아기의자) / 안내·계산·응답 **8** (추천메뉴·화장실·와이파이·계산·영수증·포장·네 맞아요·아니요 취소).
- 모든 발화는 1차로 `local_phrases_100.json`에서 0원 매칭하며, 도저히 매칭되지 않는 문장만 `AI_FALLBACK_CANDIDATE`로 분류해 `filesDir/voice_logs/fallback_failures/unmatched_YYYY-MM-DD.jsonl`에 기록.

---

## 2. 태블릿 깨끗한 재설치 명령어 (기존 꼬인 버전 완전 제거 후 설치)

> 주의: 아래 명령어는 사장님이 지시하실 때 실행합니다.

```powershell
# 1) 기존 설치 앱 완전 삭제 (구버전 캐시/상태 제거)
& "C:\Users\USER\AppData\Local\Android\Sdk\platform-tools\adb.exe" uninstall com.experiment.callingvoicetest

# 2) v0.3-reset-100 신규 APK 깨끗하게 설치
& "C:\Users\USER\AppData\Local\Android\Sdk\platform-tools\adb.exe" install "D:\결과물\보이스콜벨_v0.3-reset-100.apk"

# 3) 앱 자동 실행
& "C:\Users\USER\AppData\Local\Android\Sdk\platform-tools\adb.exe" shell am start -n com.experiment.callingvoicetest/.MainActivity
```

- 설치 후 화면 **우측 하단 `v0.3-reset-100`** 표시 및 상단 **`🛑 강제 정지 (OFF)`** 버튼 즉시 정지 동작 확인.

---

## 3. 다음 세션 시작용 한 줄 명령어

```text
D:\Calling Voice Button\VOICE_CALLBELL_HANDOFF.md 를 먼저 읽고, v0.3-reset-100 태블릿 설치 및 실기기 테스트 피드백 반영 작업을 이어서 진행해 줘.
```
