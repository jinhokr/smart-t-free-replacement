# `Smart User` & `Smart Car` 1차 공개 배포 사양 · 통합 작업표

> 최종 업데이트: 2026-12-02  
> 현재 빌드: **`Smart Car v1.0.1`** (`com.ucom.smartlink.car`, `versionCode 7`) · **`Smart User v1.0.0`** (`com.ucom.smartlink.user`, `versionCode 6`)  
> 참조: [전체 프로젝트 개요](../이지카%20스마트%20T%20링크%20대안%20시스템%20분석%20및%20개발%20작업%20정리.md) · [네트워크 스펙](../apk_analysis/03_network_protocol_spec.md) · [BLE 스펙](../apk_analysis/02_bluetooth_protocol_spec.md)

---

## 1. 브랜딩 및 테마 페어링 (확정)

| 구분 | `Smart Car` (차량용) | `Smart User` (사용자용) |
| :--- | :--- | :--- |
| **상단 로고 / 설치 앱명** | `Smart Car` / `스마트카` | `Smart User` / `스마트유저` |
| **포인트 색상 (무채색 배경 + 10% 포인트)** | 앰버 골드 (`#F59E0B` / `#FBBF24`) | 코발트 블루 (`#1D4ED8` / `#60A5FA`) |
| **상태 색상 분리** | 정상(초록) · 대기/주의(주황) · 오류(빨강) | 동일 |

---

## 2. 구현 완료 핵심 기능 (변경 없는 기준 사양)

### `Smart Car` (`car_app/`)
- BLE GATT 직렬 큐(`BleEasyCarController`) + 우선순위(제어 > 옵션/충전 > 상태조회) + 지수 백오프 재연결
- 상시 Foreground Service (`connectedDevice|location`, BootReceiver, 15분 WorkManager 워치독, NetworkCallback)
- 스마트 충전 보호(`SmartChargerController`: 배터리 %·온도·11.8V 저전압 차단)
- 온디맨드 GPS(`OneShotLocationProvider`: `CARDATA & 0x10` 요청 시에만 1회성 조회)
- 설정 내 실시간 BT 상태 배지 및 `차량 모듈 찾기` 다이얼로그 상태 태그

### `Smart User` (`user_app/`)
- **메인 화면:** `🔔 알림 기록` + `⚙️ 설정`, 3단계 배지(`서버` · `차량앱` · `접속 완료`), 슬림 2줄 상태 카드, `원격시동중...` → `시동완료` 2회 진동 + 1.2초 후 전압 재조회, `키 ON` 주행 중 제어 잠금
- **버튼 구성:** `[문 잠금]` `[트렁크]` `[문 열림]` / 비대칭 `[시동 켜기(70%) | 끄기(30%)]` / 하단 선택 줄(`발렛`, `내차 위치`, `AUX 1`, `AUX 2`)
- **내차 위치(`CarLocationActivity`):** 앱 내 `WebView`(Leaflet/OSM) + `Geocoder` 한글 주소 + `geo:` 외부 지도 앱 선택
- **설정 화면:** 실시간 BCM 스위치 6종 + 옵션 5종 영구 기억(오프라인 시에도 마지막 값 유지), `메인 화면 버튼 구성` 아코디언, 상단 알림바 고정 토글
- **계정:** `기존 서버` 모드에서 `회원가입`(`CheckID` + `AddUser`), `아이디 찾기`, `비번 찾기` 지원 (**2026-12-01 실서버 검증 완료:** `CheckID`, `AddUser`, `FindID`, `FindPW` 모두 기존 서버 정상 동작 확인; 기존 서버는 휴대폰 번호 중복 가입을 제한함)

---

## 3. `v1.0.0` 배포 버전 반영 완료 내역 (UI 피드백 + 코드 점검 수정)

### 3.1 UI / UX / 문구 개선 (양쪽 앱 반영 완료)

