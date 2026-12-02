# 02. 블루투스(BLE GATT) 및 차량 모듈 통신 프로토콜 명세

> 출처: `Car/smali/com/ieasycar/smarttfree/car/c/b/a.smali`, `b.smali`, `service/a/{a,b,c,d,e}.smali`, `res/values/strings.xml`

---

## 1. BLE 검색 및 GATT 구조

### 1.1 스캔 필터 대상 기기명 (`b.smali`, `strings.xml`)
- `EasyFree01` (`device_ble_type_name_easyfree`)
- `EeasyFree01` (`device_ble_type_name_wrong_name` — 구형/특정 펌웨어 오타 대응)

### 1.2 GATT UUID (`c/b/a.smali`)
| 용도 | UUID | 비고 |
| :--- | :--- | :--- |
| **Primary Service** | `0000FFE0-0000-1000-8000-00805F9B34FB` | 필수 서비스 (미존재 시 연결 해제) |
| **TX / RX Characteristic** | `0000FFE1-0000-1000-8000-00805F9B34FB` | `a.b` (Write) 및 `a.d` (Notify) 모두 동일 UUID 사용 |
| **보조 상수 (`a.c`)** | `0000FFE2-0000-1000-8000-00805F9B34FB` | 코드 내 상수 정의되어 있으나 실제 read/write에는 `FFE1` 사용 |
| **CCCD Descriptor** | `00002902-0000-1000-8000-00805f9b34fb` | `ENABLE_NOTIFICATION_VALUE` (`0x01, 0x00`) 기록으로 Notify 활성화 |
| **Service Changed** | Service `00001801-...` / Char `00002A05-...` | 본딩 기기일 경우 Indication 활성화 시도 |

### 1.3 연결 및 초기화 시퀀스 (`c/b/a$2.smali`, `service/a/e$7.smali`)
1. `device.connectGatt(context, autoConnect=true, callback)` (`a.a()`가 `true` 반환)
2. `onConnectionStateChange(STATE_CONNECTED)` → 1000ms 지연 후 `gatt.discoverServices()` 호출
3. `onServicesDiscovered` → `0000FFE0` 서비스 확인 → `0000FFE1` Characteristic에 Notification 활성화 (`writeDescriptor(0x01, 0x00)`)
4. `onDescriptorWrite` 완료 (`onDeviceReady()`) → 즉시 `sendBLELoggerin()` (`e.p()`) 호출하여 **인증 문자열 전송**

---

## 2. 모듈 인증 (AT 스타일 텍스트 명령)

### 2.1 인증 패킷 (`service/a/e.smali` `r()`, `p()`)
- **TX (UTF-8 문자열):**
  ```text
  XT+AUTH<nDeviceId>
  ```
- **`<nDeviceId>` 생성 로직 (`e.r()`):**
  ```java
  String raw = telephonyManager.getDeviceId() + Settings.Secure.getString(cr, "android_id");
  String nDeviceId = Integer.toHexString(raw.hashCode());
  ```
- **RX 응답 (`e.a([B)`):**
  - 패킷이 `"OK+"` (`0x4F, 0x4B, 0x2B`)로 시작하고 길이 > 6인 경우 텍스트 응답으로 파싱:
    - `OK+AUTH1` 또는 `OK+AUTH:1` → 인증 성공 (`DEVICE_READY`)
    - `OK+PWDOK` → 인증 성공 (`DEVICE_READY`)
    - `OK+AUTH...` (그 외 값) → 인증 실패 (`DEVICE_AUTH_FAIL`, 연결 종료 및 저장된 BD Address 삭제)
    - `OK+CHGOK` / `OK+CHARGER...` / `OK+CHAGER...` → 충전기 제어 응답 (`XT+CHARGER0` / `XT+CHARGER1`)

