# QuickCut 빌드별 소스 안내

앱의 설정에서 오픈소스 라이선스를 열어 버전과 괄호 안의 빌드 번호를 확인합니다. 예전 설치본에 빌드 번호가 보이지 않으면 테스트 트랙과 설치한 날짜를 함께 확인하세요. 같은 버전명을 가진 설치본도 빌드 번호에 따라 사용한 코드가 다를 수 있습니다.

## 버전 0.4.21

| 설치 경로 | 빌드 번호 | 앱 소스 | 빌드 당시 대응 소스 |
| --- | --- | --- | --- |
| Google Play 내부 테스트 | 49 | [eb665f3](https://github.com/hebi10/quickcut/tree/eb665f30fa46651a4d4694547f88887a74e1e94a) | [빌드 49 보관 파일](https://github.com/hebi10/quickcut/actions/runs/47750539453/artifacts/16030327015) 안의 `quickcut-corresponding-source-eb665f30fa46.tar.gz` |
| Google Play 비공개 테스트 | 42 | [1d441a6](https://github.com/hebi10/quickcut/tree/1d441a68c6ac142e5300d1bb593ffe99fa293a63) | [빌드 42 보관 파일](https://github.com/hebi10/quickcut/actions/runs/42946915308/artifacts/13822559737) 안의 `QuickCut-v0.4.21-source.tar.gz` |
| GitHub 공개 릴리스 | 기본값 28 | [b93736d](https://github.com/hebi10/quickcut/tree/b93736dd5205fbbab1c5e36e410c708f0fd9f5fb) | [v0.4.21 릴리스의 소스와 설명서](https://github.com/hebi10/quickcut/releases/tag/v0.4.21) |

빌드 42와 GitHub 공개 릴리스의 압축 파일 이름이 같습니다. 압축을 풀기 전에 아래 SHA-256 값을 대조하세요. 버전명만 표시하는 구형 앱에서 공개 릴리스로 연결되면 이 표에서 설치한 빌드에 맞는 파일을 선택하세요.

| 빌드 | 대응 소스 압축 파일의 SHA-256 |
| --- | --- |
| 49 | `2d9135af145b42b54bcb73841c090b2350e94637c1752609159b92b8eebcfdf2` |
| 42 | `b1151d4f4ebdc7386a8f771cf7ea0267fded98b76c9ba0b99298c3badb83bf22` |
| 공개 릴리스 | `29bcdc4122361d541d536545ba64ef9c1d441a3ac427b2a033c6518b447c8aeb` |

GitHub Actions 보관 파일은 로그인이나 접근 권한이 필요하고 보관 기한이 있습니다. 다운로드가 안 되거나 표에 설치한 빌드가 없으면 [소스 요청](https://github.com/hebi10/quickcut/issues/new) 또는 앱의 개발자 연락처로 버전명과 빌드 번호를 알려 주세요. 영상이나 개인정보를 올릴 필요는 없습니다.

## 빌드와 확인

1. 빌드에 맞는 소스 압축 파일의 지문을 확인한 뒤 압축을 풉니다. 압축을 푼 폴더에서 `SOURCE-IDENTITY.json`과 위 소스 커밋을 대조합니다. 내부 파일은 `sha256sum -c SHA256SUMS`로 확인합니다.
2. 압축 파일에 포함된 `SOURCE-README.txt`, `UPSTREAM-SOURCE-LOCATIONS.md`와 해당 커밋의 [네이티브 빌드와 설치 설명](20_NATIVE_SMART_CUT.md)을 따라 도구와 의존성을 준비합니다. 앱 저장소의 자동 생성 ZIP에는 별도로 묶은 의존성 전체가 들어 있지 않습니다.
3. 빌드에 사용한 Gradle과 Android SDK 버전은 해당 커밋의 `.github/workflows/android.yml`에서 확인합니다. 빌드 49의 예시는 아래와 같습니다. 직접 빌드한 APK는 개인 키로 서명되므로 배포된 설치본과 서명이 다릅니다. 별도 테스트 환경에서 확인하세요.

```bash
bash scripts/build-native-smartcut.sh
gradle --no-daemon -PquickcutTestVersionCode=49 :app:assembleDebug
```
