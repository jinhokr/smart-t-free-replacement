# 04. `Car/` · `User/` 디컴파일 폴더 전체 구조 및 기능 분석

> 분석 일시: 2026-11-25  
> 대상 폴더: [`./Car`](file:///mnt/d/dev/smart%20T%20free/Car), [`./User`](file:///mnt/d/dev/smart%20T%20free/User)

기존 [`01_source_inventory.md`](file:///mnt/d/dev/smart%20T%20free/apk_analysis/01_source_inventory.md)~[`03_network_protocol_spec.md`](file:///mnt/d/dev/smart%20T%20free/apk_analysis/03_network_protocol_spec.md)가 **BLE/USB/TCP 통신 프로토콜**에 집중했다면, 본 문서는 두 디컴파일 폴더에 포함된 **전체 디렉토리 구조, UI/화면, 리소스/에셋, 로컬 DB, 서드파티 SDK, 부가 기능(카메라·GPS·FCM·고객지원 등)**을 정리합니다.

---

## 1. 폴더 형태 및 기본 메타데이터

두 폴더 모두 원본 `.apk` 바이너리는 포함하지 않으며, **`Apktool_M` (apktool `2.4.0-261120`)**으로 디컴파일된 완전한 리소스 + Smali 트리입니다.

| 구분 | [`Car/`](file:///mnt/d/dev/smart%20T%20free/Car) | [`User/`](file:///mnt/d/dev/smart%20T%20free/User) | 확인 출처 |
| :--- | :--- | :--- | :--- |
| **총 파일 수** | **1,847개** | **6,504개** (MultiDex + Play Services 다수 포함) | 디렉토리 전수 확인 |
| **원본 APK 파일명** | `smart T free Car 1.2.6 20180427_src.apk` | `smart T free User 1.2.9 20180911_src.apk` | [`Car/apktool.json`](file:///mnt/d/dev/smart%20T%20free/Car/apktool.json), [`User/apktool.json`](file:///mnt/d/dev/smart%20T%20free/User/apktool.json) |
| **패키지명** | `com.ieasycar.smarttfree.car` | `com.ieasycar.smarttfree.user` | [`Car/AndroidManifest.xml`](file:///mnt/d/dev/smart%20T%20free/Car/AndroidManifest.xml), [`User/AndroidManifest.xml`](file:///mnt/d/dev/smart%20T%20free/User/AndroidManifest.xml) |
| **버전 / SDK** | `1.2.6` (code `26`), `minSdk 19` / `targetSdk 25` | `1.2.9` (code `29`), `minSdk 16` / `targetSdk 25` | `apktool.json` |
| **로컬 디렉토리 구성** | `AndroidManifest.xml`, `apktool.json`, `assets/`, `original/`, `res/`, `smali/`, `unknown/` | 동일 (단 `unknown/`에 multidex·jsr305 메타 파일 추가) | 폴더 구조 |

- **`original/`**: 원본 서명 메타데이터(`CERT.RSA`, `CERT.SF`, `MANIFEST.MF`), 원본 바이너리 `AndroidManifest.xml`, `signature.data` 및 라이브러리 `META-INF/README.md` (`jsoup`) 등이 보관되어 있습니다.
- **`unknown/`**: apktool이 리소스 외 기타 JAR 메타파일(`org/jsoup/nodes/entities-*.properties`, `User`의 `androidsupportmultidexversion.txt`, `build-data.properties`, `jsr305_annotations`)을 분리해 둔 폴더입니다.

---

## 2. `assets/` 및 `res/` 리소스 분석

### 2.1 `assets/` 및 `res/raw/` (폰트·효과음·약관)
| 앱 | 폴더 / 파일 | 내용 및 용도 |
| :--- | :--- | :--- |
| **`Car`** | `Car/assets/fonts/` | `NotoSans-DemiLight.otf`, `NotoSans-Medium.otf` (Calligraphy 기반 전역 커스텀 폰트) |
| **`Car`** | `Car/res/raw/` | `sound_car.mp3` |
| **`User`** | `User/assets/fonts/` | `NotoSans-DemiLight.otf`, `NotoSans-Medium.otf` |
| **`User`** | `User/assets/sound/` | `beep_car.mp3`, `beep_2_car.mp3`, `beep_3_car.mp3` (원격 제어/알림 효과음) |
| **`User`** | `User/assets/terms/` | [`service_terms.txt`](file:///mnt/d/dev/smart%20T%20free/User/assets/terms/service_terms.txt), [`personal_info_terms.txt`](file:///mnt/d/dev/smart%20T%20free/User/assets/terms/personal_info_terms.txt), [`location_service_terms.txt`](file:///mnt/d/dev/smart%20T%20free/User/assets/terms/location_service_terms.txt) — ㈜이지텔레매틱스(SMART T free) 이용약관, 개인정보취급방침, 위치기반서비스 약관 전문 |
| **`User`** | `User/res/raw/` | `sound_car.mp3`, `sound_startup.mp3` |

### 2.2 `res/values/` 및 다국어 리소스
- 두 앱 모두 `res/values-ko/`에 한국어 리소스를 보유하고 있으며, AppCompat / Play Services / Firebase 번들로 인해 수십 개 언어 `values-*` 디렉토리가 함께 포함되어 있습니다.
- `User/res/values/arrays.xml`에는 **전국 12개 지사명 및 전화번호**(`list_branch_name`, `list_branch_phone` — 강남/인천, 서울 강북, 경기 남부/서부, 강원 원주, 충남 대전, 충북 청주, 경북 대구, 경남 부산, 전남 광주, 전북 전주, 제주)가 앱 내부에 하드코딩되어 있습니다.
- `User/res/values/strings.xml`에는 Firebase RTDB URL(`https://smart-t-free-c9527.firebaseio.com`) 등 Play Services 설정 문자열이 포함되어 있습니다.

---

## 3. 포함된 서드파티 라이브러리 (`smali/` 기준)

`smali/` 하위 패키지를 분석한 결과, 프로토콜 외 UI/편의/광고/Firebase 라이브러리가 다수 포함되어 있습니다(일부는 ProGuard/축약 난독화되어 있으나 문자열/클래스 구조로 식별 가능).

| 패키지 | 실체 라이브러리 | 포함 앱 | 역할 |
| :--- | :--- | :--- | :--- |
| `com/a/...` | `net.simonvt.menudrawer.MenuDrawer` | `Car`, `User` | 좌측 슬라이드 드로어 메뉴 |
| `com/b/a/...` | Calligraphy (`uk.co.chrisjenx.calligraphy`) | `Car`, `User` | `attachBaseContext` 훅으로 `NotoSans` 폰트 전역 적용 |
| `org/jsoup/...` | **jsoup** | `Car`, `User` | Google Play 스토어 앱 페이지(`https://play.google.com/store/apps/details?id=...&hl=en`)를 파싱해 `div[itemprop=softwareVersion]`으로 최신 버전 체크 ([`Car/e/a/a.smali`](file:///mnt/d/dev/smart%20T%20free/Car/smali/com/ieasycar/smarttfree/car/e/a/a.smali)) |
| `com/firebase/jobdispatcher/...` | Firebase JobDispatcher | `Car`, `User` | 백그라운드 서비스 주기적 유지/재기동 (`ScheduleJobService`) |
| `com/ieasycar/.../car/c/a/...` | Nordic Android BLE Scanner Compat 스타일 스캔 래퍼 | `Car` | API 19~25 BLE 스캔 호환 레이어 |
| `com/google/android/gms/...` | Google Play Services (**Maps, Places, Cast, Ads, Measurement, AppInvite**) | **`User` 전용** | 안심구역 지도(`MapView`), 광고(`AdActivity`), Google Cast 레이아웃(`mr_*`, `cast_*` 다수 리소스 포함) |
| `com/google/firebase/...` | Firebase (**Messaging(FCM), InstanceId, Auth, Database, Crash**) | **`User` 전용** | 원격 푸시 수신(`MyFirebaseMessagingService`) 및 토큰 관리 |
| `com/slideexpandable/...` | Android SlideExpandableListView | **`User` 전용** | 공지사항/FAQ 펼침 목록 UI |
| `com/wang/avi/...` | AVLoadingIndicatorView (`BallBeatIndicator`) | **`User` 전용** | 제어 응답 대기 오버레이 로딩 애니메이션 |
| `me/relex/circleindicator/...` | CircleIndicator | **`User` 전용** | `activity_image_slider.xml` 다중 사진 슬라이더 페이지 인디케이터 |
| `android/support/b/...` | MultiDex | **`User` 전용** | Play Services 포함으로 인한 메서드 수 초과 대응 |

---

## 4. `Car` 앱 전체 기능 및 UI 분석 (`com.ieasycar.smarttfree.car`)

차량 내 거치/상시 구동용 폰에 설치되는 **BCM 게이트웨이 + 현장 감시 + 시뮬레이터** 앱입니다.

### 4.1 액티비티 및 화면 구성
- **[`SplashActivity`](file:///mnt/d/dev/smart%20T%20free/Car/smali/com/ieasycar/smarttfree/car/SplashActivity.smali)** (`activity_splash.xml`):
  - 런타임 권한 일괄 요청: `READ_PHONE_STATE`, `CAMERA`, `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `BLUETOOTH`, `BLUETOOTH_ADMIN`, `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`
  - 배터리 최적화 예외(`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) 및 **다른 앱 위에 그리기(`SYSTEM_ALERT_WINDOW` / `MANAGE_OVERLAY_PERMISSION`)** 요청
  - Play 스토어 버전 스크래핑 후 자동 로그인 또는 로그인 화면 이동
- **[`Account/LoginActivity`](file:///mnt/d/dev/smart%20T%20free/Car/smali/com/ieasycar/smarttfree/car/Account/LoginActivity.smali)** (`activity_login.xml`):
  - 기존 이지카 회원 계정 로그인 전용(회원가입 안내 문구: `"회원이 아니시면 스마트 T free 사용자용 앱에서 가입하시기 바랍니다."`)
- **[`MainActivity`](file:///mnt/d/dev/smart%20T%20free/Car/smali/com/ieasycar/smarttfree/car/MainActivity.smali)** ([`activity_main.xml`](file:///mnt/d/dev/smart%20T%20free/Car/res/layout/activity_main.xml)):
  - **상단 연결 상태 모니터**: `[BT 모듈] <--- 점선/GIF 애니메이션 ---> [차량용 App.] <--- 점선/GIF ---> [서버]` 3단 연결 상태 표시
  - **등록된 디바이스 카드**: USB 연결 디바이스(`layoutUSBDevices`) 또는 BLE 디바이스(`layoutBLEDevices`) 표시 및 삭제 버튼
  - **BLE 스캔 리스트**: `EasyFree01` / `EeasyFree01` 이름의 주변 BLE 모듈 스캔 및 등록 (`list_scan_device.xml`, 하단 스캔 버튼)
  - **내장 시뮬레이터 UI** ([`include_simulator.xml`](file:///mnt/d/dev/smart%20T%20free/Car/res/layout/include_simulator.xml)): 실차/BT 모듈 없이도 `User Call`, `Shock Weak/Strong`, `Emergency Call`, `Intrusion(Door/Trunk/Bonnet)`, `LowBattery Startup OK/Fail`, `Remote Start Success/Fail`, `Out Of Range` 등 각종 차량 이벤트를 직접 발생시켜 테스트할 수 있는 개발/검증용 패널(`btnMenuSimulator`)이 앱에 내장되어 있음
  - **사이드 메뉴** ([`common_slide_menu.xml`](file:///mnt/d/dev/smart%20T%20free/Car/res/layout/common_slide_menu.xml)): 로그아웃, 설정 초기화, 시뮬레이터 실행(숨김/조건부 표시), 앱 종료, 버전 표시

### 4.2 백그라운드 서비스 및 부가 기능 (`SmartTFreeService` 외)
- **전면 알림(`Foreground Service`)**: [`service/a.smali`](file:///mnt/d/dev/smart%20T%20free/Car/smali/com/ieasycar/smarttfree/car/service/a.smali) (`ID = 0x591`) — BLE/서버 연결 상태별 상단 알림 텍스트 갱신
- **3계층 하드웨어 제어 경로** (`service/a/e.smali`):
  1. **BLE GATT** (`c/b/a.smali`, `0000FFE0`/`0000FFE1`) — 주 통신 경로
  2. **USB Host 보조 통신** (`g/a.smali`) — `VID=0x0101` (`257`), `PID=0x2724` (`10020`) 63바이트 USB 패킷 전송/수신 지원
  3. **시뮬레이터 가상 디바이스** (`e.smali` 내 `processSimulator`)
- **무음 오버레이 카메라 촬영 및 HTTP 업로드** ([`a/a.smali`](file:///mnt/d/dev/smart%20T%20free/Car/smali/com/ieasycar/smarttfree/car/a/a.smali), `device_manager_camera.xml`, [`e/b/a.smali`](file:///mnt/d/dev/smart%20T%20free/Car/smali/com/ieasycar/smarttfree/car/e/b/a.smali)):
  - `WindowManager` 오버레이 뷰 + 구형 `android.hardware.Camera` API(`takePicture`)로 백그라운드에서 전/후면 사진 촬영
  - 촬영된 이미지를 `http://222.122.43.87/file/upload/image/<...>` 로 HTTP 업로드
  - 트리거 조건 4종(`KeyPictureOption` 비트/옵션): 도난 감지, 충격 감지, 사용자 실시간 촬영 요청(`ReqCaptureImage`), 안심구역 이탈
- **GPS + 역지오코딩(Geocoder) + 안심구역(SafeArea)** ([`b/a.smali`](file:///mnt/d/dev/smart%20T%20free/Car/smali/com/ieasycar/smarttfree/car/b/a.smali), `SmartTFreeService.smali`):
  - `LocationManager`(GPS/Network)로 위치 수집, Android `Geocoder`로 주소 변환
  - 설정된 기준 좌표(`KeySafeAreaLatitude`/`Longitude`) 대비 반경(`100m` / `1km` / `10km`) 연속 이탈(10회) 시 이탈 이벤트 전송
- **자체 예약 시동 알람 스케줄러** (`SmartTFreeService` + `AppBroadcastReceiver`):
  - 요일 비트마스크(`KeyReservedStartupWeek`, 기본값 `0x7f`)와 시간(`KeyReservedStartupTime`) 기준으로 AlarmManager 알람 등록 후 차량 시동 명령 실행

### 4.3 `Car` 앱 SharedPreferences 키 ([`car/f/a.smali`](file:///mnt/d/dev/smart%20T%20free/Car/smali/com/ieasycar/smarttfree/car/f/a.smali))
- 계정/로그인: `KeySaveID`, `KeySavePassword`, `KeySaveIDMode`, `KeyAutoLoginMode` (`true`), `KeyConfirmPasswordMode` (`false`)
- 디바이스: `KeyConnectedDeviceDBAddress`, `KeyBCMBDAddress`
- 안심구역: `KeySafeAreaLatitude` (기본 `37.420024`), `KeySafeAreaLongitude` (기본 `126.9257621`), `KeySafeAreaRange` (`0`)
- 예약시동/차단: `KeyReservedStartupTime` (`"0000"`), `KeyReservedStartupWeek` (`127`), `KeyReservedStartupMode` (`false`), `KeyReservedStartupEveryWeek` (`true`), `KeyReservedStartupSavedTime`, `KeyStartupBlockingMode` (`false`)
- 카메라/저장소: `KeyPictureOption` (`3`), `KeyInternalStorage` (`true`), `KeySupportedPictureRearResolution`, `KeySupportedPictureFrontResolution`, `KeyPictureRearResolution` (`"1280 X 720"`), `KeyPictureFrontResolution`, `KeyCameraFlash` (`"off"`), `KeyCameraFront` (`true`)

---

## 5. `User` 앱 전체 기능 및 UI 분석 (`com.ieasycar.smarttfree.user`)

차주 스마트폰용 앱으로, 원격 제어·상태 조회·FCM 알림·안심구역 지도·계정/고객지원 기능을 모두 포함합니다.

### 5.1 액티비티 및 화면 구성 (`User/AndroidManifest.xml` 및 `res/layout/`)
- **초기/메인 흐름**: `SplashActivity` → `account.LoginActivity` → `MainActivity`
- **계정 관리**:
  - `account.addAccount.AddAccountActivity` (`activity_create_account.xml`, `fragment_create_account_terms.xml`, `fragment_create_account.xml`): 약관 3종(`User/assets/terms/*.txt`) 동의 및 신규 회원가입
  - `account.EditAccountActivity` (`activity_edit_account.xml`), `account.ChangePasswordActivity` (`activity_change_password.xml`)
- **푸시 및 이미지 뷰어**:
  - `PushMessageActivity` (`activity_push_popup.xml`): 긴급 알림 팝업 화면
  - `activity_image_slider.xml` (`ViewPager` + `CircleIndicator`): 차량에서 업로드한 이벤트/실시간 사진을 `http://222.122.43.87/file?path=...` 에서 다운로드해 슬라이더로 열람
- **고객지원 (`etc/`)**:
  - [`NoticeActivity`](file:///mnt/d/dev/smart%20T%20free/User/smali/com/ieasycar/smarttfree/user/etc/notice/NoticeActivity.smali) (`activity_notice_list.xml`): TCP `ReqNoticeList`로 서버 공지 수신 + 로컬 SQLite `smartTfreeNoticeTable` 캐싱 (`ActionSlideExpandableListView` 펼침 리스트)
  - `FAQActivity` (`activity_faq_list.xml`): TCP `ReqFAQList` 기반 FAQ 목록 + 카테고리 필터(`All`, `Join`, `Car`, `App`)
  - [`BranchOfficeActivity`](file:///mnt/d/dev/smart%20T%20free/User/smali/com/ieasycar/smarttfree/user/etc/branch/BranchOfficeActivity.smali) (`activity_branch_office_list.xml`): 전국 12개 지사 안내 및 `ACTION_DIAL`(`tel:`) 전화 걸기 연결
  - 사이드 메뉴([`common_slide_menu.xml`](file:///mnt/d/dev/smart%20T%20free/User/res/layout/common_slide_menu.xml)): 로그인/로그아웃, 회원가입/회원정보 수정, 공지사항, FAQ, 지사안내(`visibility="gone"`), 홈페이지(`http://www.ieasycar.com`), 고객센터(`15887560` 전화), 종료, 버전 표시

### 5.2 메인 화면 5개 탭 (`User/MainActivity` + `user/b/*`)
[`activity_main.xml`](file:///mnt/d/dev/smart%20T%20free/User/res/layout/activity_main.xml) 하단 `RadioGroup` 탭은 아래 5개 Fragment로 전환됩니다:

1. **원격제어 (`user/b/e.smali` → `fragment_main_controls.xml`)**:
   - 차량 그래픽 상태 오버레이(엔진 ON/OFF, 도어, 트렁크, 본넷, 충격, 잠금/해제)
   - 실시간 사진 촬영 요청 버튼(`imageBtnCaptureImage`)
   - 하단 제어 버튼 7종: **도어 잠금**, **도어 해제**, **차량 상태 조회**, **트렁크 열림**, **AUX1**, **AUX2**, **원격 시동 ON/OFF**
   - 명령 응답 대기 시 반투명 오버레이 + `AVLoadingIndicatorView`("최대 1분 소요") 표시
2. **차량 기능 (`user/b/b.smali` → `fragment_car_functions.xml`)**:
   - 토글 스위치 10종: 발렛 정지(`layoutValet`), 오토도어락(`layoutAutoDoorLock`), 스마트도어(`layoutSmartDoorLock`), 차량 무음(`layoutCarMute`), 푸시 알림음(`layoutPushSound`), 주행 중 도어락(`layoutDriveLock`), 충격 감지(`layoutImpactDetect`), 시동 차단(`layoutStartupBlocking`), 터보(`layoutTurbo`), 예약 시동(`layoutReservedStartup` + `dialog_schedule.xml`)
   - (`user/b/d.smali` → `fragment_car_status.xml`은 차량 상세 상태 화면: 도어/잠금/트렁크/본넷/충격/시동/실내온도/배터리전압 표기)
3. **옵션 설정 (`user/b/c.smali` → `fragment_car_options.xml`)**:
   - **시동 유지 시간**(20분 / 10분), **사이렌 시간**(30초 / 60초), **터보 후열 시간**(1분 / 2분), **예열 시간**(Off / 7초 / 10초 / 15초), **저전압 자동 시동**(Off / 저 / 중 / 고)
   - **자동 사진 촬영 조건** 체크박스 4종(도난 감지, 충격 감지, 실시간 요청, 안심구역 이탈)
4. **알림 목록 (`user/b/a/c.smali` → `fragment_alarm_list.xml`)**:
   - 로컬 SQLite `smartTfreeAlarmTable` ([`d/b/c.smali`](file:///mnt/d/dev/smart%20T%20free/User/smali/com/ieasycar/smarttfree/user/d/b/c.smali))에 이벤트 이력 저장 및 시간 역순 조회, 첨부 이미지 로드(`http://222.122.43.87/file?path=...`)
5. **안심구역 (`user/b/f.smali` → [`fragment_safe_area.xml`](file:///mnt/d/dev/smart%20T%20free/User/res/layout/fragment_safe_area.xml))**:
   - Google Maps `MapView` 상에서 **내 차 위치** / **안심구역** 전환, 차량 주소 배너 표시, 반경(`100m`, `1km`, `10km`) 설정

### 5.3 백그라운드 알림바 · FCM 푸시 · SharedPreferences
- **상단 Notification Bar 빠른 제어** ([`notification_bar.xml`](file:///mnt/d/dev/smart%20T%20free/User/res/layout/notification_bar.xml), [`user/service/b.smali`](file:///mnt/d/dev/smart%20T%20free/User/smali/com/ieasycar/smarttfree/user/service/b.smali), `AndroidManifest.xml`):
  - 앱을 열지 않고 알림창에서 시간·온도/전압 확인 및 5개 퀵 액션(`ACTION_DOOR_LOCK`, `ACTION_DOOR_UNLOCK`, `ACTION_CAR_STATUS`, `ACTION_TRUNK_OPEN`, `ACTION_ENGINE_ON_OFF`) 실행 가능
- **FCM 푸시** ([`MyFirebaseMessagingService.smali`](file:///mnt/d/dev/smart%20T%20free/User/smali/com/ieasycar/smarttfree/user/fcm/MyFirebaseMessagingService.smali)):
  - 이벤트 알림 수신 및 `EXTRA_TCP_EVENT_TYPE` 전달, `"ForceLogout"` 수신 시 즉시 서비스 로그아웃 처리
- **SharedPreferences 키** ([`user/g/a.smali`](file:///mnt/d/dev/smart%20T%20free/User/smali/com/ieasycar/smarttfree/user/g/a.smali)):
  - `KeySaveID`, `KeySavePassword`, `KeyAutoLoginMode`, `KeyConfirmPasswordMode`, `KeyPushNotificationSound` (`true`), `KeyLastEventUpdatedTime`, `KeyLastUpdatedTimeNotice`, `KeyLastUpdatedTimeFAQ`, `KeyInternalStorage` (`true`), `KeyStoragePathImage` (`"/smartTfree/pictures"`)

---

## 6. 대안 시스템 구축 시 참고할 정리 (핵심 vs 불필요 요소)

| 분류 | 항목 | 대안 시스템 적용 의견 |
| :--- | :--- | :--- |
| **핵심 (유지/이식)** | `Car` BLE GATT + `d.smali`/`b.smali`/`a.smali` 코덱 | 신규 `Car` 앱의 BLE 코어로 그대로 현대화 이식 |
| **핵심 (유지/이식)** | `Car` GPS + 안심구역 + 예약시동 + 무음 카메라(선택) | 자체 릴레이/WebSocket 또는 VPN 기반으로 경량 재구현 |
| **검증용 유용** | `Car` 시뮬레이터 UI(`include_simulator.xml`, `e.smali`) | 신규 릴레이/User 앱 UI 테스트용 mock 데이터 발생기로 활용 가능 |
| **보조 (조건부)** | `Car` USB Host (`g/a.smali`, `VID=0x0101`/`PID=0x2724`) | 실차 BLE 확인 후 필요 시에만 유지 |
| **제거/대체 권장** | 이지카 서버 종속 (`222.122.43.87:19101` TCP, `/file/upload/image/`, Play스토어 Jsoup 크롤링, 공지/FAQ/약관/지사, AdMob/Cast/Firebase 레거시 SDK) | 자체 서버(또는 Tailscale/VPN) + 최소 권한·최소 SDK 구조로 과감히 제거 |
