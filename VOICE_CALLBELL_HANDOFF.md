# 보이스콜벨 (`VoiceCallBell`) 인수인계 문서 (`VOICE_CALLBELL_HANDOFF.md`)

> 최종 갱신: 2026-12-27 | 현재 빌드 버전: **`v0.4-wake-fix`** (`versionCode = 4`)  
> 로컬 저장소: `D:\Calling Voice Button`  
> 원격 저장소: `https://github.com/cook595200-code/Calling-Voice-Test.git` (`main` 브랜치)  
> 결과물 APK: `D:\결과물\보이스콜벨_v0.4-wake-fix.apk`

---

## 1. `v0.4-wake-fix` 핵심 개선 내역

### (1) 기존 `v0.3`에서 "사장님"을 자주 놓쳤던 4가지 코드 원인
1. **`EXTRA_PARTIAL_RESULTS = false` 설정**: 문장이 완전히 끝난 뒤 `onResults`가 올 때까지 1~2초를 기다려 짧은 호출어 `"사장님"`이 `ERROR_NO_MATCH(7)`로 버려지거나 지연됨.
2. **800ms 초단기 침묵 종료 + 매 사이클 `destroy/create` 반복**: `SLEEP` 대기에서 0.8초마다 `SpeechRecognizer`를 파괴·재생성해 잦은 블랙아웃(빈틈)과 `ERROR_RECOGNIZER_BUSY(8)`/`ERROR_CLIENT(5)` 시스템 스로틀링 유발.
3. **유사 발음 누락**: 고소음 환경에서 Google STT가 `"사장님"`을 `"가장님"`, `"차장님"`, `"소장님"`, `"선생님"`, `"사장"`, `"사랑님"`, `"화장님"` 등으로 오인식했을 때 무시됨.
4. **시각 피드백 부재**: 실제 마이크가 열려 있는지, 재부팅 빈틈인지, 에러 코드가 떴는지, 어떤 오인식 단어가 들어왔는지 화면에서 즉시 볼 수 없었음.

### (2) `v0.4-wake-fix` 적용 사항
- **실시간 디버그 HUD (`activity_main.xml`, `MainActivity.kt`)**:
  - 화면 중앙 하단 대형 상태 배지: `🟢 귀 열림 (호출 대기중)` / `🟡 마이크 재부팅중 (빈틈)` / `🔵 주문 듣는중 (ACTIVE)` / `🔴 에러 E{코드}: {설명}` / `⚫ 강제 정지됨 (OFF)`.
  - 실시간 최근 **5줄 수신 로그**: 부분인식(`[부분]`), 즉시낚아챔(`⚡[부분낚아챔]`), 무시된 잡음(`[무시]`), 에러 코드(`🔴 에러 E...`)를 시각과 함께 실시간 출력.
- **0.1초 실시간 부분 인식 낚아채기 (`EXTRA_PARTIAL_RESULTS = true`, `onPartialResults`, `VoiceSessionController.onSleepPartialSpeech`)**:
  - `"사장"`, `"사장님"`, `"가장님"`, `"차장님"`, `"소장님"`, `"선생님"`, `"여기"`, `"여기요"`, `"저기"`, `"저기요"`, `"이모"`, `"이모님"`, `"사잔"`, `"사정"`, `"싸장님"`, `"사랑님"`, `"화장님"` 중 하나라도 부분 인식에 뜨는 즉시 리스너를 끊고 `"네, 말씀하세요"`로 전환.
- **스로틀링 방지 & 재부팅 빈틈 최소화**:
  - 정상 `SLEEP` 재시작(`E6/E7`)에서는 `SpeechRecognizer` 인스턴스를 파괴하지 않고 **재사용 + 180ms 초고속 재개**하며, `SLEEP` 침묵 대기 시간을 `3000ms~4500ms`로 늘려 귀가 열려 있는 구간을 대폭 확장.
  - 치명 오류(`E8 서비스바쁨`, `E5 클라이언트오류`, `E3 오디오오류`, `E1/E2/E4 네트워크/서버`)에만 인스턴스 재생성 + 점진 백오프(`700ms~2500ms`) 적용.
  - `AudioManager` 음소거를 매 사이클 반복 토글하지 않고 `SLEEP` 진입/이탈 시 1회만 전환.
- **기존 핵심 기능 100% 유지**: 0.1초 `[🛑 강제 정지 (OFF)]` 스위치, `UtteranceProgressListener.onDone + 300ms` 자가 음성 차단, 3초 무음 자동 꺼짐, 100가지 로컬 사전(`local_phrases_100.json`), 로컬 WAV/JSONL 로거, 외부 AI Fallback 후보 로그.

---

## 2. 오프라인 상시 호출 엔진 (`AudioRecord` 기반) 도입 검토 요약 (다음 단계 `v0.5`)

- **도입 가능 여부**: **즉시 도입 가능** (`minSdk 26`, Galaxy Tab A7 `SM-T500` Snapdragon 662 / ARM64 / 3GB RAM 사양 충분, `VoiceSessionController`가 STT 구현과 이미 분리되어 있어 `SLEEP` 감지기 1개 클래스만 교체하면 됨).
- **후보 비교**:
  1. **Vosk Android (`vosk-android` + `vosk-model-small-ko-0.22`)**: `AudioRecord` 16kHz 연속 스트리밍 + JSON 문법 제한(`["사장님","여기요","저기요","[unk]"]`) → 재부팅 빈틈 **0ms**, 오프라인 100%, 용량 약 **82MB**(압축) / 약 **100MB APK 증가**(또는 최초 1회 로컬 다운로드).
  2. **Sherpa-ONNX KWS (한국어 키워드 스포팅 전용, Apache-2.0)**: `AudioRecord` 16kHz 연속 스트리밍 → 재부팅 빈틈 **0ms**, 오프라인 100%, 용량 **10~25MB** 초경량, CPU 점유율 3~5% 수준.
- **권장 하이브리드 (`v0.5`)**: `SLEEP` 상시 호출 감지는 **Sherpa-ONNX KWS(또는 Vosk 문법 모드)** 로 0ms 끊김 없이 돌리고, 호출 감지 직후 `ACTIVE_LISTENING` 주문 인식만 기존 한국어 STT + `local_phrases_100.json`으로 처리.

---

## 3. 다음 세션 시작용 한 줄 명령어

```text
D:\Calling Voice Button\VOICE_CALLBELL_HANDOFF.md 를 먼저 읽고, v0.4-wake-fix 실기기 HUD 테스트 결과를 바탕으로 호출어 조정 또는 v0.5 오프라인 AudioRecord 상시 호출 엔진 도입을 이어서 진행해 줘.
```
