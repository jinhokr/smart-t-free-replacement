# 02. Car 앱 Android 최신 버전 대응 구조 설계

> 목적: 기존 `Smart T free Car 1.2.6` (`targetSdk=25`, 2018년 기준)을 최신 Android (API 34/35, Android 14/15) 환경에서 백그라운드 종료 없이 안정적으로 상시 동작하도록 재설계.

---

## 1. 기존 `Car` 앱의 Android 최신 OS 비호환 요소 분석

디컴파일 분석(`AndroidManifest.xml`, `SmartTFreeService.smali`, `ScheduleJobService.smali`)에서 확인된 레거시 코드의 문제점:

| 기존 구현 | 최신 Android(8~15)에서의 문제 | 대응 방안 |
| :--- | :--- | :--- |
| `targetSdkVersion = 25` | 최신 OS 설치 경고 및 Play/보안 제한, `NotificationChannel` 미생성 | `targetSdk = 34/35`, Notification Channel 필수 생성 |
| `startService()` in `AppBroadcastReceiver` | Android 8+(API 26) 백그라운드에서 `IllegalStateException` 발생 | `startForegroundService()` 사용 + 5초 이내 `startForeground()` 호출 |
| `foregroundServiceType` 미선언 | Android 14+(API 34)에서 `MissingForegroundServiceTypeException` 발생 | `connectedDevice` (및 GPS 사용 시 `location`) 타입 명시 |
| `BLUETOOTH`, `BLUETOOTH_ADMIN`만 선언 | Android 12+(API 31)에서 스캔/연결 시 `SecurityException` | `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT` 런타임 권한 요청 |
| `READ_PHONE_STATE` → `getDeviceId()` | Android 10+(API 29)에서 `SecurityException` 또는 null 반환 | IMEI 의존 제거, `bleAuthId` 설정/생성 방식으로 전환 |
| `firebase-jobdispatcher` (`ScheduleJobService`) | 지원 중단된 라이브러리 + `CONNECTIVITY_CHANGE` 암시적 브로드캐스트 제한 | `WorkManager` 주기적 워치독 + `ConnectivityManager.NetworkCallback` |
| `SYSTEM_ALERT_WINDOW` (카메라 오버레이) | 무인 차량 단말에서 불필요한 권한 거부/배터리 소모 유발 | 프로토타입 핵심 기능(원격제어/상태)에서 분리 또는 선택 모듈화 |

---

## 2. Manifest 및 권한 구조 (Android 12 ~ 15 대응)

### 2.1 필수 권한
```xml
<!-- 네트워크 -->
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />

<!-- BLE (Android 12+) -->
<uses-permission android:name="android.permission.BLUETOOTH_SCAN"
    android:usesPermissionFlags="neverForLocation" />
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
<!-- Android 11 이하 호환용 -->
<uses-permission android:name="android.permission.BLUETOOTH" android:maxSdkVersion="30" />
<uses-permission android:name="android.permission.BLUETOOTH_ADMIN" android:maxSdkVersion="30" />
<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />

<!-- 상시 서비스 & 생존 -->
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_LOCATION" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />
<uses-permission android:name="android.permission.WAKE_LOCK" />
<uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />
```
> 참고: `ACCESS_FINE_LOCATION`을 GPS 위치 조회(주차 위치/안전구역)에 사용할 경우 `BLUETOOTH_SCAN`의 `neverForLocation` 플래그는 제거합니다.

### 2.2 Service 선언 (Android 14+ 대응)
```xml
<service
    android:name=".service.CarBridgeForegroundService"
    android:enabled="true"
    android:exported="false"
    android:foregroundServiceType="connectedDevice|location" />
```

---

## 3. 상시 구동 및 생존 아키텍처 (`CarBridgeForegroundService`)

```text
[Boot / App Launch / WorkManager Watchdog]
                   │
                   ▼
     ┌───────────────────────────┐
     │ CarBridgeForegroundService│ (START_STICKY, Persistent Notification)
     └──────┬─────────────┬──────┘
            │             │
   ┌────────▼───────┐   ┌─▼────────────────────┐
   │ RelayTransport │   │ BleEasyCarController │
   │ (WSS / MQTTS)  │   │ (GATT State Machine) │
   └────────┬───────┘   └─┬────────────────────┘
            │             │
   NetworkCallback     BluetoothAdapter State Receiver
   + 25s Heartbeat     + Auto Reconnect (Backoff)
```

### 3.1 Foreground Service 유지
- `NotificationChannel` (`IMPORTANCE_LOW`, 무음 상시 알림)에 현재 **릴레이 연결 상태**와 **BLE 모듈 연결/인증 상태**를 실시간 표시.
- 서비스 `onStartCommand()`는 `START_STICKY` 반환.

