# 이지카 스마트 T 링크(`Smart Car` & `Smart User`) 프로젝트 정리

> 최종 업데이트: 2026-12-02  
> 현재 빌드: **`Smart Car v1.0.1`** (`car_app/`, `versionCode 7`) · **`Smart User v1.0.0`** (`user_app/`, `versionCode 6`)  
> 배포 APK: [`dist/SmartCar_v1.0.1.apk`](dist/SmartCar_v1.0.1.apk) · [`dist/SmartUser_v1.0.0.apk`](dist/SmartUser_v1.0.0.apk) (공통 릴리즈 키스토어 서명 완료)

---

## 1. 프로젝트 개요 및 현재 상태

- **목적:** Play 스토어에서 내려가고 유지보수가 중단된 `Smart T free Car (1.2.6)` · `User (1.2.9)`를 대체해, 최신 Android(14/15+)에서도 백그라운드 종료·권한 오류 없이 안정적으로 동작하는 차량/사용자 앱 제공.
- **검증 완료 영역 (재확인 불필요):**
  - **BLE 하드웨어 프로토콜:** 실차 패킷 46프레임 확보 및 검증 완료 ([02_bluetooth_protocol_spec.md](apk_analysis/02_bluetooth_protocol_spec.md), [05_real_car_packet_verification.md](apk_analysis/05_real_car_packet_verification.md)).
  - **네트워크(`EzCar10`) 프로토콜:** TCP `:19101` (`Car` AES-128-ECB / `User` 평문 JSON) 및 `CheckID`/`AddUser`/`FindID`/`FindPW`/`CARDATA=16` GPS 규격 검증 완료 ([03_network_protocol_spec.md](apk_analysis/03_network_protocol_spec.md)).
  - **백그라운드 생존:** 샤오미/갤럭시(S10e, S25 Android 15)에서 화면 OFF 장시간 방치 시 강제 종료·불필요한 화면 켜짐 없이 동작 확인.
  - **자체 중계 서버 가이드:** Python 3 단독 릴레이(`server/ezcar10_relay.py`) 및 GCP VPS 구축 절차는 [03_gcp_vps_and_apk_setup_guide.md](docs/03_gcp_vps_and_apk_setup_guide.md)에 분리 보관.

---

## 2. 문서 · 폴더 맵 (정리 후 기준)

| 경로 | 역할 | 비고 |
| :--- | :--- | :--- |
| `car_app/` | **`Smart Car` (`스마트카`)** Kotlin 앱 (`com.ucom.smartlink.car`) | 앰버 골드 테마, BLE 브리지 · 스마트 충전 · 온디맨드 GPS |
| `user_app/` | **`Smart User` (`스마트유저`)** Kotlin 앱 (`com.ucom.smartlink.user`) | 코발트 블루 테마, 원격 제어 · 상태/알림 · 인앱 지도 · 계정 관리 |
| `server/` | 자체 `EzCar10` 호환 Python 중계 서버 | 개인 서버 운영 시 사용 |
| `apk_analysis/` | 원본 앱 역공학 및 실차 패킷 스펙 (`01`~`05`) | 기술 레퍼런스 보존 |
| `docs/03_gcp_vps_and_apk_setup_guide.md` | 개인 중계 서버(VPS) 구축 가이드 | 개인 서버 사용자용 안내 |
| `docs/04_smart_user_app_plan.md` | **`Smart User` UX 사양 & 1차 배포 통합 작업표** | 배포 직전 UI/코드 수정 백로그 통합 관리 |
| `docs/05_car_phone_recommendation_guide.md` | **차량용 공기계 추천 · 마지노선 가이드** | 배포 글 복사용 초보자 추천 폰·제조사별 주의사항 |
| `docs/06_community_release_post_draft.md` | **`Smart Car` / `Smart User` 사용 설명서** | 설치·초기 연결·사용법·추천 공기계·FAQ 통합 안내서 |
| `Car/`, `User/`, `build_apk/` | 구형 APK 디컴파일 및 패치 백업 | 참고용 보존 (수정 안 함) |

> **정리 가능(초기 검토용/완료된 구 문서):** `docs/01_communication_prototype_architecture.md`(초기 WebSocket 구상), `docs/02_car_app_modern_android_architecture.md`(구현 전 설계안), `docs/블루투스_패킷_채집_가이드.md`(패킷 채집 완료됨)는 현재 코드에 모두 반영·대체되어 추후 삭제해도 무방함.

---

## 3. 배포 버전 기본 원칙 (v1.0.0 적용 완료)

1. **초기 기본 서버:** 최초 설치 시 `Car`/`User` 모두 **`기존 서버` ↔ `개인 서버`** 중 **`기존 서버`(COMPANY)**가 기본 선택됨.
2. **개인 정보·인프라 비노출:**
   - `기존 서버` 모드에서는 로그인/설정/회원가입/상태 텍스트 전체에서 **회사 서버 IP·포트 및 회사명(`회사 서버`)을 숨김**.
   - `v1.0.0` 빌드에서 **개인 서버 기본 주소(`""`) 및 개인 BLE 인증 ID 하드코딩을 완전 제거**함(커뮤니티 배포용 클린 빌드).
   - 릴리즈 키스토어(`keystore/smartlink_release.jks`)로 서명되어 추후 패치 버전도 삭제 없이 덮어쓰기 업데이트 가능.
3. **`Smart Car` & `Smart User` 세부 사양 · 반영 내역 · 패치 기록:**  
   중복 관리를 없애기 위해 [`docs/04_smart_user_app_plan.md`](docs/04_smart_user_app_plan.md) 로 일원화함 (`v1.0.1` 위치 조회 보완 내역 포함).
