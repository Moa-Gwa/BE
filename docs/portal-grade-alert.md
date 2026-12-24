# 포털 연동·성적 변동 알림

가톨릭대 통합인증(uportal) 계정을 연동해 두면, 주기적으로 성적을 확인해 새 성적이 나왔을 때 모아과 푸시(FCM)로 알린다.
학생이 직접 아이디·비밀번호를 넣고 연동하며, 언제든 해제할 수 있다.

## 구성

| 책임 | 인터페이스 | 구현체 |
| --- | --- | --- |
| 자격 증명 암호화 | `SecretEncryptor` | `AesGcmSecretEncryptor` |
| 로그인 검증 | `PortalAuthClient` | `CatholicPortalClient` |
| 성적 조회 | `PortalGradeFetcher` | `TrinityGradeFetcher`(JSON·HTML 어댑터) |
| 변동 판정 | `GradeChangeDetector` | `Sha256GradeChangeDetector` |
| 알림 발송 | `GradeAlertNotifier` | `PushGradeAlertNotifier` |
| 연동 정보 저장 | `PortalConnectionStore` | `JdbcPortalConnectionStore` |

서비스(`PortalService`·`PortalGradeSync`)는 인터페이스에만 의존한다. 다른 대학 포털·조회 화면은 해당 인터페이스의
구현체 추가로 확장한다(OCP).

## 흐름

1. `POST /api/portal/connect` — 아이디·비밀번호를 **포털에 실제 로그인해 확인**한 뒤 암호화해 저장한다. 실패하면 저장하지 않는다.
2. `PortalGradeScheduler` — 기본 1시간마다 ACTIVE 연동을 한 명씩 확인한다. 성적 해시가 달라지면 푸시를 보낸다.
3. `DELETE /api/portal/disconnect` — 암호화한 아이디·비밀번호와 저장한 성적을 즉시 지운다(회원 탈퇴 시에도 함께 지워진다).

## 신규 연동 일시 중단

가톨릭대 uCUPS 통합ID 이용약관 제20조 제2항(통합ID·비밀번호 제3자 이용 금지) 확인 전까지 신규 트리니티 연동을
일시 중단한다(`moagwa.portal.new-connection-enabled=false`, 기본값).

- `POST /api/portal/connect` — 503과 일시 중단 안내로 거부(연동·재연동 모두 차단). 포털 로그인도 시도하지 않는다.
- `POST /api/auth/portal` — 아직 연동하지 않은 포털 아이디는 503으로 거부하고 계정을 만들지 않는다. 이미 연동한 계정은 그대로 로그인할 수 있다.
- `GET /api/portal/status` — 응답의 `newConnectionPaused`가 `true`.
- 기존 연동의 상태·성적 조회, `DELETE /api/portal/disconnect`, 주기 확인은 그대로 동작한다.
- 재개 시 환경변수 `PORTAL_NEW_CONNECTION_ENABLED=true`로 켠다.

## 저장하는 값

| 컬럼 | 내용 |
| --- | --- |
| `encrypted_portal_id`, `encrypted_portal_pw` | AES-256-GCM 암호문(`v1:` + Base64(IV‖암호문‖태그)). 평문은 어디에도 남기지 않는다 |
| `last_grades_json` | 마지막으로 확인한 성적 목록(과목명·학점·성적·점수 등) |
| `last_grade_hash` | 성적 관련 값만 모아 만든 SHA-256. 이 값이 바뀌었을 때만 알린다 |
| `status` | `ACTIVE`(주기 확인) / `AUTH_FAILED`(로그인 거부로 자동 확인 중단) |

## 환경변수

| 변수 | 기본값 | 설명 |
| --- | --- | --- |
| `PORTAL_ENCRYPTION_KEY` | 없음 | **필수.** Base64 32바이트 또는 hex 64자. 없으면 포털 연동 API는 503, 스케줄러는 아무 것도 하지 않는다 |
| `PORTAL_NEW_CONNECTION_ENABLED` | `false` | 신규 트리니티 연동 허용 여부. `false`면 `POST /api/portal/connect`와 연동 안 된 포털 아이디의 `POST /api/auth/portal`이 503 |
| `PORTAL_GRADES_URL` | 없음 | 로그인 뒤 성적 화면 주소. 비어 있으면 성적 수집·알림을 건너뛴다 |
| `PORTAL_LOGIN_URL` | `https://uportal.catholic.ac.kr/sso/jsp/sso/ip/login_form.jsp` | 통합인증 로그인 화면 |
| `PORTAL_LOGIN_ACTION_URL` | `https://uportal.catholic.ac.kr/sso/processAuthnResponse.do` | 로그인 폼을 받는 주소 |
| `PORTAL_CHECK_INTERVAL` | `PT1H` | 확인 주기 |
| `PORTAL_BATCH_SIZE` | `20` | 한 번에 확인할 학생 수 |
| `PORTAL_AUTH_FAILED_RETENTION` | `P30D` | 로그인이 거부된 연동의 아이디, 비밀번호, 성적 보관 기간 |