> [!IMPORTANT]
> **신규 Car 앱 개발 시 주의점 (Android 10+ IMEI 제한 & 단말 교체):**
> Android 10(API 29) 이상에서는 일반 앱이 `TelephonyManager.getDeviceId()`(IMEI)에 접근할 수 없습니다.  
> 차량의 BLE 모듈이 최초 등록된 `nDeviceId`만 허용하는 화이트리스트 방식인지, 아니면 아무 `nDeviceId`나 수락/재등록하는지 **차량 현장 테스트(`btsnoop_hci.log`)에서 반드시 확인**해야 합니다. 기존 폰의 `nDeviceId`만 허용한다면, 기존 폰의 `btsnoop_hci.log`에서 추출한 `XT+AUTH...` 값을 신규 Car 앱 설정값으로 주입하면 그대로 통과할 수 있습니다.

---

## 3. 제어 / 상태 조회 프레임 (4바이트 바이너리 TX)

모든 바이너리 요청은 **4바이트 고정 길이**이며 `0x02`로 시작하고 `0xFF`로 끝납니다 (`service/a/d.smali`).

```text
[0x02] [CMD] [ARG] [0xFF]
```

### 3.1 원격 제어 및 상태 조회 명령 (`d.a(String name, String value)`)

| 제어명 (`CONTROLNAME`) | CMD (Byte 1) | ARG (Byte 2) | 비고 |
| :--- | :--- | :--- | :--- |
| `CAR_DOORLOCK` | `0x44` (`'D'`) | `0x4C` (`'L'`) if `"O"` else `0x55` (`'U'`) | `"O"`=잠금(`L`), 그 외=해제(`U`) |
| `CAR_STARTUP` / `CAR_REMOTESTARTUP` | `0x45` (`'E'`) | `0x4F` (`'O'`) if `"O"` else `0x46` (`'F'`) | 원격 시동 ON(`O`) / OFF(`F`) |
| `CAR_TRUNK` | `0x54` (`'T'`) | `0x4F` (`'O'`) | 트렁크 열기 |
| `CAR_AUX_1` | `0x55` (`'U'`) | `0x4F` (`'O'`) | AUX 1 (앱 로직상 1초 간격 2회 재시도 루틴 있음) |
| `CAR_AUX_2` | `0x56` (`'V'`) | `0x4F` (`'O'`) | AUX 2 (앱 로직상 1초 간격 2회 재시도 루틴 있음) |
| `CAR_STATUS` | `0x53` (`'S'`) | `0x4F` (`'O'`) | 전체 상태 조회 (온도/전압 포함) |
| `CAR_TAB_STATUS` | `0x57` (`'W'`) | `0x4F` (`'O'`) | 탭 상태 조회 (빠른 상태 확인) |
| `CAR_MUTE` | `0x4D` (`'M'`) | `0x4F` (`'O'`) / `0x46` (`'F'`) | 무음 모드 |
| `CAR_VALET` | `0x5A` (`'Z'`) | `0x4F` (`'O'`) / `0x46` (`'F'`) | 발렛 모드 |
| `CAR_PANIC` | `0x50` (`'P'`) | `0x4F` (`'O'`) / `0x46` (`'F'`) | 패닉(경보음) |
| `CAR_AUTOLOCK` | `0x41` (`'A'`) | `0x4F` (`'O'`) / `0x46` (`'F'`) | 오토 도어락 |
| `CAR_SMARTDOOR` | `0x4C` (`'L'`) | `0x4F` (`'O'`) / `0x46` (`'F'`) | 스마트 도어 |
| `CAR_DRIVELOCK` | `0x52` (`'R'`) | `0x4F` (`'O'`) / `0x46` (`'F'`) | 주행 중 도어잠금 |
| `CAR_IMPACT` | `0x48` (`'H'`) | `0x4F` (`'O'`) / `0x46` (`'F'`) | 충격 감지 |
| `CAR_STARTUPBLOCK` | `0x49` (`'I'`) | `0x4F` (`'O'`) / `0x46` (`'F'`) | 시동 차단 |
| `CAR_BARRING_PENALTY` | `0x43` (`'C'`) | `0x4F` (`'O'`) / `0x46` (`'F'`) | 도난 방지 관련 설정 |
| `CAR_TURBO` | `0x42` (`'B'`) | `0x4F` (`'O'`) / `0x46` (`'F'`) | 후열(터보) 기능 |

