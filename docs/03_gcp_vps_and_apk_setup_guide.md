# 03. GCP 무료 VPS(`e2-micro`) + `EzCar10` 호환 중계 서버 및 APK 최소 패치 가이드

> 목적: 기존 `Smart T free Car (1.2.6)` · `User (1.2.9)` 앱을 거의 수정하지 않고, **Google Cloud Always Free (`e2-micro`)** 서버에 [`server/ezcar10_relay.py`](file:///mnt/d/dev/smart%20T%20free/server/ezcar10_relay.py)를 24시간 상시 띄워 독립 운영하는 절차입니다.

---

## 1. 도메인(DDNS)이 꼭 필요한가?

결론부터 말하면 **유료 도메인은 살 필요가 없습니다.** (이 서버는 HTTPS 웹이 아니라 Raw TCP `19101` 소켓을 쓰므로 SSL 도메인이 필수가 아닙니다.)

| 선택지 | 비용 | 장점 | 단점 |
| :--- | :---: | :--- | :--- |
| **A. 무료 DDNS 사용 (추천: DuckDNS 등)** | **0원** | 추후 다른 VPS나 집 NAS로 옮겨도 **DDNS의 IP만 바꾸면 APK 재빌드·재설치 불필요** | DuckDNS 가입 1분 필요 (`xxxx.duckdns.org`) |
| **B. GCP 고정 외부 IP 직접 입력** | **0원*** | 별도 DDNS 가입 없이 바로 사용 가능 | 추후 서버 이전 시 APK를 다시 수정·빌드해야 함 |

> \* **주의:** GCP Always Free `e2-micro`에 **연결되어 있는** 외부 IPv4 1개는 무료이지만, VM을 삭제한 뒤 고정 IP 예약만 남겨두면 시간당 과금이 발생합니다.  
> 참고: `Car`([`Car/.../e/d/b.smali`](file:///mnt/d/dev/smart%20T%20free/Car/smali/com/ieasycar/smarttfree/car/e/d/b.smali#L1068-L1074))와 `User`([`User/.../f/c/c.smali`](file:///mnt/d/dev/smart%20T%20free/User/smali/com/ieasycar/smarttfree/user/f/c/c.smali#L1040-L1046)) 모두 `InetAddress.getByName()`을 호출하므로 **IP와 도메인 둘 다 그대로 동작**합니다.

---

## 2. GCP VM 방화벽 및 Ubuntu 포트 열기

### 2.1 Google Cloud 콘솔 방화벽 규칙 추가
`VPC 네트워크 > 방화벽 > 방화벽 규칙 만들기`:
- **이름:** `allow-ezcar10`
- **트래픽 방향:** 인그레스(Ingress)
- **대상:** 네트워크의 모든 인스턴스 (또는 태그 지정 `ezcar-relay`)
- **소스 IPv4 범위:** `0.0.0.0/0` *(LTE/5G 폰의 유동 IP에서 접속하므로 전체 허용 후 서버 내부 `users.json` ID/PW로 인증)*
- **프로토콜 및 포트:**
  - 필수: **TCP `19101`**
  - 선택(카메라 사진 전송 기능까지 켤 때만): **TCP `80`** *(또는 `8080`)*

### 2.2 Ubuntu VM 내부 방화벽(`ufw`) 설정 (활성화된 경우)
```bash
sudo ufw allow OpenSSH
sudo ufw allow 19101/tcp
# 선택: HTTP 사진 릴레이를 쓸 경우에만
# sudo ufw allow 80/tcp
sudo ufw status
```

---

## 3. 호환 서버 배포 및 `systemd` 상시 실행 등록

[`server/`](file:///mnt/d/dev/smart%20T%20free/server) 폴더의 스크립트는 **외부 `pip` 패키지 없이 Python 3 표준 라이브러리만으로 동작**(Pure-Python AES-128-ECB 내장)하므로 새 Ubuntu VM에 바로 올릴 수 있습니다.

### 3.1 서버 파일 배치 및 계정 설정
GCP VM에 SSH 접속 후 아래 순서로 진행합니다:

```bash
sudo mkdir -p /opt/ezcar10-relay
sudo chown -R $USER:$USER /opt/ezcar10-relay
```

로컬 PC의 아래 2개 파일을 VM의 `/opt/ezcar10-relay/`로 업로드(`scp` 또는 웹 SSH 파일 업로드)합니다:
- [`server/ezcar10_crypto.py`](file:///mnt/d/dev/smart%20T%20free/server/ezcar10_crypto.py)
- [`server/ezcar10_relay.py`](file:///mnt/d/dev/smart%20T%20free/server/ezcar10_relay.py)

이어서 본인이 사용할 로그인 ID/비밀번호 파일 `/opt/ezcar10-relay/users.json`을 만듭니다([`server/deploy/users.example.json`](file:///mnt/d/dev/smart%20T%20free/server/deploy/users.example.json) 참고):

```bash
cat <<'EOF' > /opt/ezcar10-relay/users.json
{
  "mycar01": "여기에_강력한_비밀번호_입력"
}
EOF
chmod 600 /opt/ezcar10-relay/users.json
```

### 3.2 테스트 실행 확인
```bash
cd /opt/ezcar10-relay
python3 ezcar10_relay.py --host 0.0.0.0 --port 19101 --users-file /opt/ezcar10-relay/users.json
```
`EzCar10 TCP relay listening on 0.0.0.0:19101` 이 출력되면 `Ctrl+C`로 종료합니다.

### 3.3 `systemd` 등록 (24시간 상시 실행 & 재부팅 자동 시작)
[`server/deploy/ezcar10-relay.service`](file:///mnt/d/dev/smart%20T%20free/server/deploy/ezcar10-relay.service)를 `/etc/systemd/system/ezcar10-relay.service`로 복사하고 `User=` 항목이 VM의 리눅스 사용자명(`whoami`)과 같은지 확인한 뒤 등록합니다.

```bash
sudo cp /opt/ezcar10-relay/ezcar10-relay.service /etc/systemd/system/ezcar10-relay.service
# 필요 시 User= 수정: sudo nano /etc/systemd/system/ezcar10-relay.service

sudo systemctl daemon-reload
sudo systemctl enable --now ezcar10-relay
sudo systemctl status ezcar10-relay
```

- **실시간 로그 확인:**
  ```bash
  sudo journalctl -u ezcar10-relay -f
  ```
- *(선택) 카메라 사진 업로드/조회까지 함께 쓰려면:* service 파일에서 `--http-port 0`을 `--http-port 80 --data-dir /opt/ezcar10-relay/images`로 바꾸고 `AmbientCapabilities=CAP_NET_BIND_SERVICE` 주석을 해제한 뒤 `sudo systemctl daemon-reload && sudo systemctl restart ezcar10-relay`를 실행하세요. (단, GCP Always Free 무료 아웃바운드 트래픽은 월 1GB 한도입니다.)

---

## 4. 기존 APK 최소 수정 (IP/도메인 1줄 패치) 및 재빌드

기존 앱 코드 전체에서 **TCP 서버 주소는 앱당 딱 1곳씩만** 있습니다. (`222.122.43.87` → 본인의 **DDNS 도메인** 또는 **GCP 고정 외부 IP**로 교체)

### 4.1 필수 수정 위치 (TCP `19101`)
1. **`Car` 앱:** [`Car/smali/com/ieasycar/smarttfree/car/e/d/a.smali`](file:///mnt/d/dev/smart%20T%20free/Car/smali/com/ieasycar/smarttfree/car/e/d/a.smali#L617)
   ```smali
   const-string p1, "여기에_도메인_또는_VPS_IP"
   ```
2. **`User` 앱:** [`User/smali/com/ieasycar/smarttfree/user/f/c/b.smali`](file:///mnt/d/dev/smart%20T%20free/User/smali/com/ieasycar/smarttfree/user/f/c/b.smali#L632)
   ```smali
   const-string p1, "여기에_도메인_또는_VPS_IP"
   ```

### 4.2 선택 수정 위치 (카메라 HTTP 사진 기능을 켤 경우만)
- `Car`: [`Car/smali/com/ieasycar/smarttfree/car/e/b/a.smali`](file:///mnt/d/dev/smart%20T%20free/Car/smali/com/ieasycar/smarttfree/car/e/b/a.smali#L67) (`"http://<도메인_또는_IP>/file/upload/image/"`)
- `User`: [`User/smali/com/ieasycar/smarttfree/user/b/a/c.smali`](file:///mnt/d/dev/smart%20T%20free/User/smali/com/ieasycar/smarttfree/user/b/a/c.smali#L822) (3곳: 822, 906, 1432행의 `"http://<도메인_또는_IP>/file?path="`)

### 4.3 재패키징 및 서명 방법
두 폴더 모두 원래 `Apktool_M`으로 디컴파일되어 있으므로:
- **방법 1 (폰의 `Apktool_M` 사용):** 수정한 `Car/`, `User/` 폴더를 폰에 넣고 `Apktool_M`에서 각각 **컴파일(Build) → APK 서명(Sign)** 후 설치
- **방법 2 (PC `apktool` 사용):** `apktool b Car -o Car_patched.apk` 및 `apktool b User -o User_patched.apk` 빌드 후 `apksigner`로 테스트/개인 키 서명 후 `adb install`

> [!NOTE]
> 기존 서명과 다른 새 키로 서명하므로, 폰에 옛날 순정 `Smart T free` 앱이 이미 깔려 있다면 **먼저 기존 앱을 삭제한 뒤** 재서명된 APK를 설치해야 합니다.
> 또한 로그인 화면에서 `users.json`에 적어둔 ID/비밀번호로 로그인하면 바로 메인 화면으로 진입하며, 차량에 가기 전에는 `Car` 앱의 시뮬레이터(`include_simulator.xml`)나 실제 테스트로 연결을 확인할 수 있습니다.