| 대상 | 항목 | 반영 내용 |
| :--- | :--- | :--- |
| **공통** | 서버 명칭 · 기본값 · IP 숨김 | **`개인 서버` ↔ `기존 서버`** 통일, 최초 설치 기본값 **`기존 서버`** 선택. `개인 서버` 초기 호스트는 빈칸(`""`). **`기존 서버` 모드에서는 로그인·설정·회원가입·상태 문구 전체에서 IP/포트 비노출** |
| **User 설정** | `원격 시동 시간` `10...` 잘림 | 모든 분할 토글 버튼에 `minWidth="0dp"`, `paddingHorizontal="4dp"`, `maxLines="1"` 적용 |
| **User 알림** | 알림바 접힌 상태 버튼 미표시 | `addAction()` → **`RemoteViews`(`view_notification_controls.xml`)** 적용으로 `[잠금] [열림] [시동]` 3버튼 상시 노출 |
| **User 배지** | 런처 아이콘 `(1)` 배지 표시 | 채널 `setShowBadge(false)` + 채널 ID `smart_user_persistent_v2` 갱신 (구 채널 삭제) |
| **User 로그인** | `회원가입` 글자 하단 잘림 | `기존 서버` 시 호스트/포트 숨김 + 텍스트 버튼 `wrap_content`(`minHeight="36dp"`, `insetTop/Bottom="0dp"`) 적용 |
| **User 가입** | `차종`/`차량번호` `(예: ...)` 잘림 | 제목 `기존 서버 회원가입`, 대상 서버 `대상 서버: 기존 서버`, `차종` / `차량번호` 힌트 단순화 |
| **Car 로그인** | 포트 `1910 '` 끝자리 잘림 | `etPort`/`etHost`에 `textSize="14sp"`, `maxLines="1"` 적용 |
| **Car 설정** | 헤더 · 서버 요약 · 줄바꿈 정리 | ① 상단 헤더 **`← 뒤로   Smart Car 설정`** 통일<br>② 연결 서버 1줄 요약 (`기존 서버 · ID: ...`)<br>③ 블루투스: `등록된 차량 BT 기기가 없습니다.\n아래 버튼으로 모듈을 선택하세요.`<br>④ 스마트 충전: `현재: XX% / XX.X°C\n<상태 요약>` 2줄 분리<br>⑤ 백그라운드 유지: **항상 펼침 유지** + **짧은 줄 → 긴 줄 순** 정렬 (`알림` → `블루투스` → `배터리 최적화 예외` → `위치 권한`)<br>⑥ 앱 관리 `[재연결][로그아웃][초기화]` 1줄 + `[서비스 완전 종료]` 하단 분리, 안내 문구 `breakStrategy="balanced"` 적용 |

### 3.2 코드 점검 수정 및 배포 빌드 (반영 완료)

| 항목 | 위치 | 반영 내용 |
| :--- | :--- | :--- |
| **개인 데이터 제거** | `car_app`/`user_app` `build.gradle.kts`, `SettingsActivity` | 개인 서버 기본 `host=""`, 개인 BLE ID·`공기계`·`테스트` 문구·`[기존 ID]` 버튼 완전 제거 |
| **IP 노출 차단** | `car_app` `MainActivity.kt`, `EzCarTcpClient.kt` | 메인 상단 부제목 및 `접속 중` 상태 문구에서도 `기존 서버` IP/포트 비노출 |
| **화면 이탈 오인 방지** | `user_app` `UserApplication.kt`, `MainActivity.kt` | `ActivityLifecycleCallbacks` 기반으로 변경해 `내차 위치`·`설정` 체류 시 20초 자동 로그아웃 방지 |
| **LogOut 전송 수정** | `UserTcpClient.kt`, `EzCarTcpClient.kt` | `stop(sendLogout = true)` 시 `LogOut` 패킷 전송을 `Dispatchers.IO`로 이동해 `NetworkOnMainThreadException` 해소 |
| **세션 충돌 방지** | `car_app` `EzCarTcpClient.kt` | `ForceLogOut` 수신 시 무한 재접속 중단 및 안내 표시 |
| **백그라운드 토스트** | `user_app` `UserKeepAliveService.kt` | 앱 UI가 닫혀 있을 때 알림바 버튼 실행 결과를 `Toast`로 표시 |
| **릴리즈 서명** | `keystore/smartlink_release.jks` | `assembleRelease` + `zipalign` + `apksigner` 서명 (`SmartCar_v1.0.0.apk`, `SmartUser_v1.0.0.apk`) |

---

