# QuickCut 광고와 광고 제거 검증

이 독립 Gradle 프로젝트는 편집 앱과 연결되지 않습니다. 앱의 Gradle 설정, APK, 서명 AAB, 스토어 화면에는 영향을 주지 않습니다. 네이티브 SmartCut과 SDK의 대응 소스 및 결합 배포 권리는 [이슈 #80](https://github.com/hebi10/quickcut/issues/80)에서 검토합니다. [초기 배너 PR](https://github.com/hebi10/quickcut/pull/77)은 그대로 보존합니다.

## 상품 설계

| 종류 | 대한민국 목표 가격 | 제안한 Play 상품 ID | 기본 요금제 또는 구매 옵션 |
| --- | --- | --- | --- |
| 월간 자동 갱신 | 1,000원 | `quickcut_ad_free` | `monthly` (P1M) |
| 연간 자동 갱신 | 9,900원 | `quickcut_ad_free` | `yearly` (P1Y) |
| 영구 제거 | 20,000원 | `quickcut_ad_free_lifetime` | `lifetime` (비소모성 구매) |

이 ID는 개발용 계약입니다. Play Console에 생성하거나 활성화하지 않았습니다. 화면에는 Play에서 돌려준 통화 및 가격 문구를 사용합니다. 대한민국 가격, 결제 주기, 기본 옵션이 일치하지 않거나 후보가 여러 개라면 해당 상품을 표시하지 않습니다. 별도 할인, 대여, 예약 구매, 가격이 다른 국가의 판매는 검증 대상에 포함하지 않습니다.

세 상품의 혜택은 홈 하단 광고 제거입니다. 편집·저장·복원은 무료입니다. 중복 구매를 막기 위해 구독과 1회 구매 조회가 모두 끝나고 미보유가 확인된 경우에만 상품을 제공합니다. 구독 취소 후에도 남은 결제 기간에는 혜택이 유지됩니다. 영구권과 구독을 모두 보유했다면 구독 관리 링크를 보여 주며 구독을 임의로 해지하지 않습니다. 영구권은 소비 처리하지 않으며 재설치 복원과 환불 확인 시 다시 검증합니다.

## 검증과 연결 경계

- Android 라이브러리는 Google 샘플 광고 단위만 사용합니다. 샘플 앱 ID는 테스트 매니페스트에만 있습니다. 실제 광고 단위와 운영 인증값은 받지 않습니다. Gradle의 `PLAY_CHECKOUT_ENABLED`는 모든 빌드에서 꺼져 있어 Google Play 결제창을 열 수 없습니다.
- 별도 호스트가 테스트 계정용 `TestVerification`을 제공하고 탭 상위에서 `rememberQuickCutTestSession`을 한 번 생성하는 구조입니다. 세션은 계정이 바뀔 때 교체합니다. 호스트는 상단이 홈이고 편집·저장·선택기·복구·대화상자가 없을 때만 `HomeFooter(true)`를 호출하고, 설정의 스크롤 영역에 `AdFreeSettings()`를 둡니다. 화면에서 벗어나면 배너를 해제합니다.
- UMP는 앱 세션마다 정보를 갱신합니다. 동의 양식은 무료 이용자가 홈에 있을 때만 표시합니다. 광고 요청 가능 상태와 광고 제거 권한을 알 수 없으면 요청하지 않습니다. 설정에서 필요한 경우 개인정보 선택을 변경합니다.
- 테스트 사용자임을 확인한 인증 서버가 안정적인 64자리 소문자 16진수 가명 ID와 단기 세션을 발급해야 합니다. 공개 패키지의 로그인 수단이나 운영 서버는 추가하지 않았습니다. 동일 계정에서 복원할 수 있어야 하므로 기기에만 저장한 임의 ID로 대체하지 않습니다.
- Android는 인증한 HTTPS 주소로 상품 ID와 구매 토큰만 보냅니다. `verification/subscriptions.py`의 `handle`은 인증 서버가 검증한 계정 ID와 데이터베이스 연결을 받습니다. 서버 전용 OAuth 공급자로 만든 `Publisher`가 Play 조회와 구매 확인을 담당합니다. 앱, URL 로그, 저장소에 자격 증명과 구매 토큰을 남기지 않습니다.
- 서버는 테스트 구독 또는 테스트 카드의 구매만 처리합니다. 계정·상품·옵션·상태·기한을 검증하고 토큰 해시별로 중복을 차단합니다. 구독 교체, 취소된 변경, 환불, 승인 결과 유실을 구분합니다. 결과를 신뢰할 수 없으면 새 결제와 배너를 보류합니다. SQLite는 단일 검증 환경을 가정합니다.

## 확인 방법

독립 검증 워크플로는 GitHub 호스팅 러너에서 Python 단위 테스트, Kotlin 단위 테스트, Lint, Android API 35 화면 테스트를 수행합니다. 검증에는 계정 인증이나 실제 거래가 필요하지 않습니다. 에뮬레이터는 네트워크를 차단하고 화면 테스트에서 정해진 응답을 사용합니다. 화면 캡처와 XML은 `qc-monetization-junit`에 보관합니다.

실제 연동 전에는 배포 권리와 정확한 소스 제공 경로, 인증 백엔드와 계정 연결, 실제 상품 ID 및 가용 국가, Play 라이선스 테스터 설정을 확인합니다. 서버 배포와 외부 결제 테스트는 별도 승인 후 진행합니다. 운영 전에는 환불·해지 알림과 재조회, 승인 실패 재처리, 저장 정책, UMP 메시지, 공개 개인정보처리방침, 데이터 보안·광고 포함 신고, AdMob 앱 검토도 확인해야 합니다.

[Play 결제 테스트](https://developer.android.com/google/play/billing/test) · [구매 검증](https://developer.android.com/google/play/billing/security) · [구독 상태](https://developers.google.com/android-publisher/api-ref/rest/v3/purchases.subscriptionsv2) · [1회 구매](https://developers.google.com/android-publisher/api-ref/rest/v3/purchases.productsv2) · [광고 동의](https://developers.google.com/admob/android/privacy) · [배너 테스트](https://developers.google.com/admob/android/banner)