### 3.2 옵션 조회 / 변경 (`d.a(boolean isSet, byte optionByte)`)
- **패킷:** `[0x02, 0x4F ('O'), argByte, 0xFF]`
  - 조회 (`isSet=false`): `argByte = optionByte & 0x7F`
  - 변경 (`isSet=true`): `argByte = optionByte | 0x80`
- **옵션 바이트 비트맵 (`service/a/a.smali`):**
  - **Bit 0 (`0x01`):** `CAR_STARTUP_TIME` (1이면 `10`분, 0이면 `20`분)
  - **Bit 1 (`0x02`):** `CAR_TURBO_TIME` (1이면 `1`, 0이면 `2`)
  - **Bit 3 (`0x08`):** `CAR_ALERT_TIME` (1이면 `60`초, 0이면 `30`초)
  - **Bits 4..5 (`0x30`):** `CAR_LOWBAT_TIME` (`0x00`→0, `0x10`→1, `0x20`→2, `0x30`→3)
  - **Bit 2, 6 (`0x44`):** `CAR_WARMINGUP` (`0x00`→0, `0x04`→7, `0x40`→10, `0x44`→15)

### 3.3 이벤트 수신 ACK (`d.a(byte eventCmd, boolean ok)`)
- 모듈로부터 이벤트(`CMD >= 0x61`) 수신 시 앱이 모듈로 회신:
  - `[0x02, eventCmd, 0x41 ('A') if ok else 0x4E ('N'), 0xFF]`

---

## 4. 모듈 응답 및 이벤트 프레임 (8바이트 이상 바이너리 RX)

모듈로부터 수신되는 바이너리 프레임 구조 (`service/a/e.smali` `a([B)`):

```text
Offset:  0      1      2       3      4        5        6         7
Value:  0x02  [CMD]  [RES]   0x03  [STAT1]  [STAT2]  [DETAIL]  [0xFF | 0xFE]
```

- 검증 조건: `length >= 8`, `data[0] == 0x02`, `data[3] == 0x03`, `(data[7] == 0xFF || data[7] == 0xFE)`

### 4.1 `data[1] < 0x61` (명령에 대한 ACK 응답)
- **`data[1] == 0x4F ('O')`**: 옵션 응답 → `data[4]` = optionByte, `data[5]` = BCM version
- **`data[1] == 0x53 ('S')` or `0x57 ('W')`**: 상태 조회 응답 → `data[4]`=`status1`, `data[5]`=`status2`.
  - `data[1] == 'S'`일 때 `data[6]` 해석:
    - `data[7] == 0xFF (-1)`인 경우 → **실내 온도 (`CAR_TEMP`)**:
      - `data[6] == 0xFF`: `-100` (미지원/센서없음)
      - `(data[6] & 0x80) == 0x80`: `-(data[6] & 0x7F)` (영하)
      - 그 외: `data[6]` (영상 °C)
    - `data[7] != 0xFF` (예: `0xFE`)인 경우 → **배터리 전압 (`CAR_VOLTAGE`)**:
      - `0xA0 <= data[6] <= 0xFF` (`-96 .. -1`): `-1.0f` (미측정)
      - 그 외: `(data[6] & 0xFF) * 0.1f` (예: `124` → `12.4V`)
- **그 외 제어 ACK (`'D'`, `'E'`, `'T'` 등):**
  - `data[2] == 0x41 ('A')` → 성공 (`errorCode = 0`)
  - `data[2] == 0x4E ('N')` → 실패. `errorCode = data[6]` (단 `data[6] == 0`이면 `e.b(status1, status2)`로 사유 추정:
    - `status1 & 0x04` → `1` (이미 시동 중)
    - `status2 & 0x10` → `2` (IG1 ON)
    - `status1 & 0x01` → `3` (도어 열림)
    - `status2 & 0x04` → `4` (트렁크 열림)
    - `status1 & 0x10` → `6` (후드 열림)
    - 그 외 → `8`)

