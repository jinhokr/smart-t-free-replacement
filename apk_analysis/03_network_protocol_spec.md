# 03. 기존 네트워크 및 서버 중계 프로토콜 분석

> 출처: `Car/e/d/{a,b}.smali`, `Car/e/c/a.smali`, `User/f/c/{b,c}.smali`, `SmartTFreeService.smali`

---

## 1. 연결 정보

- **기존 제조사 중계 서버:** `222.122.43.87:19101` (`0x4a9d`) (TCP Raw Socket)
- **연결 타임아웃:** Connect `5000ms`, Read SoTimeout `70000ms` (`0x11170`)
- **이미지 업로드 HTTP:** `http://222.122.43.87/file/upload/image/` (`Car/e/b/a.smali`)

---

## 2. TCP 패킷 프레이밍 (`EzCar10`)

`Car`와 `User` 모두 동일한 TCP 스트림 프레이밍을 사용합니다 (`Car/e/d/b.smali`, `User/f/c/c.smali`).

```text
+------------------+------------+------------+--------------------------------------+-------------------+
| Magic + Reserved | Flags/Type | PayloadLen | Body (JSON Block + Binary Block)     | Checksum (XOR16)  |
| 8 bytes          | 4 bytes BE | 4 bytes BE | PayloadLen - 2 bytes                 | 2 bytes BE        |
| "EzCar10\x00"    | int32      | int32      | [jsonLen(4B) + json] [+ binLen+bin]  | uint16            |
+------------------+------------+------------+--------------------------------------+-------------------+
|<--------------- 16 bytes header ------------>|<------------- PayloadLen bytes ------------------------->|
```

### 2.1 헤더 필드 (총 16바이트)
- **Offset `0..6` (7B):** ASCII `"EzCar10"`
- **Offset `7` (1B):** `0x00` (단, 송신 코드에서 index `16`을 0으로 채우는 등 padding; 수신 파서에서는 `0..6`만 `"EzCar10"` 비교 후 `8..11`, `12..15`를 Big-Endian int32로 읽음)
- **Offset `8..11` (4B BE):** `Flags/Type`
  - `0x00010000` (`1 << 16`): JSON 블록 포함
  - `0x00020000` (`1 << 17`): Binary 블록 포함 (이미지 데이터 등)
  - `0x00100000` (`1 << 20`): JSON 블록 AES 암호화 적용 (`Car`는 `true`, `User`는 `false`로 설정됨)
  - `0x20000000`: 요청 방향 플래그 (`User` 요청 시 `0x20010000` 등 사용)
  - `0x40000000`: `LogIn`, `LogOut`, `NotiEvent`, `UpdateCarStatus` 등
  - `0x80000000` / `0xC0000000`: `Car` 응답 시 `| 0x80010000` (실패) 또는 `| 0xC0010000` (성공)
- **Offset `12..15` (4B BE):** `PayloadLen` (전체 패킷 길이 - 16바이트)

### 2.2 바디 및 체크섬
- **JSON 블록 (`Flags & 0x10000`):**
  - `jsonLen` (4바이트 BE) + `jsonBytes` (`jsonLen` 바이트)
- **암호화 방식 (`Flags & 0x100000`, `Car/e/c/a.smali`):**
  - 알고리즘: `AES` (Java 기본 `AES/ECB/PKCS5Padding`)
  - 키 (16바이트 UTF-8): `"iEzCarsmartTfree"`
  - 인코딩: Base64 (`android.util.Base64.NO_WRAP`, flag `2`)
- **체크섬 (끝 2바이트 BE):**
  - Offset `16`부터 `패킷끝 - 2` 직전까지 2바이트씩 Big-Endian 16-bit XOR 누적 (홀수 길이 시 마지막 바이트를 상위 바이트 `<< 8`로 XOR).
- **Keep-Alive 패킷 (`d()`):**
  - 30초(`30000ms`) 경과 시 18바이트 빈 패킷 전송 (`Flags = 0`, `PayloadLen = 2`, `Checksum = 0x0000`), `70000ms` 초과 시 연결 종료.

---

## 3. JSON 메시지 주요 `CMD` 목록

| `CMD` | 방향 | 주요 필드 |
| :--- | :--- | :--- |
| `LogIn` | Car/User → Server | `ID`, `PASSWORD`, `DTYPE`(`"C"`/`"U"`), `FCMID`, `PLATFORM`, `OSVER`, `MODELNO`, `APPVER` |
| `LogOut` / `ForceLogOut` | 양방향 | `ID`, `DTYPE` |
| `ReqCarStatus` | User → Car → User | `CARDATA` 비트마스크 (`1`=상태, `2`=옵션?, `4`=옵션, `8`=예약/안전설정, `16`=GPS) |
| `ReqCarTabStatus` | User → Car → User | `CARDATA` (`& ~6` 필터링 후 조회) |
| `UpdateCarStatus` | Car → User | `CARDATA`, `CAR_STATUS` (온도 `CAR_TEMP`, 전압 `CAR_VOLTAGE` 포함), `CAR_GPS` |
| `RemoteControl` | User → Car → User | `CONTROLNAME` (`CAR_DOORLOCK`, `CAR_REMOTESTARTUP`, `CAR_TRUNK` 등), `CONTROLVALUE` (`"O"`, `"F"`) → 응답 `RESPONSE`(`"OK"`/`"FAIL"`), `ERRORCODE`, `REMOCONERROR` |
| `ChangeOption` | User → Car → User | `CAR_OPTION` (`CAR_STARTUP_TIME`, `CAR_ALERT_TIME`, `CAR_TURBO_TIME`, `CAR_WARMINGUP`, `CAR_LOWBAT_TIME`, `PICTURE_OPTION`) |
| `ChangeSetting` | User → Car → User | `CAR_SETTING` (`RESERVED_STARTUP`, `RESERVED_TIME`, `RESERVED_WEEK`, `RESERVED_EVERY_WEEK`, `SAFE_AREA`, `SAFE_LATITUDE`, `SAFE_LONGITUDE`) |
| `NotiEvent` | Car → Server/User | `EVENTTYPE`, `EVENTNAME`, `EVENTVALUE`, `DATETIME`, `FILEPATH`, `FILESIZE` |
| `ReqCaptureImage` | User → Car | `CANCEL` (`"R"`/`"C"`) |

---

## 4. 대안 시스템 설계에의 시사점

1. 기존 `EzCar10` 바이너리 TCP 프레이밍과 고정 키(`iEzCarsmartTfree`) AES-ECB 암호화는 **제조사 서버와의 호환을 위한 레거시 포맷**이므로, 자체 구축하는 대안 시스템에서는 그대로 복제할 필요가 없습니다.
2. 대신 기존 앱이 사용하던 **JSON 도메인 모델(`CMD`, `CAR_STATUS`, `CAR_OPTION`, `CAR_SETTING`, `CONTROLNAME`/`CONTROLVALUE`, `ERRORCODE`)** 을 참고하여 TLS(WSS/MQTTS) 또는 WireGuard(Tailscale) 위에서 동작하는 현대적 JSON 프로토콜로 대체하는 것이 보안과 유지보수 면에서 훨씬 안전합니다.