로컬 개발용 키는 `application-local.yml`에만 있다. 운영 키는 저장소에 넣지 않는다. 키를 바꾸면 기존 암호문을 읽을 수 없으므로, 키를 교체할 때는 학생에게 재연동을 안내해야 한다(복호화 실패 시 `AUTH_FAILED`로 바뀌고 "다시 연동해 주세요" 푸시가 간다).

## 계정 잠금 방지

학교 계정이 잠기면 학생이 다른 서비스까지 못 쓰게 되므로, 아래를 지킨다.

- 로그인에 실패한 계정은 **저장하지 않는다**(연동 화면에서 401).
- 비밀번호가 바뀌어 주기 확인의 로그인이 거부되면 `AUTH_FAILED`로 바꾸고 **다시 시도하지 않는다.** 학생이 다시 연동할 때만 로그인한다.
- 포털이 응답하지 않는 경우(장애·타임아웃)는 연동을 그대로 두고 다음 주기에 다시 본다.
- 로그인 화면이 아닌 응답(점검 페이지 등)이면 아이디·비밀번호를 보내지 않는다.
- 성적 화면 주소가 설정되지 않았으면 로그인조차 하지 않는다.

## 인증 실패 연동의 자동 삭제

로그인이 거부되면 자동 확인을 멈추므로, 저장한 계정 정보는 학생이 다시 로그인할 때까지 쓰이지 않는다.
개인정보 보호법 제21조 제1항(불필요해진 개인정보의 파기)에 맞춰 보관 기간이 지나면 지운다.

- 대상: `AUTH_FAILED`가 된 뒤 `PORTAL_AUTH_FAILED_RETENTION`이 지난 연동. 주기 확인이 끝날 때마다 검사한다.
- 삭제: 아이디와 비밀번호 암호문, 성적 목록, 성적 지문.
- 유지: 검색용 해시, 상태, 시각. 해시까지 지우면 신규 연동 중단 중에는 트리니티로 가입한 학생이 자기 계정에 로그인할 수 없다.
- 복구: 학생이 트리니티로 다시 로그인하면 새로 저장하고 `ACTIVE`로 돌아간다. 비교할 성적이 없으므로 첫 확인은 알리지 않는다.

보관 기간 30일은 측정값이 아닌 운영 기준이다. 학교 기준이 정해지면 환경변수로 맞춘다.

| 후보 | 판단 |
| --- | --- |
| 7일 | 재연동 안내 푸시를 놓친 학생이 다시 로그인하기에 짧음 |
| **30일** | 안내를 확인하고 다시 로그인할 시간을 주면서, 쓰지 않는 계정 정보를 한 달 넘게 두지 않음 |
| 90일 | 한 학기의 대부분 동안 쓰지 않는 비밀번호가 남음 |

## 성적 화면과 변동 판정

화면은 트리니티 `학사정보 → 수업/성적 → 성적 → 금학기 성적조회(성심)`(제목 `개인성적조회(수강자료) 확정전`)이고,
위쪽 조건은 `교정구분`·`학년도`·`학기`, 표의 열은 다음과 같다.

`교과목번호 · 과목명 · 이수구분 · 학점 · 성적 · 점수 · 재수강년도 · 재수강 과목번호 · 평가여부 · 담당교수`

성적이 아직 공개되지 않은 과목은 `성적`·`점수`가 `비공개`로 나오고 `평가여부`는 `미평가`·`평가제외` 등이다.

알림은 **성적에 해당하는 값**(학기·과목코드·과목명·학점·성적·점수)의 해시가 달라졌을 때만 보낸다.
담당교수·재수강년도·이수구분만 바뀌면 알리지 않는다. 문구는 경우에 따라 나뉜다.

| 상황 | 푸시 문구 |
| --- | --- |
| 비공개였던 과목이 공개됨 | 성적이 공개됐어요. N과목 성적을 확인해 보세요. |
| 새 과목이 생김 | 새로 입력된 성적이 N건 있어요. |
| 성적·점수가 바뀜 | 성적이 바뀌었어요. |

### 남은 작업

- `PORTAL_GRADES_URL`에 실제 성적 화면 주소를 넣는다. 학기·교정에 따라 화면이 달라지면 요청 파라미터도 함께 넘겨야 한다.
- 표가 아니라 스크립트로 성적을 불러오는 화면이면 `TrinityGradeFetcher`가 그 요청(JSON)을 읽도록 바꾼다.
- 실제 화면을 열어 `TrinityGradesParser`의 머리글 키워드가 맞는지 확인한다. 열 이름이 다르면 키워드만 고치면 된다.
- 성적 화면 응답을 저장소에 커밋하지 않는다(학번·이름이 들어 있다). 테스트에는 가짜 값만 쓴다.
