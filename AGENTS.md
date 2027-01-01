# AGENTS.md

给在这个仓库里写代码的 agent 看的规则。先读这里，再读 [规划](docs/plan.md) 和 [协议](docs/protocol.md)。

## 仓库地图

- `apps/server`：服务端。Bun、Elysia、Drizzle、`bun:sqlite`。
- `apps/page`：Telegram Mini App。React、shadcn/ui、TanStack Router 和 Query、Tailwind。
- `android`、`android-standalone`：从 AirSIM 导入的安卓源码，路径与上游一致，只发布 standalone。
- `tests/e2e`：端到端测试。
- `docs`：当前有效的规划、协议、部署和验收说明。不写历史过程。

## 命令

在仓库根目录运行：

| 命令 | 用途 |
| --- | --- |
| `bun install` | 装依赖 |
| `bun lint` | Biome 检查，`bun lint --write` 自动修 |
| `bun typecheck` | 类型检查 |
| `bun run test` | 服务端和页面的单元测试 |
| `bun run build` | 构建 Mini App |
| `bun run db:generate` | 改了 `schema.ts` 后生成迁移，迁移要一起提交 |
| `./android-standalone/build.sh` | 构建 debug APK |
| `./android-standalone/test.sh` | 安卓测试，别和构建同时跑，它们共用输出目录 |
| `bun run e2e` | 端到端测试，会自己启动模拟器 |

提交前至少跑 `bun lint`、`bun typecheck` 和改动涉及的测试。

## 必须守住的行为

[规划](docs/plan.md#可靠性规则)里的五条可靠性规则。改到相关代码时，对应的测试必须还在并通过。另外：

- **两端一起改。** 手机接口的生产方在 `android`，消费方在 `apps/server`；应用接口反过来。改一边必须改另一边、`docs/protocol.md` 和测试。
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

- 改动尽量小而集中，方便以后合并上游。不重排、不格式化上游代码。
- 上游的音频、机型适配和重连代码没有真机证据不要动。
- 上游的 shell 测试会检查源码文本。行为变了就改断言，不要为了通过测试保留没用的代码。
- 需要 Android SDK 35、Build Tools 35.0.0 和 JDK 17 或更新版本。

## 提交

用 Conventional Commits，如 `feat(server): …`、`fix(android): …`。不提交密钥、APK、数据库、录音或真实号码；测试号码用 `555` 号段或明显的假号码。

## 许可证

安卓源码和手机协议来自 [AirSIM](https://github.com/kai-wu-cortex/AirSIM)，整个仓库沿用 PolyForm Noncommercial 1.0.0。保留 `LICENSE`、`NOTICE` 和 `THIRD_PARTY_NOTICES.md`，不要暗示这是 AirSIM 官方版本。
