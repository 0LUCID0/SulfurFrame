🌐 [English](README.md) · **한국어**

> 영어 원문([README.md](README.md))의 번역입니다. 원문(SSOT)은 영어판이라, 둘이 다르면 영어판이 맞습니다. 마지막 동기화: 2026-12-24.

# SulfurFrame

마인크래프트 모드의 개발 클라이언트를 **IDE 안에서** 실행하는 IntelliJ IDEA 플러그인입니다. 게임 창이 툴윈도우(또는 에디터 탭)에
들어가고, 코드를 치는 동안에는 프레임이 낮아지며, 저장하면 바뀐 코드가 실행 중인 게임에 바로 핫스왑됩니다.

![같은 수정을 Gradle 컴파일 + HotSwap으로 했을 때(왼쪽, 게임에 보이기까지 7.7초)와 SulfurFrame으로 했을 때(오른쪽, 1.6초)](sf-idea-plugin/docs/media/method-body.gif)

https://github.com/user-attachments/assets/bcd5bcc8-3e16-4c39-ae28-bc25e90f8ea3

1분짜리 비교 영상: 메서드 본문, Mixin, 텍스처, 새 아이템을 같은 PC에서 두 방식으로 하나씩 고쳤습니다
([YouTube](https://youtu.be/G87LOVIu5as)에도 있습니다).

- 게임 창을 IDE에 넣고, 편집하는 동안은 낮은 프레임으로 제한하며, 숨기면 잠시 내려 둡니다
- 백그라운드에서 시작합니다: 쓰던 앱의 포커스나 마우스를 게임이 가져가지 않습니다
- 저장 시 핫스왑(IDE 밖에서 고친 파일도), "같은 월드로 재시작"
- JetBrains Runtime에서는 메서드와 필드의 추가·삭제도 바로 반영되고, 없으면 클릭 한 번으로 내려받습니다
- 빌드가 그대로면 재시작할 때 Gradle을 건너뜁니다: 게임을 마지막 명령줄로 바로 다시 띄웁니다
- 빌드 파일에서 마인크래프트 버전과 로더를 알아냅니다(다중 프로젝트, Stonecutter 방식 구조도)
- 월드 스냅샷, 버려도 되는 테스트 월드, 같은 마인크래프트 버전의 모든 프로젝트가 함께 쓰는 월드
- F11 전체화면이면 IDE 밖으로 나갔다가, 다시 누르면 IDE 안으로 돌아옵니다

**현황:** Windows와 Linux(X11)의 Fabric 1.21.1 개발 클라이언트, IntelliJ IDEA 2026.1 이상.
모든 로더와 여러 마인크래프트 버전이 필요한 훨씬 큰 모드 옆에서 자랐기 때문에, Forge, NeoForge와 다른 버전도 그쪽이
넓어지는 대로 따라갑니다.

### 지원 버전

| 마인크래프트 | Fabric | Quilt | NeoForge | Forge |
|---|:-:|:-:|:-:|:-:|
| 26.3 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.21.11 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.21.1 | ✅ | ⏳ | 🧪 | ⏳ |
| 1.20.4 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.20.1 | ⏳ | ⏳ | ⏳ | 🧪 |
| 1.19.2 | ⏳ | ⏳ | ❌ | ⏳ |
| 1.18.2 | ⏳ | ⏳ | ❌ | ⏳ |
| 1.16.5 | ⏳ | ⏳ | ❌ | ⏳ |

✅ 지원 · 🧪 개념 검증(`poc/embed`)에서 동작, 플러그인에는 아직 · ⏳ 아직 · ❌ 그 버전용 로더 릴리스가 없음(Fabric, Quilt, NeoForge,
Forge 공식 버전 목록으로 확인)

<details>
<summary>1.16.5 이후 모든 정식 버전(35개)</summary>

| 마인크래프트 | Fabric | Quilt | NeoForge | Forge |
|---|:-:|:-:|:-:|:-:|
| 26.3 | ⏳ | ⏳ | ⏳ | ⏳ |
| 26.2 | ⏳ | ⏳ | ⏳ | ⏳ |
| 26.1.2 | ⏳ | ⏳ | ⏳ | ⏳ |
| 26.1.1 | ⏳ | ⏳ | ⏳ | ⏳ |
| 26.1 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.21.11 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.21.10 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.21.9 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.21.8 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.21.7 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.21.6 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.21.5 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.21.4 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.21.3 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.21.2 | ⏳ | ⏳ | ⏳ | ❌ |
| 1.21.1 | ✅ | ⏳ | 🧪 | ⏳ |
| 1.21 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.20.6 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.20.5 | ⏳ | ⏳ | ⏳ | ❌ |
| 1.20.4 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.20.3 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.20.2 | ⏳ | ⏳ | ⏳ | ⏳ |
| 1.20.1 | ⏳ | ⏳ | ⏳ | 🧪 |
| 1.20 | ⏳ | ⏳ | ❌ | ⏳ |
| 1.19.4 | ⏳ | ⏳ | ❌ | ⏳ |
| 1.19.3 | ⏳ | ⏳ | ❌ | ⏳ |
| 1.19.2 | ⏳ | ⏳ | ❌ | ⏳ |
| 1.19.1 | ⏳ | ⏳ | ❌ | ⏳ |
| 1.19 | ⏳ | ⏳ | ❌ | ⏳ |
| 1.18.2 | ⏳ | ⏳ | ❌ | ⏳ |
| 1.18.1 | ⏳ | ⏳ | ❌ | ⏳ |
| 1.18 | ⏳ | ⏳ | ❌ | ⏳ |
| 1.17.1 | ⏳ | ⏳ | ❌ | ⏳ |
| 1.17 | ⏳ | ⏳ | ❌ | ❌ |
| 1.16.5 | ⏳ | ⏳ | ❌ | ⏳ |

</details>

하한은 마지막 Java 8 버전인 **1.16.5**입니다. 그보다 오래된 버전은 대상이 아닙니다. 임베드와 게임 안 에이전트는 개념 검증에서는
그 버전들에서도 동작합니다(바닐라 1.7.10, 1.12.2, 1.13.2와 Forge 1.12.2, 그리고 바닐라 1.16.5, 1.21.1, 26.3).
Windows 10/11과 Linux X11(IntelliJ를 XToolkit으로), IntelliJ IDEA 2026.1 이상. macOS는 아직.

## 얼마나 줄어드나

대부분의 수정은 게임을 재시작할 필요가 없습니다. 얼마나 그런지 보려고 대형 오픈소스 모드 9개(Fabric API, Sodium,
Lithium, Iris, Create, Applied Energistics 2, Botania, Farmer's Delight, Mod Menu)의 최근 커밋 1,080개를, 실행 중인 클라이언트가
각 변경을 반영하려면 무엇이 필요한지로 나눴습니다. 그다음 PC 한 대에서 작은 테스트 모드와 실제 다중 프로젝트 모드(Gradle
프로젝트 9개. Fabric Loader가 불러오는 모드는 65개지만 대부분은 자체 모드가 아니라 Fabric API 모듈, 라이브러리, 같이 쓰는
다른 모드)로 경로마다 걸리는 시간을 쟀습니다:

| 수정-실행 1회당 기다리는 시간 | 작은 모드 | 다중 프로젝트 모드 |
|---|---|---|
| 매번 재시작(`runClient`로 바로 월드 진입) | 44초 | 83초 |
| 기본 HotSwap(Gradle 컴파일, 구조 변경은 재시작) | 26~30초 | 50~57초 |
| JetBrains Runtime에서 기본 HotSwap(구조 변경도 반영) | 20~25초 | 39~49초 |
| **SulfurFrame** | **8~17초** | **11~30초** |

재시작보다 63~87%, 기본 HotSwap보다 44~78%, JetBrains Runtime에서의 기본 HotSwap보다 35~72% 덜 기다립니다. JBR 줄은 멤버
추가·삭제가 바로 반영된다는 점만 기본 HotSwap과 다릅니다. 여전히 Gradle로 컴파일하고, 바뀐 Mixin은 Mixin의 hotswap 에이전트
(SulfurFrame이 붙임) 없이는 대상에 다시 적용되지 않아서, 거기서는 Mixin을 재시작으로 셉니다. 범위는 커밋 하나를 한 번으로
치는 경우(가장 느린 변경이 결정)부터 바뀐 파일 하나를 한 번으로 치는 경우까지입니다. 그중 65~85%가 바로 반영됩니다:
메서드 본문과 새 멤버(JetBrains Runtime이 있을 때, 설치 참고), Mixin, assets나 data.

0.3.0부터는 새 블록·아이템 등록과 기존 것의 설정 변경, `onInitialize`, enum 상수, 새 Mixin, 실행 중 더한 액세스 와이드너 항목(다시 빼기 포함), 데이터 리로드 이벤트(명령어, 루트 테이블), 월드 데이터
(월드 재입장), 프로젝트 타입끼리의 상속 변경도 재시작 없이 들어갑니다
(위 숫자는 그 전에 잰 것이라 이 몫이 빠져 있습니다). 나머지는 재시작이 필요합니다(모드 메타데이터, 빌드 파일, 상속에 JDK 타입 넣기
등). 재시작은 그사이 빌드 파일이
바뀌지 않았다면 Gradle을 건너뛰고(모드 메타데이터는 지난 빌드의 값으로 직접 채우고, 액세스 와이드너는 Fabric Loader가 시작할 때 적용) 게임을 마지막에 띄웠던 명령줄로 다시 띄웁니다. 그사이 저장한 코드와 리소스는
먼저 컴파일하고 복사합니다. 다중 프로젝트 모드에서는 재시작이 81초에서 64초로 줄었고, 작은 모드에서는 Gradle이 빨라서 거의
차이가 없었습니다(32초 → 30초). 커밋 표본으로는 어떤 재시작이 Gradle을 건너뛸지 알 수 없어서, 범위의 큰 쪽 끝은 커밋 단위에
모든 재시작을 Gradle 경유로, 작은 쪽 끝은 파일 단위에 모든 재시작을 Gradle 없이로 셉니다. 프로젝트의 Gradle이 느릴수록 효과가
커집니다. 방법, 스크립트, 원자료: [`sf-idea-plugin/docs/effect-study`](sf-idea-plugin/docs/effect-study)와 플러그인 README.

## 설치

- [JetBrains Marketplace](https://plugins.jetbrains.com/plugin/36205-sulfurframe)에서: *Settings → Plugins →
  Marketplace*에서 **SulfurFrame**을 검색합니다.
- 릴리스 zip으로: [Releases](https://github.com/0LUCID0/SulfurFrame/releases)에서 `SulfurFrame-<버전>.zip`을 받은 뒤
  *Settings → Plugins → ⚙ → Install Plugin from Disk…*.

Fabric 모드 프로젝트를 열고 **SulfurFrame** 툴윈도우의 *Run client*를 누르면 됩니다.

**구조 변경 핫스왑에는 게임의 Java 버전에 맞는 JetBrains Runtime(JBR)이 필요합니다.** Run client는 게임을 JBR과
`-XX:+AllowEnhancedClassRedefinition`으로 띄워서, 메서드와 필드를 추가하거나 지워도 바로 교체됩니다. 일반 JVM에서는 메서드
본문 변경만 반영되고, 재시작이 필요한 클래스를 SulfurFrame이 알려 줍니다. SulfurFrame은 `~/.jdks`에서 JBR을 찾고(마인크래프트
26.x에는 IDE 자신의 JBR 25를 씁니다), 맞는 것이 없으면 Run client가 원클릭 다운로드를 제안합니다(마인크래프트 1.21.1은 JBR
21). 직접 설치해도 됩니다: *File → Project Structure → SDKs → + → Download JDK…*, 공급자 **JetBrains Runtime**. 빌드 파일은
건드리지 않습니다: 그 실행에서만 Gradle init script가 게임의 실행기를 바꿉니다.

SulfurFrame은 자기가 한 일(교체, 리로드, 재시작)을 `~/.sulfurframe/logs`에 14일 동안 남겨서, 나중에 작업 기록을 돌아볼 수
있습니다. 기록은 내 PC에만 있고 어디로도 보내지 않습니다.

## 빌드

```bash
./gradlew buildPlugin          # → sf-idea-plugin/build/distributions/SulfurFrame-<버전>.zip
./gradlew check verifyPlugin   # fixture 자가 테스트 + JetBrains Plugin Verifier
```

JDK 25가 필요합니다(Gradle이 `~/.jdks`나 표준 설치 위치에서 찾습니다). 빌드는 `gradle.properties`의 `platformVersion`에 맞는
IntelliJ IDEA를 내려받습니다. 설치된 IDE를 쓰려면 `-PideaHome=<설치 폴더>`를 주거나 `IDEA_HOME`을 설정합니다.

릴리스: `PUBLISH_TOKEN`을 설정하고(서명하려면 `CERTIFICATE_CHAIN`, `PRIVATE_KEY`, `PRIVATE_KEY_PASSWORD`도)
`./gradlew publishPlugin`.

## 코딩 에이전트 (`sf`)

터미널에서 모드를 작업하는 LLM 에이전트(Claude Code, Codex, Gemini CLI, aider...)도 게임을 쓸 수 있습니다.
SulfurFrame이 `~/.sulfurframe/bin`에 작은 `sf` 명령을 둡니다(POSIX 셸은 `sf`, Windows는 `sf.cmd`/`sf.ps1`).
프로젝트 폴더에서 실행합니다.

| 명령 | 하는 일 |
|---|---|
| `sf status` | 게임, 월드, 마지막 스왑·리로드·init 실행 결과, 최근 로그 |
| `sf wait` | 디스크에서 고친 뒤: 그 변경이 시작한 스왑을 기다렸다가 결과 출력 |
| `sf swap` | 지금 컴파일하고 스왑 |
| `sf cmd <명령어>` | 열린 월드에서 명령어 실행, 게임이 한 말 출력(게임이 거부하면 종료 코드 1) |
| `sf look`, `sf stats`, `sf shot` | 조준점 대상, fps와 메모리, 스크린샷(PNG 경로) |
| `sf click <x> <y>` | 열린 화면에서 왼쪽 클릭, 좌표는 `sf shot` 이미지의 픽셀(Fabric 1.21.1). 직접 플레이 중인 게임이면 한 번 물음 |
| `sf log [n] [글자]` | 게임 로그의 마지막 줄 |
| `sf restart`, `sf quit` | 같은 월드로 재시작(필요 없으면 Gradle 없이), 저장하고 종료. 직접 플레이하는 게임이면 에이전트의 재시작·종료는 먼저 게임 채팅과 IntelliJ에서 물음, Later를 고르면 대기 |
| `sf runclient [--last-world \| --world W]` | 게임이 꺼져 있을 때 Run client처럼(Gradle 먼저) 시작, 마지막에 플레이한 월드나 W로 바로 들어감. 게임을 멈춰야 하는 변경에: `sf quit`, 변경, `sf runclient --last-world` |
| `sf test [이름]` | 실행 중인 게임에 SulfurFrame 자체 런타임 테스트(데모 모드에서만) |
| `sf run [--world W \| --last-world]` | **IntelliJ 없이**: 터미널에서 게임을 띄우고, 저장한 변경을 스왑하고, 위 명령에 답함 |
| `sf jbr [버전]` | 에이전트가 아니라 사용자용: 게임에 필요한 JetBrains Runtime을 `~/.jdks`에 받음(JetBrains에서, 체크섬 확인, 먼저 물음) |
| `sf feedback <글>` | SulfurFrame이 잘못 동작했을 때: 그 순간의 상태와 함께 로컬에 저장 |
| `sf feedback send` | 에이전트가 아니라 사용자가 실행: 저장된 보고를 이름·경로를 가린 GitHub 이슈로 브라우저에 엽니다. Submit을 눌러야 올라갑니다 (IntelliJ 알림에서도 같은 일을 할 수 있음) |
| `sf relay` | 그 피드백을 SulfurFrame을 고치는 에이전트에게 넘김(`~/.sulfurframe/relay.conf`에서 설정) |

종료 코드: 0 완료, 1 게임이 거부, 2 오류, 3 응답하는 IDE나 `sf run`이 없음. 요청은 `~/.sulfurframe/bridge`의
파일로 주고받고, 네트워크로 듣는 것은 없습니다. Settings | Tools | SulfurFrame에서 끌 수 있습니다.

`sf run`에는 SulfurFrame이 한 번은 켜진 IntelliJ 설치가 필요합니다. 그때 `sf` 스크립트가 만들어지고, `sf run`은 IDE의
라이브러리 두 개를 빌려 씁니다(IDE를 켤 필요는 없음). Java는 두 가지가 쓰입니다.
- `sf run` 자체는 Java 25로 돕니다. 플러그인이 켜질 때 적어 둔 그 IntelliJ의 JetBrains Runtime을 쓰므로(`SF_JAVA`로
  바꿀 수 있음) 따로 설치할 것은 없습니다.
- 게임은 그 마인크래프트 버전이 요구하는 Java로 돕니다(1.21.x는 Java 21). 그 버전의 JetBrains Runtime이 `~/.jdks`에
  있으면 필드와 메서드 추가도 핫스왑되고, 없으면 메서드 본문만 됩니다. 프로젝트 폴더에서 **`sf jbr`**를 실행하면 맞는 것을
  JetBrains에서 받아 줍니다(무엇을 받을지 보여 주고 먼저 물음, 약 230 MB). 직접 받으려면
  [JetBrains Runtime 릴리스](https://github.com/JetBrains/JetBrainsRuntime/releases)에서 OS와 CPU에 맞는 **JBR SDK**를 받아
  `~/.jdks/<그 폴더>/bin/java`가 생기도록 풀어 주세요.

에이전트에게 사용 흐름(수정, `sf wait`, 확인, 재시작이 필요한 경우, `sf feedback`)을 알려 주는 스킬
[`skills/sulfurframe`](skills/sulfurframe/SKILL.md)이 준비되어 있습니다. 이 저장소에서 바로 설치할 수 있습니다.

- **Claude Code**(이 저장소의 마켓플레이스에 있는 플러그인):
  ```
  /plugin marketplace add 0LUCID0/SulfurFrame
  /plugin install sulfurframe@sulfurframe
  ```
  셸에서는 같은 명령을 `claude plugin ...`으로 씁니다. 새 버전은 `/plugin marketplace update sulfurframe`으로 받습니다.
- **Codex, Gemini CLI, Cursor, OpenCode, GitHub Copilot 등 다른 에이전트**([`skills`](https://github.com/vercel-labs/skills) CLI, Node.js 22 이상):
  ```
  npx skills add 0LUCID0/SulfurFrame
  ```
  모드 프로젝트 폴더에서 실행합니다. 에이전트를 고르려면 `-a <에이전트>`, 모든 프로젝트에 쓰려면 `-g`를 붙입니다.
- **직접 복사:** `skills/sulfurframe` 폴더를 모드 프로젝트의 `.claude/skills/`(Claude Code)나 `.agents/skills/`(Codex처럼
  그 폴더를 읽는 에이전트)에 복사합니다.

## 구성

- `sf-idea-plugin/` – 플러그인(설계 메모와 테스트 기록은 [README](sf-idea-plugin/README.ko.md))
- `poc/agent/` – 게임에 붙는 Java 에이전트(프레임 제한, 포커스 보정, 통계). 플러그인에 함께 들어갑니다
- `poc/embed/`, `poc/profile/` – 개념 검증(PoC)과 옵션 동기화 핵심

## 문서

모든 문서는 영어와 한국어로 있습니다. 각 페이지 맨 위의 전환 링크로 다른 언어로 갈 수 있습니다. "원문"은 먼저 쓰는 쪽이고,
둘이 다르면 원문이 맞습니다.

| 문서 | English | 한국어 | 원문 |
|---|---|---|---|
| 개요(이 페이지) | [README.md](README.md) | [README.ko.md](README.ko.md) | English |
| 플러그인: 설계 메모, 측정, 테스트 기록 | [sf-idea-plugin/README.md](sf-idea-plugin/README.md) | [README.ko.md](sf-idea-plugin/README.ko.md) | 한국어 |
| 목표(약속 아님) | [sf-idea-plugin/docs/roadmap.md](sf-idea-plugin/docs/roadmap.md) | [roadmap.ko.md](sf-idea-plugin/docs/roadmap.ko.md) | 한국어 |
| 임베딩 PoC와 javaagent | [poc/embed/README.md](poc/embed/README.md) | [README.ko.md](poc/embed/README.ko.md) | 한국어 |
| 프로필·월드·옵션 동기화 PoC | [poc/profile/README.md](poc/profile/README.md) | [README.ko.md](poc/profile/README.ko.md) | 한국어 |

## 라이선스

[MIT](LICENSE). Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.
Minecraft is a trademark of Mojang Synergies AB.