### 3.2 배터리 최적화 제외 & WakeLock 정책
- **배터리 최적화 제외:** 온보딩 UI에서 `PowerManager.isIgnoringBatteryOptimizations()` 체크 후 `Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 유도 (제조사별 절전 예외 안내 포함: 삼성 "절전 상태 앱 제외 / 백그라운드 사용 제한 해제").
- **WakeLock 절제:** 상시 풀 WakeLock은 발열/배터리 고갈 원인이므로 금지. `PARTIAL_WAKE_LOCK`은 **명령 수신 ~ BLE ACK 완료(최대 10초)** 또는 **BLE 재연결 버스트(최대 15초)** 동안만 타임아웃(`acquire(15_000L)`)으로 획득.

### 3.3 부팅 시 자동 실행 (Android 14+ 제한 우회/준수)
- Android 14(API 34)+에서는 `BOOT_COMPLETED` 리시버에서 `location` 등 일부 FGS 타입 시작이 제한될 수 있으나, **`connectedDevice` 타입 FGS는 `BLUETOOTH_CONNECT` 권한 보유 + 페어링/연결 대상 기기 존재 시 허용**되거나, `CompanionDeviceManager` 연동 시 안정적으로 예외 적용됨.
- **이중 안전장치:**
  1. `BOOT_COMPLETED` 및 `MY_PACKAGE_REPLACED` 수신 시 `connectedDevice` 타입으로 `startForegroundService()` 시도.
  2. `ForegroundServiceStartNotAllowedException` (API 31+) 발생 시, 즉시 **고우선순위 알림("차량 제어 서비스 시작 필요 — 탭하여 실행")** 을 띄우고 `WorkManager` 워치독 예약.

### 3.4 네트워크 복구 (`ConnectivityManager.NetworkCallback`)
- 기존 `CONNECTIVITY_CHANGE` 정적 리시버 대신 서비스 내부에 `registerDefaultNetworkCallback()` 등록.
- LTE/5G 네트워크 전환/복구 이벤트(`onAvailable`, `onLost`) 감지 시 릴레이 WebSocket 즉시 재연결 트리거.

---

## 4. BLE 자동 재연결 및 GATT 안정화 설계 (`BleEasyCarController`)

차량 상시 폰 환경에서는 블루투스 모듈이 대기 전력이나 차량 시동/전압 강하로 일시 끊길 수 있으므로 견고한 상태 머신이 필수입니다.

### 4.1 상태 머신
```text
DISCONNECTED ──▶ CONNECTING ──▶ DISCOVERING ──▶ ENABLING_NOTIFY ──▶ AUTHENTICATING ──▶ READY
      ▲                                                                                  │
      └──────────────────── (Disconnect / GATT Error / Auth Fail) ───────────────────────┘
```

### 4.2 주요 장애 대응 규칙
1. **GATT 133 / 연결 실패 복구:**
   - 연결 해제(`STATE_DISCONNECTED`) 또는 오류(`status != GATT_SUCCESS`, 예: `133`, `8`, `19`) 시 반드시 `gatt.disconnect()` 후 `gatt.close()` 호출하여 Android BLE GATT 클라이언트 슬롯 누수 방지.
   - `connectGatt(context, false, callback, TRANSPORT_LE)` 로 직접 연결 시도(초기 연결 속도 및 안정성 향상).
2. **지수 백오프 재연결:**
   - 재연결 간격: `2s → 4s → 8s → 15s → 30s` (최대 30초 간격 유지).
   - `BluetoothAdapter.ACTION_STATE_CHANGED` 감시하여 BT OFF → ON 전환 시 즉시 재연결 카운터 리셋 후 재시도.
3. **CCCD 재구독 & `XT+AUTH`:**
   - `onServicesDiscovered` 성공 후 `0000FFE0` → `0000FFE1` 탐색, `setCharacteristicNotification(true)` + Descriptor `00002902`에 `ENABLE_NOTIFICATION_VALUE` 쓰기 완료 후에만 `XT+AUTH<bleAuthId>` 전송.
4. **단일 비행(Single-Flight) 명령 큐:**
   - 동시에 여러 원격 명령이 들어와도 BLE 모듈은 순차 처리해야 하므로 `Mutex` / `Channel` 기반 1건씩 직렬 실행.
   - 명령별 `8000ms` 타임아웃 적용 (기존 `e.smali` 동일). 응답 누락 시 다음 명령이 영구 블로킹되지 않도록 타임아웃 시 `ERR_BLE_TIMEOUT` 반환 후 큐 해제.
5. **자발적 이벤트 ACK 우선 처리:**
   - 모듈에서 `data[1] >= 0x61` 이벤트가 들어오면 현재 대기 중인 명령 큐와 무관하게 즉시 `[0x02, data[1], 0x41, 0xFF]` ACK를 회신한 뒤 릴레이로 이벤트 푸시.
