# 메가 다운로더 (안드로이드용)

Windows 프로그램 MegaDownloader 1.8(Andres Soliño 제작)이 하던 일을 안드로이드에서 할 수 있게 새로 만든 앱입니다. MEGA 공개 링크를 받아 저장하고, 다 받지 않고도 재생합니다.

**[설치 파일(APK) 내려받기](https://github.com/naviofnavi768-ui/Mega-downloader/releases/latest)**

- **안드로이드 8.0 이상**에서 동작합니다. 화면은 한국어와 영어를 지원합니다.
- 원본의 코드는 쓰지 않았습니다. 비공식 앱이며 MEGA나 원본 제작자와 관련이 없습니다.
- MEGA 계정으로 로그인하는 기능은 없습니다(원본에도 없습니다).
- 받을 권리가 있는 파일만 받으세요.

## 할 수 있는 일

**받기**
- 파일 링크와 폴더 링크(하위 폴더 구조 그대로), 여러 링크 한꺼번에 추가
- 파일마다 여러 연결로 나눠 받기, 일시정지와 이어받기, 앱이나 기기가 꺼져도 이어받기
- 전체 또는 파일별 속도 제한, Wi-Fi에서만 받기, HTTP 프록시
- 다 받은 뒤 원본과 같은지 확인(무결성 검사)
- MEGA 전송 한도를 넘으면 기다렸다가 저절로 이어받기
- ZIP·RAR·7Z·TAR 압축 풀기(암호와 분할 압축 포함)

**링크 넣기**
- 다른 앱에서 공유, 글을 선택해서 보내기, 붙여넣기, 복사해 둔 링크 알아채기
- 옛 주소(`#!`, `#F!`), `mega://enc`, 암호가 걸린 `#P!` 링크, ELC·DLC 컨테이너, MegaCrypter 호환 주소

**그 밖에**
- 스트리밍: 앱 안에서 재생하거나 다른 재생 앱·다른 기기로 넘기기
- 웹 원격 제어: 같은 네트워크의 컴퓨터 브라우저에서 추가·정지·삭제
- 보관함: 링크 모아 두기. Windows용과 파일을 주고받을 수 있음
- 링크 도구: `mega://enc2` 링크와 ELC 만들기

## 쓰는 법

1. MEGA 링크를 복사해 앱을 열거나, 브라우저·메신저에서 **공유 → 메가 다운로더**를 누릅니다.
2. 저장 위치와 압축 풀기 여부를 고르고 **추가**를 누릅니다.
3. 받는 동안 앱을 닫아도 됩니다. 진행 상황은 알림에 나옵니다.

파일은 따로 정하지 않으면 `Download/MegaDownloader`에 저장됩니다.

- 화면이 꺼지면 멈추는 기기에서는 **설정 → 배터리 최적화**에서 이 앱을 제외하세요.
- MEGA 링크를 눌렀을 때 바로 이 앱이 열리게 하려면 **설정 → MEGA 링크를 이 앱으로 열기**에서 `mega.nz`를 켜세요. 안드로이드가 다른 회사의 주소를 앱이 스스로 차지하지 못하게 해서 직접 켜야 합니다.

## Windows용과 다른 점

다음은 옮기지 않았습니다.

| 뺀 기능 | 까닭 |
| --- | --- |
| 그림 속에 링크 숨기기(스테가노그래피) | 쓰임이 적고 화면이 복잡해짐 |
| lix.in, j.gs, q.gs, adf.ly 링크 풀기 | 광고 페이지를 우회하는 기능 |
| 검색 사이트 메뉴, IMDB·Filmaffinity·Allocine 정보 가져오기 | 외부 사이트의 화면에 기대는 기능. 보관함 파일에 든 값은 가져오고 내보낼 때 보존함 |
| 새 버전 확인 | 앱이 사용자가 시키지 않은 곳에 접속하지 않게 함 |
| 트레이, 완료 후 종료 같은 Windows 전용 옵션 | 안드로이드에 해당하는 기능이 없음 |
| `/streaming?…` 형식의 재생 주소 | 다른 프로그램이 추측할 수 없는 임의 주소로 바꿈 |

## 확인한 범위와 한계

- **진짜 MEGA 서버로는 시험하지 못했습니다.** 만든 환경에서 MEGA에 접속할 수 없어, 같은 방식으로 응답하는 가짜 서버로 시험했습니다. 실제 링크에서 문제가 생기면 앱의 **기록** 화면 내용을 확인하세요. 링크의 키는 기록에 남기지 않습니다.
- DLC 해독 서비스(dcrypt.it), ELC 서버, MegaCrypter 호환 사이트도 가짜 응답으로만 시험했습니다. 문을 닫은 사이트의 링크는 열 수 없습니다.
- Android 8.0과 14 가상 기기에서 확인했습니다. 실제 기기와 다른 버전에서는 확인하지 못했습니다.
- `targetSdk`가 34입니다. 35부터는 [백그라운드 다운로드 서비스가 하루 6시간으로 제한](https://developer.android.com/develop/background-work/services/fgs/timeout)되기 때문입니다. 그래서 새 앱에 더 높은 버전을 요구하는 [Play 스토어](https://developer.android.com/google/play/requirements/target-sdk)에는 그대로 올릴 수 없고, APK로 설치해야 합니다.

## 권한

| 권한 | 쓰는 곳 |
| --- | --- |
| 알림 | 진행 상황과 완료 알림 |
| 포그라운드 서비스, 절전 방지 | 화면이 꺼져도 계속 받기 |
| 부팅 완료 받기 | 기기를 다시 켜면 이어받기(끌 수 있음) |
| 배터리 최적화 제외 요청 | 설정에서 눌렀을 때만 |
| 저장소(Android 10 이하) | 받은 파일을 `Download`에 저장. 거절하면 앱 전용 폴더에 저장하고, 앱을 지우면 함께 지워짐 |
| 모든 파일 접근(Android 11 이상) | `Download` 밖의 폴더나 SD 카드를 저장 위치로 골랐을 때만 |

## 빌드

JDK 21과 Android SDK(플랫폼 36)가 필요합니다. Android Studio로 열어도 되고, 명령줄에서는 다음과 같이 합니다.

```bash
./gradlew :app:assembleRelease      # app/build/outputs/apk/release/app-release.apk
```

### GitHub에서 빌드하고 릴리즈 만들기

저장소에 올릴 때마다 GitHub Actions가 시험을 돌리고 APK를 만듭니다. **Actions** 탭에서 실행을 열면 아래쪽 **Artifacts**에서 받을 수 있습니다(GitHub 로그인 필요).

새 버전을 릴리즈로 내려면 다음과 같이 합니다.

1. `app/build.gradle.kts`에서 `versionCode`를 1 올리고 `versionName`을 바꿔 올립니다.
2. 같은 번호의 태그를 만듭니다. 웹에서는 **Releases → Draft a new release**에서 새 태그(`v1.0.1`)를 적고 게시하면 되고, 명령줄에서는 `git tag v1.0.1 && git push origin v1.0.1`입니다.

시험을 통과하면 릴리즈에 APK가 붙습니다. 태그와 `versionName`이 다르면 멈추고 알려 줍니다.

### 서명 키

안드로이드는 **같은 키로 서명한 APK로만 업데이트**할 수 있습니다. 키가 없으면 빌드한 컴퓨터의 디버그 키로 서명하므로, 다른 컴퓨터에서 만든 APK로는 업데이트할 수 없고 앱을 지웠다가 다시 설치해야 합니다. GitHub에서는 빌드할 때마다 새 컴퓨터를 쓰므로 릴리즈끼리도 업데이트되지 않습니다. 계속 쓸 생각이라면 키를 만들어 두세요.

```bash
keytool -genkeypair -keystore release.jks -alias release -keyalg RSA -keysize 4096 -validity 10000
```

저장소의 맨 위 폴더에 `keystore.properties`를 만듭니다. 이 파일과 `*.jks`는 저장소에 올라가지 않게 해 두었습니다. 키를 잃어버리면 되살릴 수 없으니 따로 보관하세요.

```properties
storeFile=release.jks
storePassword=…
keyAlias=release
keyPassword=…
```

GitHub에서도 이 키로 서명하게 하려면 저장소의 **Settings → Secrets and variables → Actions**에서 비밀 값 두 개를 만듭니다.

| 이름 | 값 |
| --- | --- |
| `KEYSTORE_BASE64` | `release.jks`를 base64로 바꾼 글. 맥·리눅스는 `base64 < release.jks`, Windows PowerShell은 `[Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\release.jks"))` |
| `KEYSTORE_PROPERTIES` | `keystore.properties`의 내용 그대로 |

## 시험

```bash
./gradlew :core:test                # 다운로드·암호화·압축·서버
./gradlew :app:testDebugUnitTest    # 화면 흐름
./gradlew :app:lintDebug
```

진짜 MEGA 없이 앱을 써 보려면 가짜 서버를 켜고, 그 서버에 접속하는 시험용 앱을 설치합니다. 서버가 받을 수 있는 링크들을 출력합니다. `10.0.2.2`는 에뮬레이터에서 본 이 컴퓨터의 주소입니다.

```bash
./gradlew :core:devServer --args="8090 10.0.2.2"
./gradlew :app:installDebug -PmegaEndpoint=http://10.0.2.2:8090
```

## 구조

| 폴더 | 내용 |
| --- | --- |
| `core/` | 안드로이드와 무관한 부분. 링크 해석, MEGA 통신과 암호화, 다운로드 대기열, 압축 해제, 재생 서버와 웹 원격 제어 |
| `core/src/testFixtures/` | 시험용 가짜 MEGA 서버 |
| `app/` | 안드로이드 앱. 화면(Jetpack Compose), 백그라운드 서비스, 저장소, 재생 화면 |

## 오픈소스

Kotlin, AndroidX, Jetpack Compose, Media3, OkHttp, Apache Commons Compress, Zip4j, XZ for Java, SLF4J, Junrar를 씁니다. 각각의 라이선스는 앱의 **정보** 화면에 있습니다. Junrar는 UnRar 라이선스를 따르며, RAR 압축 해제 코드는 RAR(WinRAR) 호환 압축 프로그램을 만드는 데 쓸 수 없습니다.
