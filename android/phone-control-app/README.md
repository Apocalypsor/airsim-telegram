# AirSIM 安卓控制端

[AirSIM Telegram 安卓端](../../android-standalone/README.md)的共享源码，从 AirSIM 提交 `018ef09` 导入。安装、绑定、构建和发布都看那份说明，这里只记录实现上的约束。

只发布 standalone。本目录的 `AndroidManifest.xml` 是上游 AVF 版的清单，局域网直连、蓝牙直连、iPhone 配对和 AVF 相关源码也留在目录里，只为方便以后合并上游。standalone 不声明、不启动它们。

## 主要职责

- 申请并维护默认电话应用角色，监听来电、拨出、接通、挂断和按键音。
- 绑定服务器，保持命令连接，把通话和短信事件发给服务器，并执行服务器下发的拨号、挂断和发短信命令。
- 管理 Shizuku 或 Root 权限通道，启动[通话音频桥](../phone-audio-bridge/README.md)。
- 提供本机电话、短信界面和故障诊断。

## 默认通话卡

「设置 → 默认通话卡」支持选择已启用的 SIM/eSIM，或保持「跟随系统默认」。选项保存在本地，用于从 Telegram 和本机拨号，不改变系统默认通话卡及短信卡。

读取可选卡需要现有的电话状态权限，号码展示权限为可选。每次拨号使用系统提供的 `PhoneAccountHandle` 并重新检查其是否仍启用；指定卡不可用时返回明确错误，不静默切换其他卡。系统紧急呼叫路由不受此选项保证。

## 本机输出与通话音频桥

「设置 → 远端通话音量与本机声音」提供「自动适配」「保留通话音量」和「降低本机声音」。最低非零档仍可能漏音，部分手机还会同时降低传到 Telegram 的音量。遇到远端音量过低时请改用「保留通话音量」。虚拟免提与兼容上行属于实验功能，最低要求 Android 13。

Shizuku 服务断开时，旧服务会等到系统音频回到正常模式且 PCM 会话关闭，两者持续空闲至少 400 毫秒才恢复音频状态并释放独占锁。仅关闭 AirSIM 界面或出现一次音频错误不会触发这项清理。若无法确认系统通话状态，会保留已有的桥。新服务最多等待约 2 秒获取锁，超时会报告占用，不强制结束旧进程。

恢复失败会保留原始状态并退避重试；App 失联后由权限服务的租约触发恢复。同一次开机内权限进程异常退出，可在下次取得音频桥控制权时恢复已保存状态。底层系统调用持续阻塞或权限进程被强杀期间无法承诺立即恢复。

## 测试

```sh
./android/phone-control-app/test.sh
```

完整检查用 `./android-standalone/test.sh`，它会先构建 APK，再运行依赖构建产物的测试。绑定表单、配对链接和联系人查询可以单独用 `sh android/phone-control-app/test-telegram.sh` 检查。

## 双卡短信接收

接收时按系统提供的订阅 ID、卡槽和本机收件号码核对活动 SIM。号码仅在系统提供且具备相应权限时可读。不同线索冲突时保留短信，接收卡记为未知。Standalone 对通知、短信广播和收件箱记录做关联时保留已知属于不同卡的消息。

## 短信发送

发信前先检查设备能力。Android 13 起，系统声明 `android.hardware.telephony.messaging` 时直接通过。对于漏报该特性的固件和 Android 10–12，只有设备声明 `android.hardware.telephony` 且 `TelephonyManager` 确认支持短信时才通过，避免把仅支持蜂窝数据的设备当作短信设备。发送权限和短信 SIM 仍单独检查。

收到指定卡的命令后，先确认该账户唯一对应有效的短信订阅。指定卡不可用或映射冲突时会返回错误。只有未指定卡时才使用系统默认短信卡。经系统短信服务分段发送时，每一段都收到系统「已发送」回执后，才向服务器回报成功。这个回执表示手机已把短信交给运营商网络，不代表收件人已收到。超时或失败时，请先在手机短信记录中核对，避免重复发送。短信命令与 Telecom 通话 ID 控制相互独立。

Shizuku 发信在 UserService 内清除传入的 Binder 调用身份，并在 `finally` 中恢复。shell 进程使用系统派生的 `com.android.shell` Context；API 30+ 补齐 `app_process` 缺少的电话服务注册表，API 31+ 使用 Context 创建指定 SIM 的 `SmsManager`。指定 SIM 初始化失败时返回错误，不降级到默认卡。Shizuku 返回 `ok` 仅表示 API 接受请求，不是运营商发送回执或收件人送达回执。

2026-10-21，该路径在一台红米（私有 Android build 103）上验证了锁屏、熄屏发信，无需操作确认弹窗，也未使用 root、关闭系统优化或更换默认短信 App。其他 ROM、双卡切换、长短信和重启恢复尚未完成真机验证。此修改不涉及 5G 消息／RCS 接收。`sh android/phone-control-app/test-privileged-sms.sh` 可单独运行身份、SIM 选择和失败路径的 JVM 回归测试；这些测试不代替厂商系统实测。

Shizuku 读收件箱不经 `ContentResolver`。UserService 是 `app_process` 起的 shell／root 进程，没有 ActivityManager 的 App 记录，Context 的调用包名也不属于该 uid，用 `ContentResolver` 查询必然抛 `SecurityException`。现与 AOSP `content` 命令相同：用 `getContentProviderExternal` 取 SMS provider，以 shell 身份查询（Shizuku 以 root 运行时为 `root`；API 31+ 用 `AttributionSource`，API 29–30 用调用包名），用完 `removeContentProviderExternalAsUser` 释放。返回行带 `sub_id`，供卡槽标注。AirSIM 自带的 root 通道仍未实现收件箱读取，只用本地视图。

2026-11-02，该路径在一台小米 13 Pro（HyperOS 3.0 / Android 16）上验证：`shizuku_sms_inbox_failed` 不再出现，`sms_inbox_scan source=shizuku` 每 30 秒成功一次。该机此前从未走通这条路径，一直退回 App 自身被过滤的收件箱视图。真实来信经此路径转发、API 29–30 的接口形状尚未在真机验证。`sh android/phone-control-app/test-privileged-sms.sh` 同时运行该路径的 JVM 回归测试。

## Shizuku 收件箱首次追平（2026-11-02）

第一次成功读取特权收件箱时固定一个 15 分钟窗口，只转发窗口内收到的短信；旧行只推进持久游标。每批最多 100 行，满批继续追平，不足一批才记录完成。窗口在批次和重启之间保持不变，完成后恢复正常游标补收，不截断日常离线期间的短信。优先以手机接收时间判断窗口，无接收时间才回退运营商时间；无有效时间的旧记录不生成新通知。空扫描只在首次追平完成时记日志，后续仅有新短信时记录。

反射调用显式允许访问非公开代理类的公开方法，覆盖 API 29/30/31/36 的测试形状；参见 [AOSP ContentProviderProxy](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-11.0.0_r25/core/java/android/content/ContentProviderNative.java)。JVM 回归不能替代对应 Android 版本的真机验证。
