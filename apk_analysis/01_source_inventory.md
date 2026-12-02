# 01. 기존 디컴파일 소스 점검 결과 (`apk_analysis`)

> 점검 일시: 2026-11-25  
> 대상 디렉토리: `./Car`, `./User`

## 1. 소스 존재 여부 및 앱 메타데이터

`Car.zip` 및 `User.zip`에서 추출된 것으로 보이는 `./Car`, `./User` 디렉토리 모두 리소스(`AndroidManifest.xml`, `res/`)뿐만 아니라 **완전한 Smali 디컴파일 코드(`smali/`)를 포함**하고 있습니다. (`.java` 파일은 없으나 `smali` 코드가 난독화 없이 패키지/문자열/로그가 그대로 유지되어 있어 `jadx` 재디컴파일 없이도 통신 프로토콜과 앱 구조를 전수 파악할 수 있습니다.)

| 항목 | Car 앱 (`./Car`) | User 앱 (`./User`) |
| :--- | :--- | :--- |
| **원본 APK 명** | `smart T free Car 1.2.6 20180427_src.apk` | `smart T free User 1.2.9 20180911_src.apk` |
| **패키지명** | `com.ieasycar.smarttfree.car` | `com.ieasycar.smarttfree.user` |
| **Version** | `1.2.6` (versionCode `26`) | `1.2.9` (versionCode `29`) |
| **minSdk / targetSdk** | `19` (Android 4.4) / `25` (Android 7.1.1) | `16` (Android 4.1) / `25` (Android 7.1.1) |
| **코드 형태** | Smali (`Car/smali/com/ieasycar/smarttfree/car/...`) | Smali (`User/smali/com/ieasycar/smarttfree/user/...`) |

---

## 2. Car 앱 핵심 클래스 맵 (`Car/smali/com/ieasycar/smarttfree/car/`)

| 클래스 / 패키지 | 역할 및 확인된 주요 내용 |
| :--- | :--- |
| `AppBroadcastReceiver` (`receiver/AppBroadcastReceiver.smali`) | `BOOT_COMPLETED`, `CONNECTIVITY_CHANGE`, BT 상태 변경, 예약 시동 알람 수신 후 `SmartTFreeService` 시작 |
| `ScheduleJobService` (`service/ScheduleJobService.smali`) | `firebase-jobdispatcher` 기반 주기적 서비스 깨우기 (`EXTRA_BY_SCHEDULE_JOB_DISPATCHER`) |
| `SmartTFreeService` (`service/SmartTFreeService.smali`, `$3.smali`) | 메인 백그라운드 서비스. TCP 서버 연결, JSON 명령 큐잉/처리, BLE/USB/GPS/카메라 제어, 예약 시동 및 안전구역(SafeArea) 감시 |
| `service/a.smali` | Foreground Service 알림 관리 (`ID = 0x591`, `startForeground`) |
| `service/a/e.smali`, `$6.smali`, `$7.smali` | `DeviceManager` — BLE 연결/인증(`XT+AUTH`), 패킷 송수신 파싱, USB/시뮬레이터 분기, 8초 명령 타임아웃(`Handler`) |
| `service/a/d.smali` | 하드웨어 제어 바이트 인코더/디코더 (`0x02 ... 0xFF` 4바이트 송신 프레임 및 `0x61+` 이벤트 디코딩) |
| `service/a/b.smali` | 차량 상태 모델 (`CAR_DOOR`, `CAR_DOORLOCK`, `CAR_STARTUP`, 온도, 전압 등 2바이트 비트필드 + 수치) |
| `service/a/a.smali` | 차량 옵션 모델 (`CAR_STARTUP_TIME`, `CAR_ALERT_TIME`, `CAR_TURBO_TIME`, `CAR_WARMINGUP`, `CAR_LOWBAT_TIME`) |
| `c/b/a.smali`, `a$2.smali` | `BleManager` — `BluetoothGatt` 연결, 서비스 탐색(`0000FFE0`), Notification 활성화(`00002902`), `0000FFE1` Write/Notify |
| `c/a/*` | Nordic BLE Scanner Compat 기반 스캔 래퍼 (`b.smali`에서 `EasyFree01` / `EeasyFree01` 필터링) |
| `g/a.smali` | USB Host 직렬/HID 보조 통신 (`VID=0x0101`, `PID=0x2724`, 63바이트 리포트) |
| `e/d/a.smali`, `e/d/b.smali` | `TCPClientManager` / `TCPClientStream` (`222.122.43.87:19101`, `EzCar10` 프레이밍, KeepAlive, XOR16 체크섬) |
| `e/c/a.smali` | AES-128-ECB/PKCS5Padding + Base64 암복호화 (키: `"iEzCarsmartTfree"`) |
| `e/b/a.smali` | 이미지 업로드 HTTP 엔드포인트 (`http://222.122.43.87/file/upload/image/`) |

---

## 3. User 앱 핵심 클래스 맵 (`User/smali/com/ieasycar/smarttfree/user/`)

| 클래스 / 패키지 | 역할 및 확인된 주요 내용 |
| :--- | :--- |
| `service/SmartTFreeService.smali` | 사용자 측 백그라운드 서비스. `LogIn`, `RemoteControl`, `ReqCarStatus`, `ReqCarTabStatus`, `ChangeOption`, `ChangeSetting`, `ReqCaptureImage` 전송 |
| `f/c/b.smali`, `f/c/c.smali` | `TCPClientManager` / `TCPClientStream` (`222.122.43.87:19101`, `Car`와 동일한 `EzCar10` 프레이밍. 단 `o` 플래그가 `false`로 평문 JSON 송신) |
| `f/b/a.smali` | AES 유틸리티 (Car와 동일 구조) |
| `fcm/MyFirebaseMessagingService.smali` | FCM 푸시 수신 처리 (이벤트 알림 등) |
| `service/a/*` | 사용자 앱 측 차량 상태/옵션/설정 캐시 모델 |

---

## 4. 기존 구조 요약 및 핵심 발견

1. **블루투스 계층은 Classic SPP가 아닌 BLE GATT입니다.**
   - `BluetoothSocket`은 사용되지 않으며, 표준 HM-10 계열 UART 호환 UUID(`0000FFE0` / `0000FFE1`) 위에서 동작합니다.
2. **하드웨어 통신 프로토콜이 이미 코드에 100% 평문 로직으로 드러나 있습니다.**
   - 인증(`XT+AUTH...`)과 모든 제어 명령(4바이트 바이너리), 상태/이벤트 응답(8바이트 바이너리)의 포맷을 모두 확보했습니다.
   - 따라서 차량 방문 시 패킷 채집은 **프로토콜 역공학**이 아니라 **실차 펌웨어의 실제 바이트/인증 동작 검증(`XT+AUTH` ID 확인 포함)** 목적이 됩니다.
3. **기존 중계 서버(`222.122.43.87:19101`) 제거가 용이합니다.**
   - 중계 서버와 앱 간 프로토콜이 `EzCar10` 헤더 + JSON 명령 기반이므로, 이지카 서버를 대체하는 자체 경량 릴레이(WebSocket/MQTT) 또는 VPN 기반 직접 통신으로 깔끔하게 대체 가능합니다.