### 4.2 `data[1] >= 0x61` (모듈 자발적 이벤트)
수신 즉시 `[0x02, data[1], 0x41, 0xFF]` ACK 회신 및 `status1=data[4]`, `status2=data[5]`, `detail=data[6]` 갱신:

| `data[1]` | 이벤트 타입 / 이름 | `data[2]` (및 `data[6]`) 해석 |
| :--- | :--- | :--- |
| `0x62` (`'b'`) | `LowBatteryStartup` | `'s'`=Success, `'f'`=Fail, `'A'`&(d6==0)=Success |
| `0x63` (`'c'`) | `Alarm` / `UserCall` | `'s'`=Success, `'f'`=Fail, `'A'`&(d6==0)=Success |
| `0x64` (`'d'`) | `Alarm` / `AutoDoorLock` | `'l'`=Lock, 그 외=Unlock |
| `0x65` (`'e'`) | `RemoteStartup` / `ReservedStartup` / `EmergencyGuard` | `'s'`=Success, `'f'`=Fail (`data[2]=='A'`이면 무시) |
| `0x6b` (`'k'`) | `Alarm` / `Impact` | `'w'`=Weak, 그 외=Strong |
| `0x6f` (`'o'`) | `Alarm` / `OutOfBound` | `0`→"0", `1`→"100", `2`→"1000", 그 외→"10000" |
| `0x70` (`'p'`) | `Alarm` / `EmergencyGuard` | `"On"` |
| `0x72` (`'r'`) | `Alarm` / `CheckConnection` | `"Disconnected"` |
| `0x76` (`'v'`) | `Alarm` / `Intrusion` | `'d'`=Door, `'t'`=Trunk, 그 외=Bonnet |

---

## 5. 상태 바이트 비트필드 (`service/a/b.smali`)

### `status1` (`data[4]`)
| 비트 마스크 | JSON 키 | 값 (`1` / `0`) | 의미 |
| :--- | :--- | :--- | :--- |
| `0x01` (Bit 0) | `CAR_DOOR` | `"O"` / `"C"` | 도어 열림/닫힘 |
| `0x02` (Bit 1) | `CAR_DOORLOCK` | `"O"` / `"F"` | 도어 잠금 상태 |
| `0x04` (Bit 2) | `CAR_STARTUP` | `"O"` / `"F"` | 엔진 시동 상태 (`isEngineOn`) |
| `0x08` (Bit 3) | `CAR_REMOTESTARTUP` | `"O"` / `"F"` | 원격 시동 상태 |
| `0x10` (Bit 4) | `CAR_HOOD` | `"O"` / `"C"` | 본넷(후드) 열림/닫힘 |
| `0x20` (Bit 5) | `CAR_TURBO` | `"O"` / `"F"` | 터보(후열) 상태 |
| `0x80` (Bit 7) | `CAR_MUTE` | `"O"` / `"F"` | 무음 모드 |

### `status2` (`data[5]`)
| 비트 마스크 | JSON 키 | 값 (`1` / `0`) | 의미 |
| :--- | :--- | :--- | :--- |
| `0x01` (Bit 0) | `CAR_IMPACT` | **`"F"` / `"O"`** | 충격 감지 활성화 (**반전**: bit=1이면 `"F"`, bit=0이면 `"O"`) |
| `0x02` (Bit 1) | `CAR_AUTOLOCK` | `"O"` / `"F"` | 오토 도어락 |
| `0x04` (Bit 2) | `CAR_TRUNK` | `"O"` / `"C"` | 트렁크 열림/닫힘 |
| `0x08` (Bit 3) | `CAR_DRIVELOCK` | `"O"` / `"F"` | 주행 잠금 |
| `0x10` (Bit 4) | `CAR_IG1` | `"O"` / `"F"` | IG1 전원 상태 |
| `0x20` (Bit 5) | `CAR_SMARTDOOR` | `"O"` / `"F"` | 스마트 도어 |
| `0x40` (Bit 6) | `CAR_VALET` | `"O"` / `"F"` | 발렛 모드 |
| `0x80` (Bit 7) | `CAR_ALERT` | `"O"` / `"F"` | 경계 상태 |
