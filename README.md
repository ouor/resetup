# 리셋업

초기화한 안드로이드 기기를 원래 쓰던 상태로 되돌리는 앱. Shizuku를 통해 셸 명령으로 동작하며 구글 로그인이 필요 없다.

## 초기화한 뒤
1. 저장 폴더의 `2-shizuku.apk`, `1-resetup.apk`를 설치하고 Shizuku를 켠다.
2. 리셋업에서 저장 폴더를 고르고, 저장된 상태를 열어 **복원**을 누른다.

## 구조
- `Shell.kt` Shizuku 연결, 명령 실행, 스트림 전송
- `Engine.kt` 저장, 복원, 설치에 쓰는 명령 전부
- `Snapshot.kt` 저장 형식(JSON), 옮길 설정 목록, 오류 문구
- `Sounds.kt` 벨소리, 알림음, 알람음
- `SystemApps.kt` 선탑재 앱 제거와 끄기
- `Tree.kt` SAF 폴더 접근
- `WirelessTile.kt` 무선 디버깅 타일
- `WorkService.kt` 저장, 복원, 설치하는 동안 앱이 멈추지 않게 하는 서비스
- `State.kt`, `Ui.kt` 상태와 화면

## 확인한 사실
- Android 15에서 `settings put secure sysui_qs_tiles`는 시스템이 즉시 되돌린다. `cmd statusbar set-tiles`를 쓴다.
- 타일이 너무 적으면(4개 거부, 6개 허용) `set-tiles`도 기본값으로 되돌아간다.
- targetSdk 24 미만은 `--bypass-low-target-sdk-block`이 있어야 설치된다.
- 앱에 `MANAGE_EXTERNAL_STORAGE`를 셸로 켜면 시스템이 앱을 종료한다. 배경화면은 셸 권한 서비스에서 읽는다.
- `onServiceDisconnected` 안에서 바로 다시 바인드하면 연결되지 않는다. 잠시 뒤에 한다.
- 셸로 설치해도 `verifier_verify_adb_installs`가 1이면 Play 프로텍트와 개발자 인증 검사가 실행된다. 설치자가 `com.android.shell`로 기록되며 DroidPod v0.14.0과 PlainApp v4.0.17은 통과했다(2026-12-26, Android 15).
- `uiautomator`는 실행되는 동안 다른 접근성 서비스를 끊는다. 접근성 상태는 `dumpsys accessibility`로 확인한다.
- 벨소리는 미디어 DB 번호로 저장되어 초기화하면 바뀐다. 음원 파일을 저장해 두고 이름과 크기로 찾거나 새로 등록한다.
- `cmd role get-role-holders`는 Android 14부터 있다. 지금 쓰는 홈, 전화, 문자 앱은 공개 API로 확인한다.

## 저장 폴더
- `snapshot.json`은 한 번 쓰면 고치지 않는다. 묶음은 `groups.json`에 따로 둔다.
- 저장하는 동안에만 `resetup-unfinished`가 있다. 이 표시가 있고 `snapshot.json`이 없는 폴더만 다음 저장 때 지운다.

## 빌드
`./gradlew :app:assembleDebug :app:testDebugUnitTest`
