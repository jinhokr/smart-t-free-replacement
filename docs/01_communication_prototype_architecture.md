# 01. User ↔ Car 양방향 프로토타입 통신 골격 설계

> 목적: 제조사 중계 서버(`222.122.43.87:19101`) 제거 이후에도 이동통신망(LTE/5G, CGNAT) 환경에서 `User` 앱과 차량 상시 폰(`Car` 앱) 간 안정적인 양방향 제어/상태/알림 통신을 수행하기 위한 프로토타입 아키텍처 및 메시지 규격.

---

## 1. 전체 토폴로지 및 전송 계층 선택

### 1.1 권장 기본 경로: 아웃바운드 기반 경량 릴레이 (WebSocket / MQTT over TLS)
```text
[User 앱] ──(Outbound WSS / MQTTS)──▶ [자체 경량 릴레이 서버] ◀──(Outbound WSS / MQTTS)── [Car 앱] ◀──(BLE GATT)──▶ [차량 BCM]
```
- **선택 이유:**
  - 차량 폰과 사용자 폰 모두 통신사 CGNAT 뒤에 있어 인바운드 TCP 접속이 불가함.
  - 두 앱 모두 릴레이 서버로 **아웃바운드 TLS 연결**을 유지하므로 NAT/방화벽 통과가 보장됨.
  - **WebSocket(WSS)** 또는 **MQTT(MQTTS)** 는 Android 백그라운드 연결 유지 및 Ping/Pong(Keep-Alive) 처리가 표준화되어 있으며, 1인/소규모 차량 운영 시 초소형 VPS(또는 무료 클라우드 티어 / 홈서버 + Cloudflare Tunnel)에서 수 MB 메모리로 구동 가능함.

### 1.2 대안 경로: 오버레이 VPN (Tailscale / ZeroTier) 직접 연결
```text
[User 앱 (Tailscale VPN)] ◀──(WireGuard P2P / DERP)──▶ [Car 앱 (Tailscale VPN + Local WS Server)] ◀──(BLE)──▶ [차량 BCM]
```
- **장점:** 별도 중계 서버 코드/도메인 운영 불필요, 종단간 암호화(WireGuard), 고정 가상 IP 할당.
- **단점:** 양쪽 폰에 Tailscale 앱 상시 실행 및 VPN 인터페이스 점유 필요(타 VPN과 동시 사용 불가).
- **설계 결론:** 앱 내부 네트워크 계층을 `TransportChannel` 인터페이스로 추상화하여 **1차 프로토타입은 경량 WebSocket 릴레이**, **2차 옵션으로 Tailscale 직결(Peer WS)** 을 설정 전환만으로 지원하도록 설계합니다.

### 1.3 보조 채널: SMS 폴백 (직접 APK 설치 시 선택)
- 차량 폰의 LTE 데이터망 일시 장애 또는 릴레이 서버 다운 시, 사전 등록된 `User` 전화번호에서 특정 서명 포맷 SMS(예: `#EZC:CMD=LOCK:TS=...:HMAC=...`) 수신 시 `Car` 앱이 BLE 제어 수행 후 결과 SMS 회신.
- 단, Google Play 배포 불가(직접 APK 사이드로딩 전용)이므로 기본 프로토타입에서는 옵션 모듈로 분리.

---

## 2. 기기 페어링 및 ID 매칭 설계

기존 앱의 `ID` / `PASSWORD` 기반 단일 로그인 대신, **차량 단위 페어링 + 세션 역할 분리** 구조를 사용합니다.

| 식별자 | 설명 | 예시 |
| :--- | :--- | :--- |
| `vehicleId` | 차량 고유 식별자 (BLE MAC 기반 또는 사용자 지정 UUID) | `"veh-easyfree-01"` |
| `clientType` | 연결 주체 구분 (`"CAR"` 또는 `"USER"`) | `"CAR"` / `"USER"` |
| `clientId` | 단말 고유 ID (멀티 유저/재접속 구분용) | `"user-pixel8-01"` |
| `authToken` | 사전 공유 비밀키(PSK) 또는 HMAC 서명용 시크릿 | 32바이트 랜덤 Hex |
| `bleAuthId` | 차량 BLE 모듈 `XT+AUTH` 전송용 8자리 Hex ID (기존 폰 호환용 설정) | `"1a2b3c4d"` |

### 페어링 및 릴레이 등록 흐름
1. `Car` 앱과 `User` 앱에 동일한 `vehicleId` 및 `authToken`을 QR 코드 또는 수동 입력으로 설정.
2. 각 클라이언트는 릴레이 접속 직후 `REGISTER` 메시지 전송:
   - 릴레이는 `vehicleId` 룸(채널)에 `"CAR"` 1대(새 연결 시 기존 Car 세션 교체)와 `"USER"` N대를 바인딩.
3. `User`가 보낸 요청은 같은 `vehicleId`에 등록된 활성 `"CAR"` 세션으로 라우팅되고, `Car`의 응답/이벤트는 해당 `vehicleId`의 `"USER"` 세션(또는 `replyTo` 대상)으로 전달됨.

---

## 3. 양방향 JSON 메시지 규격 (Envelope)

모든 릴레이 메시지는 공통 Envelope를 사용합니다.

```json
{
  "v": 1,
  "msgId": "550e8400-e29b-41d4-a716-446655440000",
  "corrId": null,
  "vehicleId": "veh-easyfree-01",
  "sender": "USER",
  "type": "REQ",
  "cmd": "REMOTE_CONTROL",
  "ts": 1795584883000,
  "payload": {}
}
```

