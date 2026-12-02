# Smart Car & Smart User (이지카 스마트 T 프리 대안 앱)

Play 스토어에서 내려가고 최신 안드로이드에서 백그라운드 종료·연결 끊김이 심한 구형 `Smart T free Car (1.2.6)` · `User (1.2.9)`를 대체하기 위해 **Android 7.0 ~ 15+ (`minSdk 24` / `targetSdk 34`) 기준으로 처음부터 새로 작성한 오픈소스 프로젝트**입니다.

---

## 다운로드 (APK)

- **최신 버전 다운로드:** [GitHub Releases](../../releases/latest)
  - 차량 거치폰용: `SmartCar_v1.0.1.apk` (`Smart Car` / `스마트카`)
  - 사용자 본폰용: `SmartUser_v1.0.0.apk` (`Smart User` / `스마트유저`)

> 기존 이지카 회사 서버(`기존 서버`)와 프로토콜이 호환되므로 **차량 폰에만 `Smart Car`를 설치하고 본폰은 기존 공식 앱을 그대로 쓰거나, 양쪽 모두 새 앱을 설치해 사용**할 수 있습니다. (개인 중계 서버 전환도 지원)

---

## 문서 안내

- [사용 설명서 (설치 · 초기 연결 · 사용법 · FAQ)](docs/06_community_release_post_draft.md)
- [차량용 공기계 추천 및 마지노선 가이드](docs/05_car_phone_recommendation_guide.md)
- [개인 중계 서버(VPS) 구축 가이드](docs/03_gcp_vps_and_apk_setup_guide.md)
- [프로토콜 분석 및 BLE 패킷 검증 문서](apk_analysis/02_bluetooth_protocol_spec.md)

---

## 주요 기능

### `Smart Car` (`car_app/`, 차량용 공기계)
- **상시 백그라운드 유지:** `Foreground Service(connectedDevice|location)`, 부팅 자동 시작, `WorkManager` 15분 주기 생존 점검, 지수 백오프 BLE 자동 재연결
- **불필요한 화면 켜짐 제거:** 통신·KeepAlive마다 화면이 켜지지 않음
- **스마트 충전 보호:** 폰 배터리 잔량(충전 시작/중단 범위), 고온 보호 차단, 차량 11.8V 저전압 차단 기준으로 차량 USB 충전 전원 제어
- **주행 중 직전 위치 저장 (ON/OFF):** 시동(IG1) ON 주행 중에만 마지막 정확한 야외 GPS를 저장해 지하주차장 진입 후에도 직전 위치·경과 시간 안내 (주차 중 GPS 대기 전력 0%)
- **절전 강한 기기 대응 (`v1.0.1`):** Android 12~15 `FUSED_PROVIDER` 조회, 최대 8.5초 정밀 GPS 우선 대기, 선택형 `위치 조회 시 화면 잠깐 깨우기` 스위치(기본 OFF)

### `Smart User` (`user_app/`, 사용자 폰)
- **원격 제어 & 상태 확인:** 문 잠금/열림, 트렁크, 원격 시동 켜기·끄기(완료 2회 진동 및 전압 재조회), 발렛, AUX 1·2, 주행 중(`키 ON`) 오작동 방지 잠금
- **상단 알림바 빠른 제어:** 알림창을 내려 `[잠금] [열림] [시동]` 바로 실행 (원하지 않으면 설정에서 끄기 가능)
- **내차 위치 지도:** 인앱 지도(Leaflet/OSM) + 한글 주소 + 외부 내비/지도 앱 연동
- **차량 옵션 · 버튼 커스터마이징:** BCM 스위치/옵션 기억, 자주 쓰지 않는 하단 버튼 숨기기
- **계정 관리:** `기존 서버` 회원가입, 아이디 찾기, 비밀번호 찾기 지원

---

## 저장소 구성

| 폴더 | 설명 |
| :--- | :--- |
| `car_app/` | `Smart Car` Kotlin Android 프로젝트 (`com.ucom.smartlink.car`) |
| `user_app/` | `Smart User` Kotlin Android 프로젝트 (`com.ucom.smartlink.user`) |
| `server/` | 자체 `EzCar10` 호환 Python 3 개인 중계 서버 |
| `docs/` | 사용 설명서, 추천 공기계, 개인 서버 구축 가이드, 작업 정리 |
| `apk_analysis/` | BLE / `EzCar10` TCP 프로토콜 역공학 및 패킷 검증 스펙 |

---

## 직접 빌드 방법

> 개인 `local.properties`와 배포 서명 키스토어(`keystore/`)는 보안상 저장소에 포함되어 있지 않습니다.  
> 각 프로젝트의 `local.properties`에 `sdk.dir=<Android SDK 경로>`만 지정하면 바로 빌드할 수 있습니다.

```bash
# Smart Car 테스트 및 빌드
./car_app/gradlew -p car_app testDebugUnitTest assembleRelease

# Smart User 테스트 및 빌드
./user_app/gradlew -p user_app testDebugUnitTest assembleRelease
```

---

## 면책 안내
개인 환경과 실차 테스트를 바탕으로 제작된 커뮤니티 오픈소스 프로젝트입니다. 설치 및 사용에 따른 책임은 사용자 본인에게 있으며, APK 직접 설치가 염려되신다면 소스코드를 직접 검토 후 빌드해 사용하실 수 있습니다.
