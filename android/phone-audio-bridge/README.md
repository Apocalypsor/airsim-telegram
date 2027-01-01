# AirSIM 通话音频桥

这个组件在 Shizuku 或 Root 的 `UserService` 中运行，访问系统通话音频，在 `127.0.0.1:7580` 向 App 的内置 Agent 提供双向声音。源码从 AirSIM 提交 `018ef09` 导入，已打包进 [AirSIM Telegram 安卓端](../../android-standalone/README.md)，不用单独安装。

## 音频方向

- 下行：`AudioRecord.VOICE_DOWNLINK` → Agent → 服务端 → Mini App
- 上行：Mini App 麦克风 → 服务端 → Agent → `USAGE_VOICE_COMMUNICATION` 与系统通话发送端口（三星用 `VOICE_TX`）
- 格式：8 kHz、单声道、PCM16LE、每帧 320 字节
- 握手：`AIRSIMPCM1\n` / `AIRSIMREADY`

音频桥不保存声音。JSONL 日志只包含生命周期、路由、帧数、字节数、峰值与错误信息。

## 构建与测试

```sh
./android/phone-audio-bridge/build.sh
```

构建会同时运行 JVM 单元测试，并输出 `android/phone-audio-bridge/build/airsim-phone-audio-bridge.jar`。

## 运行边界

- 同一时间只允许一个客户端占用通话声音。
- 通话结束或任一方向断开时立即关闭双向流。
- Android 可能回收 shell 进程；App 的 Shizuku 管理器负责检测并重启服务。
- 能否真正听到双方声音取决于机型，必须用真机通话确认。

`run-device-bridge.sh` 和 `systemd/` 只用于上游的 AVF 版。
