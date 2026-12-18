# 홈 하단 테스트 배너

이 폴더는 독립 Android 라이브러리다. QuickCut 기본 Gradle 프로젝트와 네이티브 엔진을 참조하지 않는다. 디버그 소스에만 Google의 샘플 앱 ID, 적응형 배너 테스트 ID, UMP와 광고 SDK가 있다. 릴리스 소스는 빈 매니페스트만 포함한다. 운영 광고를 활성화하는 옵션은 없다.

## 검증

GitHub Actions의 JDK 17, Gradle 9.4.1, Android SDK 36 환경에서 다음 명령을 사용한다.

```sh
gradle --no-daemon -p scripts/independent-ads assembleDebug testDebugUnitTest lintDebug
```

단위 테스트는 요청 허용 조건과 동의 상태 전이를 검사한다. 이 빌드로는 광고 노출, UMP 양식 제공, 수익이나 계정 승인을 확인할 수 없다.

## 독립 테스트용 호스트에서 연결하는 방법

1. 디버그용 ComponentActivity에서 HomeBannerPreview를 한 번 만든다. 하단 탭과 편집 버튼을 가리지 않는 전용 FrameLayout을 전체 너비로 배치한다. 광고가 없을 때는 공간을 비워 두지 않도록 높이를 wrap_content로 설정한다.
2. 화면이 바뀔 때마다 메인 스레드에서 update를 호출한다. 직접 참여를 선택한 성인 테스터에게만 enabledByTester와 adultConfirmed를 참으로 전달한다. 불명확하면 기본값을 유지한다. 검증된 광고 제거 권한은 verifiedAdFree로 전달한다.
3. idleHome은 홈이 표시되고 작업이나 대화상자가 없을 때만 참으로 전달한다. 다른 탭·업데이트 안내·재생·파일 선택·편집·저장·삭제·복구로 이동하기 전에 거짓으로 전달한다. 슬롯을 영구 교체할 때는 close를 호출한다. 액티비티 종료 시 자동으로 정리된다.
4. privacyOptionsRequired가 참이면 설정에 광고 개인정보 선택 버튼을 표시한다. 사용자가 버튼을 누르면 showPrivacyOptions를 호출한다. UMP 갱신과 양식 처리를 완료하고 canRequestAds가 참일 때만 SDK를 초기화한다. 실패하면 광고 없이 앱을 계속 사용한다.
5. 실제 기기에서 회전·백그라운드·오프라인·동의 변경·화면 이탈을 확인한다. 샘플 앱 ID에서는 운영 계정의 동의 양식 검증이 제한된다.

## 운영 전 조건

이 라이브러리를 분리한 사실만으로 기존 GPL 결합 배포 문제는 해결되지 않는다. [검토 이슈 #80](https://github.com/hebi10/quickcut/issues/80)의 권리 확인을 마칠 때까지 앱에 연결하거나 배포하지 않는다. 향후 실제 SDK 통합에는 앱별 AdMob 등록, 광고 단위와 UMP 메시지 설정, 대상 연령·개인정보처리방침·데이터 보안·광고 포함 선언, 실제 기기 검증이 필요하다.

Google의 [SDK 시작 안내](https://developers.google.com/admob/android/quick-start), [적응형 배너 예제](https://developers.google.com/admob/android/banner), [UMP 사용 방법](https://developers.google.com/admob/android/privacy)과 [요청 설정](https://developers.google.com/admob/android/targeting)을 기준으로 작성했다.
