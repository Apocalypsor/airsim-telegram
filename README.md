<div align="center">

<img src="docs/images/icon.png" width="112" alt="TeleSIM 图标">

# TeleSIM

**把安卓手机的电话和短信接到 Telegram**

[下载安卓端](https://github.com/Apocalypsor/telesim/releases/latest) · [部署服务端](docs/deploy.md) · [快速开始](#快速开始) · [常见问题](docs/deploy.md#排查)

[![最新版本](https://img.shields.io/github/v/release/Apocalypsor/telesim?label=%E7%89%88%E6%9C%AC)](https://github.com/Apocalypsor/telesim/releases/latest)
[![CI](https://github.com/Apocalypsor/telesim/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/Apocalypsor/telesim/actions/workflows/ci.yml)
![Android 10+](https://img.shields.io/badge/Android-10%2B-3ddc84?logo=android&logoColor=white)
[![许可证](https://img.shields.io/badge/%E8%AE%B8%E5%8F%AF%E8%AF%81-PolyForm%20Noncommercial-blue)](LICENSE)

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/screenshots-dark.webp">
  <img src="docs/images/screenshots-light.webp" alt="Telegram 小程序的短信列表、短信会话、来电和通话界面">
</picture>

<sub>随身带的 iPhone：Telegram 小程序</sub>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/android-dark.webp">
  <img src="docs/images/android-light.webp" alt="安卓端的连接状态、短信列表、短信会话和通话界面">
</picture>

<sub>放在家里的安卓手机：TeleSIM App</sub>

</div>

安卓手机插着 SIM 卡放在家里，人在外面只带 iPhone，用 Telegram 就能收发短信、接打电话。iPhone 上不用装别的 App，服务端跑在你自己的机器上。

## 功能

- 💬 **短信**：新短信推送到 Telegram，验证码一键复制，直接回复那条消息就是回短信。
- 📞 **打电话**：在 Telegram 小程序里拨号，双向通话，支持静音和按键音。
- 📲 **接电话**：来电推送到 Telegram，点开接听或直接拒接。
- 🔔 **锁屏响铃**：再准备一个 Telegram 小号，来电会弹出 iPhone 的系统来电界面，锁屏也能接。
- 🧵 **按联系人分话题**：把机器人加进一个群，每个联系人一个话题，短信和通话记录放在一起，直接写字就是回短信。
- 📶 **掉线提醒**：手机 10 分钟连不上就发消息告诉你，恢复后再说一声。
- 🗂️ **多台手机、双卡**：都在一个面板里，卡名和号码可以自己改。
- 📱 **安卓手机照常用**：App 自带拨号、通话记录和短信界面，在这台手机上也能直接接打电话、收发短信。
- 🔒 **只认你一个人**：只有你的 Telegram 账号能用，别人发消息会被忽略。

## 工作原理

```mermaid
flowchart LR
  SIM[运营商] <--> A[安卓手机] <--> S[你的服务端] <--> T[Telegram]
```

安卓端负责真正的电话和短信，服务端负责转发，iPhone 上只有 Telegram。设计细节见 [规划](docs/plan.md)。

## 快速开始

需要准备：

- 一台 Android 10 或更新版本、插着 SIM 卡的手机
- 一台能跑 Docker 的机器，和一个 https 地址，只在 Tailscale 内网里也行
- 一个 Telegram 机器人，在 [@BotFather](https://t.me/BotFather) 里新建

**1. 启动服务端**

```sh
mkdir -p telesim/data && cd telesim
curl -fsSL -o compose.yaml https://raw.githubusercontent.com/Apocalypsor/telesim/main/deploy/compose.yaml
curl -fsSL -o .env https://raw.githubusercontent.com/Apocalypsor/telesim/main/deploy/.env.example
chmod 600 .env && sudo chown 1000:1000 data
```

填好 `.env` 里的前三个变量，再运行 `docker compose up -d`。https 和锁屏响铃怎么配，见 [部署说明](docs/deploy.md)。

**2. 安装安卓端**

从 [Releases](https://github.com/Apocalypsor/telesim/releases/latest) 下载 APK，启动 Shizuku 并授权，把 TeleSIM 设为默认电话应用。完整步骤见 [安卓说明](apps/android/README.md)。

**3. 绑定**

给机器人发 `/pair`，把服务器地址和配对码填进安卓 App。然后按 [真机验收](docs/device-checklist.md) 打一通电话试试。

## 使用前要知道

- **不配小号就不会响铃。** 来电只是一条 Telegram 消息，可能会漏接。
- **用小程序通话时，它要留在前台。** 锁屏或切走后 iPhone 会关掉麦克风，20 秒没回来就自动挂断。用小号接的来电没有这个限制。
- **通话声音取决于手机型号。** 它要靠 Shizuku 或 Root 从安卓系统里取，不是每台手机都行。
- **推送的短信会经过 Telegram。** 机器人的消息不是端到端加密的。
- **不能代替手机自带的紧急呼叫。**

## 文档

| 文档 | 内容 |
| --- | --- |
| [部署](docs/deploy.md) | 服务端、https、锁屏来电、分话题、更新和备份、排查 |
| [安卓端](apps/android/README.md) | 安装、权限、检查通话声音、自己构建 |
| [真机验收](docs/device-checklist.md) | 装好后逐项确认能用 |
| [规划](docs/plan.md) | 做什么、不做什么、为什么这样设计 |
| [协议](docs/protocol.md) | 手机、服务端、小程序之间的接口 |

## 开发

需要 [Bun](https://bun.sh) 1.4.5。安卓端和端到端测试还需要 Android SDK 37.2 和 JDK 21 以上。

```sh
bun install
bun lint && bun typecheck && bun run test
bun run build

./apps/android/test.sh   # 构建 debug APK，再跑安卓单元测试
bun run e2e              # 自动启动一个临时安卓模拟器
```

服务端在 `apps/server`，小程序在 `apps/page`，安卓端在 `apps/android`。代码约定和发版方法见 [AGENTS.md](AGENTS.md)。

## 致谢

- [AirSIM](https://github.com/kai-wu-cortex/AirSIM)：安卓端基于它修改，本项目不是它的官方版本。
- [Backdrop](https://github.com/Kyant0/AndroidLiquidGlass)：安卓端的液态玻璃效果。
- [Icons8](https://icons8.com)：应用图标。

## 许可证

[PolyForm Noncommercial 1.0.0](LICENSE)，禁止商用。第三方组件见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