### 3.1 메시지 타입 (`type`)
- `REGISTER` / `REGISTER_ACK`: 릴레이 세션 인증 및 `vehicleId` 바인딩 (현재 Car 온라인/BLE 연결 상태 포함)
- `PING` / `PONG`: 연결 생존 확인 (예: 25초 간격)
- `REQ` / `ACK`: 요청 및 상관 ID(`corrId = 요청 msgId`) 매칭 응답
- `EVENT`: `Car` → `User` 단방향 비동기 이벤트 푸시 (충격, 도어 열림, 원격시동 결과 등)

### 3.2 핵심 명령 (`cmd`) 및 페이로드 정의

#### A. 상태 조회 (`STATUS_QUERY` → `ACK`)
- **User `REQ`:**
  ```json
  { "cmd": "STATUS_QUERY", "payload": { "includeOption": true, "includeGps": true } }
  ```
- **Car 동작:** BLE로 `CAR_STATUS` (`02 53 4F FF`) 전송 (+ 필요 시 `OPTION_GET` `02 4F 00 FF`) → 8바이트 응답 파싱 후 회신.
- **Car `ACK`:**
  ```json
  {
    "cmd": "STATUS_QUERY",
    "corrId": "<req msgId>",
    "payload": {
      "ok": true,
      "errorCode": 0,
      "bleConnected": true,
      "bleReady": true,
      "status": {
        "doorOpen": false,
        "doorLocked": true,
        "engineOn": false,
        "remoteStarted": false,
        "hoodOpen": false,
        "trunkOpen": false,
        "ig1On": false,
        "alertOn": true,
        "impactEnabled": true,
        "autoLock": true,
        "smartDoor": false,
        "valetMode": false,
        "muteMode": false,
        "turboMode": false,
        "driveLock": false,
        "tempC": 18,
        "voltageV": 12.6
      },
      "gps": { "lat": 37.5665, "lon": 126.9780, "accuracyM": 12.0 }
    }
  }
  ```

#### B. 원격 제어 (`REMOTE_CONTROL` → `ACK`)
- **User `REQ`:**
  ```json
  {
    "cmd": "REMOTE_CONTROL",
    "payload": {
      "control": "CAR_DOORLOCK",
      "value": "O",
      "timeoutMs": 8000
    }
  }
  ```
  - 지원 `control`: `CAR_DOORLOCK` (`O`=잠금, `F`=해제), `CAR_REMOTESTARTUP` (`O`/`F`), `CAR_TRUNK` (`O`), `CAR_PANIC` (`O`/`F`), `CAR_MUTE` (`O`/`F`), `CAR_VALET` (`O`/`F`), `CAR_AUX_1` (`O`), `CAR_AUX_2` (`O`) 등 (`02_bluetooth_protocol_spec.md` 전체 매핑 지원).
- **Car 동작:**
  1. 중복/만료 검사 (`now - ts > 15000ms` 이면 만료 거절 — 네트워크 지연으로 뒤늦은 시동 방지).
  2. BLE 연결 및 인증(`bleReady`) 확인 → 미연결 시 에러 코드(`ERR_BLE_DISCONNECTED`) 즉시 ACK.
  3. 4바이트 바이너리 프레임 전송 및 8초 타이머 대기 (`e.smali` 동일).
  4. BLE ACK 수신 시 `status` 스냅샷과 함께 `ACK` 전송.
- **Car `ACK`:**
  ```json
  {
    "cmd": "REMOTE_CONTROL",
    "corrId": "<req msgId>",
    "payload": {
      "ok": true,
      "errorCode": 0,
      "reason": "NONE",
      "control": "CAR_DOORLOCK",
      "value": "O",
      "status": { "...": "..." }
    }
  }
  ```

#### C. 하드웨어 이벤트 푸시 (`HW_EVENT`)
- 차량 BLE 모듈에서 `0x61+` 이벤트 수신 시 `Car` 앱이 모듈에 `02 <cmd> 41 FF` ACK를 보낸 뒤, 릴레이로 즉시 푸시:
  ```json
  {
    "type": "EVENT",
    "cmd": "HW_EVENT",
    "payload": {
      "eventType": "Alarm",
      "eventName": "Impact",
      "eventValue": "Weak",
      "status": { "...": "..." }
    }
  }
  ```

---

## 4. `XT+AUTH` 기기 인증 호환성 전략

기존 `Car` 앱(`1.2.6`)은 `Integer.toHexString((IMEI + ANDROID_ID).hashCode())`를 생성해 BLE 모듈에 `XT+AUTH<hex>`를 보냅니다.
신규 Android 기기에서는 보안 정책상 IMEI 조회가 차단되므로 다음 3단계 전략을 적용합니다:

1. **현장 로그 추출 우선:** 차량 방문 시 기존 폰에서 채집한 `btsnoop_hci.log`에서 `XT+AUTH` 실제 문자열을 확인.
2. **설정 주입 지원:** 신규 `Car` 앱의 `bleAuthId` 필드에 기존 폰의 `<hex>` 값을 그대로 입력/저장하여 전송할 수 있게 설계.
3. **모듈 동작 검증:** 만약 차량 모듈이 새 폰의 임의 `bleAuthId`를 거부(`OK+AUTH0` 등)하더라도 기존 값을 주입해 즉시 호환 가능하며, 임의 ID를 수락한다면 앱 최초 실행 시 랜덤 8자리 Hex ID를 생성해 `EncryptedSharedPreferences`에 영구 저장합니다.
