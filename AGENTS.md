# AGENTS.md

给在这个仓库里写代码的 agent 看的规则。先读这里，再读 [规划](docs/plan.md) 和 [协议](docs/protocol.md)。

## 仓库地图

- `apps/server`：服务端。Bun、Elysia、Drizzle、`bun:sqlite`。
- `apps/page`：Telegram Mini App。React、shadcn/ui、TanStack Router 和 Query、Tailwind。
- `apps/android`：安卓端。界面在 `ui`，用 Kotlin、Jetpack Compose 和 Material 3；电话、短信和连接在 `src`，用 Java，改自 AirSIM。
- `.agents/skills`：写安卓界面时用的 skill，来自 [android/skills](https://github.com/android/skills) 和 [impeccable](https://github.com/pbakaus/impeccable)。
- `tests/e2e`：端到端测试。
- `deploy`：Dockerfile、Compose 配置和环境变量示例。构建镜像要在根目录运行 `docker buildx build -f deploy/Dockerfile .`。
- `docs`：当前有效的规划、协议、部署和验收说明，README 用的图片在 `docs/images`。不写历史过程。

根目录只放工具必须在那里找到的文件，其他配置放进用它的目录。

## 命令

在仓库根目录运行：

| 命令 | 用途 |
| --- | --- |
| `bun install` | 装依赖 |
| `bun lint` | Biome 检查，`bun lint --write` 自动修。Biome 不支持 Java 和 Kotlin |
| `bun typecheck` | 类型检查 |
| `bun run test` | 服务端和页面的单元测试 |
| `bun run build` | 构建 Mini App |
| `bun run db:generate` | 改了 `schema.ts` 后生成迁移，迁移要一起提交 |
| `./apps/android/format.sh` | 格式化 Java 和 Kotlin，加 `--check` 只检查 |
| `./apps/android/build.sh` | 构建 debug APK |
| `./apps/android/test.sh` | 构建并跑安卓单元测试，后面加套件名只跑那几个。别和构建同时跑，它们共用输出目录 |
| `bun run e2e` | 端到端测试，会自己启动模拟器 |

提交前至少跑 `bun lint`、`bun typecheck` 和改动涉及的测试。

## 必须守住的行为

[规划](docs/plan.md#可靠性规则)里的可靠性规则。改到相关代码时，对应的测试必须还在并通过。另外：

- **两端一起改。** 手机接口的一端在 `apps/android`，另一端在 `apps/server`；应用接口的两端是 `apps/server` 和 `apps/page`。改一边必须改另一边、`docs/protocol.md` 和测试。服务端更新比手机快，要兼容已发布的安卓版本。
- **通话身份要写明。** 每个通话操作都带通话 ID，不从“最近的连接”猜是哪一通。
- **日志不写隐私。** 不写电话号码、短信正文、联系人、密钥、`initData`、机器人 token。通话和手机只写 ID 前 8 位。
- **不连上游的服务器。** 不能出现 `remotepilot.site`，也不向上游仓库检查更新。

## TypeScript 约定

- 独立函数用箭头函数 `const foo = () => {}`；类方法、对象方法和框架链式调用照常写。
- 只在一个文件里用的辅助函数放在文件末尾，多处使用再提出来。
- 不写只做转发的 `index.ts`。
- 类型声明紧跟在 import 后面。
- 跨包引用用 `@server/*`、`@page/*`。页面只能从服务端 `import type`。
- 页面通过 Eden 调接口，类型来自 `@server/http`，不手写请求和响应类型。
- 不用 `any`、`biome-ignore`、`@ts-ignore`。
- 注释解释为什么，不复述代码。

## 页面约定

- 组件用 shadcn/ui，缺的用 `bunx shadcn@latest add <组件>` 加进 `src/components/ui`，不另造一套。
- 服务端数据只放在 TanStack Query 缓存里，实时事件直接更新缓存。
- 颜色取 Telegram 主题变量映射出的 token，不写死。点击区域至少 44px，留出安全区。
- 文案用简体中文，写用户能懂的话，不出现 `relay`、`PCM` 这类词。

## 安卓约定

- 只留 Telegram 用得上的功能，不加局域网、蓝牙直连这类第二条通道。
- 音频、机型适配和重连代码没有真机证据不要动。
- 页面放在 `ui/app/Pages.kt` 的容器里，被盖住时仍然存活。只该在看得见时做的事，用 `polled`、`provided` 或 `LocalOnTop` 控制。
- 界面照 [DESIGN.md](apps/android/DESIGN.md) 做：颜色、动效和玻璃只用 `ui/theme`、`ui/glass` 和 `ui/common` 里现成的，不在页面里写死，不用 Toast。
- `ui` 按页面分目录，但和 `src` 同一个包 `moe.dov.telesim.phonecontrol`，因为那边的类只在包内可见。声明都用 `internal` 或 `private`。
- 会打电话、发短信、花钱的动作不能因为界面重建再做一次。
- Java 由 google-java-format、Kotlin 由 ktfmt 统一格式，提交钩子和 CI 都会检查，不手工排版。
- 测试在 `test/<套件>`，在电脑上直接跑 App 的真实代码。套件里不是 `*Tests` 的文件用来替换安卓系统类，方法签名要和真实的一致；`test/stubs` 是共用的。
- 需要 Android SDK 37.2、Build Tools 37.0.0 和 JDK 21 或更新版本。Gradle 和依赖由 `gradlew` 下载，版本写在 `gradle/libs.versions.toml`。

## 提交

用 Conventional Commits，如 `feat(server): …`、`fix(android): …`。不提交密钥、APK、数据库、录音或真实号码；测试号码用 `555` 号段或明显的假号码。

## 发版

每次推送到 `main` 只跑一个 CI：快速检查，改到安卓代码再加安卓测试，通过后更新 `latest` 镜像。

发版时改 `package.json` 和 `apps/android/README.md` 里的版本号，提交 `chore: release vX.Y.Z` 并推送到 `main`。CI 发现这个版本还没有 GitHub Release，会再跑端到端测试，通过后发布带版本号的镜像和签名 APK，并打上标签，不用手动打。次版本号和修订号都不能超过 99，安卓的内部版本号由它们算出来。

## 许可证

安卓源码和手机协议来自 [AirSIM](https://github.com/kai-wu-cortex/AirSIM)，整个仓库沿用 PolyForm Noncommercial 1.0.0。保留 `LICENSE`、`NOTICE` 和 `THIRD_PARTY_NOTICES.md`，不要暗示这是 AirSIM 官方版本。