## 4. `Smart Car` & `Smart User v1.0.0` 최종 안정화 패치 (`versionCode 6` · `v1.0.0` 고정)

1. **`Smart User` 아이디/비번 찾기 안내 문구 및 사전 경고 반영** ([LoginActivity.kt](file:///mnt/d/dev/smart%20T%20free/user_app/app/src/main/java/com/ucom/smartlink/user/ui/LoginActivity.kt))
   - **반영:** `FindID`/`FindPW` 성공 시 `"NONE"` 대신 이메일 발송 안내 문구 표시, `비번 찾기` 입력 창 상단 초기화 경고 추가.
2. **`Smart User` 회원가입 원본 규칙(6자 이상) & 안내 보완** ([SignupActivity.kt](file:///mnt/d/dev/smart%20T%20free/user_app/app/src/main/java/com/ucom/smartlink/user/ui/SignupActivity.kt), [activity_signup.xml](file:///mnt/d/dev/smart%20T%20free/user_app/app/src/main/res/layout/activity_signup.xml))
   - **반영:** 비밀번호 6자 이상 검증 및 힌트(`비밀번호 (6자 이상)`), 실패 시 `"NONE"` 필터링.
3. **`Smart User` 상단 알림바 중복 아이콘 및 `...` 말줄임 해소** ([view_notification_controls.xml](file:///mnt/d/dev/smart%20T%20free/user_app/app/src/main/res/layout/view_notification_controls.xml), [UserKeepAliveService.kt](file:///mnt/d/dev/smart%20T%20free/user_app/app/src/main/java/com/ucom/smartlink/user/service/UserKeepAliveService.kt))
   - **반영:** 커스텀 뷰 내부 중복 앱 아이콘 제거, `36dp` 3버튼 및 `Smart User` + 상태 2줄 간결 표기.
4. **`내차 위치` 스레드 크래시 수정 & Android 11+ 지도 앱 `<queries>` 보완** ([UserSessionManager.kt](file:///mnt/d/dev/smart%20T%20free/user_app/app/src/main/java/com/ucom/smartlink/user/service/UserSessionManager.kt), [CarLocationActivity.kt](file:///mnt/d/dev/smart%20T%20free/user_app/app/src/main/java/com/ucom/smartlink/user/ui/CarLocationActivity.kt), [AndroidManifest.xml](file:///mnt/d/dev/smart%20T%20free/user_app/app/src/main/AndroidManifest.xml))
   - **반영:** `UserSessionManager` 수신 콜백을 `Dispatchers.Main.immediate`로 전환하고 `CarLocationActivity` UI 업데이트를 `runOnUiThread`로 보호. `geo:` 인텐트 `<queries>` 선언으로 외부 지도 앱 선택기 정상 동작 보장.
5. **지하주차장 대비 주행 중 직전 위치 저장 (ON/OFF 스위치)** ([OneShotLocationProvider.kt](file:///mnt/d/dev/smart%20T%20free/car_app/app/src/main/java/com/ucom/smartlink/car/location/OneShotLocationProvider.kt), [CarBridgeForegroundService.kt](file:///mnt/d/dev/smart%20T%20free/car_app/app/src/main/java/com/ucom/smartlink/car/service/CarBridgeForegroundService.kt), [SettingsActivity.kt](file:///mnt/d/dev/smart%20T%20free/car_app/app/src/main/java/com/ucom/smartlink/car/ui/SettingsActivity.kt))
   - **반영:** 차량 시동/IG1 ON 중에만 저빈도 GPS + `PASSIVE`로 마지막 정확한 야외 GPS(`<=120m`)를 저장(주차 시 GPS 대기 전력 0%), 지하에서 실시간 GPS 미수신 시 저장된 직전 위치와 경과 시간(`GPS_IS_CACHED`, `GPS_TIMESTAMP_MS`)을 `Smart User` 지도에 표시. `Smart Car` 설정에서 ON/OFF 가능하며 위치 권한 허용 직후 `startForegroundCompat()` 재호출로 Android 14+ 위치 FGS 타입 즉시 활성화.

---

## 5. `Smart Car v1.0.1` 위치 조회 보완 패치 (`versionCode 7` · 반영 완료)

> **배경 (실기기 비교 테스트 관찰 결과):**
> - 삼성 `S10e`는 홈 이동 + 화면 OFF 상태에서도 실시간 `내차 위치` 조회가 즉시 안정적으로 동작함.
> - 샤오미 차량용 공기계(Android 15)는 화면 ON 상태에서는 동작하나, 홈 이동 + 화면 OFF 상태에서는 `직전 저장 위치`로 폴백되거나 늦게·큰 오차(~100m, 네트워크 측위 우선 응답)로 잡히는 편차가 확인됨.
> - 다른 제조사/강한 백그라운드 절전 기기(HyperOS/MIUI 등) 배포 시에도 안정적으로 동작하도록 아래 항목을 `Smart Car v1.0.1`에 반영 완료.

1. **`LocationManager.FUSED_PROVIDER` 지원 추가 (`car_app/`, Android 12~15 / API 31+)** ([LocationFixPolicy.kt](file:///mnt/d/dev/smart%20T%20free/car_app/app/src/main/java/com/ucom/smartlink/car/location/LocationFixPolicy.kt), [OneShotLocationProvider.kt](file:///mnt/d/dev/smart%20T%20free/car_app/app/src/main/java/com/ucom/smartlink/car/location/OneShotLocationProvider.kt))
   - 기존 `GPS_PROVIDER` · `NETWORK_PROVIDER` 외에 시스템 통합 위치(`FUSED_PROVIDER`)를 함께 조회 및 최근 캐시 우선순위에 반영.
2. **온디맨드 GPS 대기 시간 연장(`5.5초` → `8.5초`) · 정밀 좌표 우선 · `[GPS]` 진단 로그 상세화** ([LocationFixPolicy.kt](file:///mnt/d/dev/smart%20T%20free/car_app/app/src/main/java/com/ucom/smartlink/car/location/LocationFixPolicy.kt), [OneShotLocationProvider.kt](file:///mnt/d/dev/smart%20T%20free/car_app/app/src/main/java/com/ucom/smartlink/car/location/OneShotLocationProvider.kt), [CarBridgeForegroundService.kt](file:///mnt/d/dev/smart%20T%20free/car_app/app/src/main/java/com/ucom/smartlink/car/service/CarBridgeForegroundService.kt))
   - GPS 고정이 없는 부정확한 네트워크 좌표가 먼저 수신돼도 최대 `3.2초` 유예(전체 타임아웃 `8.5초`, `WakeLock` `15초`)를 두어 더 정확한 GPS 좌표 수신 시 우선 채택.
   - 조회된 provider 목록·수신 이벤트·소요 시간·실패 사유를 `Smart Car` `[GPS]` 진단 로그에 상세 기록.
3. **선택형 `위치 조회 시 화면 잠깐 깨우기` (ON/OFF 스위치, 기본 `OFF`)** ([LocationWakeActivity.kt](file:///mnt/d/dev/smart%20T%20free/car_app/app/src/main/java/com/ucom/smartlink/car/ui/LocationWakeActivity.kt), [SettingsActivity.kt](file:///mnt/d/dev/smart%20T%20free/car_app/app/src/main/java/com/ucom/smartlink/car/ui/SettingsActivity.kt), [AndroidManifest.xml](file:///mnt/d/dev/smart%20T%20free/car_app/app/src/main/AndroidManifest.xml))
   - 최근 OS 캐시가 없을 때만 잠깐 화면을 깨우고(`ScreenDimWakeLock` + 어두운 `LocationWakeActivity`), 조회 완료 후 즉시 종료해 기기 자체 자동 꺼짐으로 소등.
   - `SYSTEM_ALERT_WINDOW`("다른 앱 위에 표시") 권한 안내 및 샤오미 HyperOS `기타 권한`(`백그라운드에서 팝업 창 실행` · `잠금 화면에 표시`) 가이드 다이얼로그 연동.
4. **실차 장기 테스트 확인 포인트 (`v1.0.1` 검증 대상)**
   - 야외 장시간 주차(화면 OFF 상태) 후 `내차 위치` 실시간 수신 여부 및 위치 오차 확인.
   - 지하주차장 진입 직전·직후 `직전 저장 위치` 전환 및 경과 시간 표기 정상 여부 확인.
