# QuickCut 정식 버전 알림

앱은 Google Play 설치본에서 홈을 열 때 이 저장소의 [정식 버전 파일](https://raw.githubusercontent.com/hebi10/quickcut/main/updates/production.txt)만 읽습니다. 편집, 저장, 복원과 설정의 수동 Play 연결은 네트워크 조회 성공 여부와 독립적으로 동작합니다. Play가 계정·기기별로 제공하는 버전은 스토어에서 확인합니다.

## 게시가 확인된 뒤 갱신

1. Play Console에서 `com.hebi.quickcut`의 프로덕션 변경이 실제로 공개되었는지 확인합니다. 대상 국가 전체에 배포가 완료되고 활성 버전이 하나로 확인된 경우에만 안내합니다. 검토 중, 게시 대기, 단계적 배포, 내부·비공개·공개 테스트, GitHub 릴리스는 근거로 사용하지 않습니다.
2. Play의 버전 코드와 서명 빌드의 버전 이름을 대조합니다. 이 파일만 바꾸는 검토용 PR에 실제 게시 근거를 남깁니다. 정식 게시가 승인되기 전에 버전을 올려 두지 않습니다.
3. 파일은 한 줄의 ASCII 텍스트로 유지합니다. 형식은 `com.hebi.quickcut production published-full <versionCode> <versionName>`입니다. 꺾쇠 부분에는 양의 십진수와 숫자 세 부분으로 된 버전 이름을 넣습니다. 앱 코드의 기본 versionCode나 내부 테스트 번호에서 값을 추정하지 않습니다.
4. 반영 후 공개 파일을 다시 읽습니다. 이전 Play 설치본은 홈에서 안내가 표시되고 현재 버전은 조용히 지나가는지 확인합니다. 실제 설치 가능 여부는 Play 계정, 기기와 지역에 따라 달라질 수 있습니다.

## 안내를 멈출 때

확인된 정식 배포가 없거나 배포를 중지했을 때는 `com.hebi.quickcut production inactive`로 유지합니다. 사용자에게 임의 URL, 배너 문구나 설치 파일을 전달할 수 없습니다. 파일이 없거나 올바르지 않으면 알리지 않습니다.

정상 조회 간격은 24시간이고 오류가 나면 한 시간 동안 재시도하지 않습니다. 시간 간격이 지난 뒤 홈에 다시 진입할 때만 조회합니다. 백그라운드 작업을 예약하지 않습니다.

- [Google Play의 출시 트랙과 단계별 상태](https://developers.google.com/android-publisher/api-ref/rest/v3/edits.tracks)
- [앱 개인정보처리방침](../docs/PRIVACY_POLICY.md)
