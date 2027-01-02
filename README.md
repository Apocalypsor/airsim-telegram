# TeleSIM

把安卓手机的电话和短信接到 Telegram。手机放家里插着 SIM 卡，iPhone 上只用 Telegram 就能收发短信、打电话、接电话，不用装别的 App。

安卓端改自 [AirSIM](https://github.com/kai-wu-cortex/AirSIM)，这不是 AirSIM 官方版本。

## 能做什么

- **短信**：新短信推送到 Telegram，验证码一键复制；直接回复那条消息就是回短信。
- **打电话**：在小程序里拨号，双向通话，支持静音和按键音。
- **接电话**：来电推送到 Telegram，点开接听，或者直接拒接。再准备一个 Telegram 小号，来电就会弹出 iPhone 的系统来电界面，锁屏也能接。
- **掉线提醒**：手机 10 分钟连不上就发消息告诉你，连上后再说一声。
- **多台手机、双卡**都支持。只有你自己的 Telegram 账号能用。

## 要先知道的限制

- **不配小号的话，来电不会像普通电话那样响铃**，只是一条 Telegram 消息，可能会漏接。
- **用小程序通话时，它要留在前台。** 锁屏或切走后 iPhone 会关掉麦克风，对方听不到你说话；20 秒没回来就自动挂断。用小号接的来电没有这个限制。
- 通话声音要靠 Shizuku 从安卓系统里取，能不能用取决于手机型号。
- 不能代替手机自带的紧急呼叫。

## 开始使用

1. [部署服务端](docs/deploy.md)：建机器人，启动 Docker 镜像，配好 https 域名。
2. [安装安卓端](apps/android/README.md)：装 APK，开 Shizuku，设为默认电话应用。
3. 给机器人发 `/pair`，把服务器地址和配对码填进安卓 App。
4. 按 [真机验收](docs/device-checklist.md) 打一通电话试试。

## 开发

需要 [Bun](https://bun.sh) 1.4.5。安卓端和端到端测试还需要 Android SDK 35 和 JDK 21 以上。

```sh
bun install
bun lint && bun typecheck && bun run test
bun run build

./apps/android/test.sh   # 构建 debug APK，再跑安卓单元测试
bun run e2e              # 自动启动一个临时安卓模拟器
```

| 目录 | 内容 |
| --- | --- |
| `apps/server` | 服务端 |
| `apps/page` | Telegram 小程序 |
| `apps/android` | 安卓端 |
| `tests/e2e` | 端到端测试 |
| `deploy` | 镜像和部署配置 |
| `docs` | 规划、协议、部署和验收说明 |

- [规划](docs/plan.md)：做什么、不做什么、为什么这样设计
- [协议](docs/protocol.md)：手机、服务端、小程序之间的接口
- [AGENTS.md](AGENTS.md)：代码约定

每次推送到 `main` 只跑一个 CI：代码检查和单元测试，改到安卓代码再加安卓测试，通过后更新 `latest` 镜像。

发版时改 `package.json`、`apps/android/AndroidManifest.xml` 和 `apps/android/README.md` 里的版本号，推送到 `main`。CI 发现这个版本还没发布，会再跑端到端测试，通过后发布带版本号的镜像和签名 APK，并打上标签。

## 许可证

[PolyForm Noncommercial 1.0.0](LICENSE)，禁止商用，沿用自 AirSIM。第三方组件见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
