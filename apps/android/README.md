# TeleSIM 安卓端

装在插着 SIM 卡的安卓手机上，把电话和短信接到你自己的 Telegram 机器人。需要 Android 10 或更新版本，以及已[部署好的服务端](../../docs/deploy.md)。

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="../../docs/images/android-dark.webp">
  <img src="../../docs/images/android-light.webp" alt="连接状态、短信列表、短信会话和通话界面">
</picture>

这是 [AirSIM](https://github.com/kai-wu-cortex/AirSIM) 的非官方修改版，源码来自上游提交 `018ef09`，只保留了接 Telegram 用得上的功能，与 AirSIM 项目无关联。沿用 [PolyForm Noncommercial 1.0.0](../../LICENSE)，仅限非商业使用。

## 安装和设置

1. **安装 APK。** 从仓库的 Releases 下载 `telesim-v*.apk`，这是用固定签名打包的，以后可以直接覆盖升级。包名是 `moe.dov.telesim`，可以和原版 AirSIM 同时安装，但不要让两个 App 同时管理电话，原版要先停用。

   ```sh
   adb install -r telesim-v0.7.0.apk
   ```

2. **启动 Shizuku。** 通话声音需要 [Shizuku](https://shizuku.rikka.app/zh-hans/download/) 或 KernelSU Root。启动 Shizuku 后，在本 App 里授权。没有 Root 的手机重启后要重新启动 Shizuku。HyperOS 3 上的 Shizuku 13.6.0 会让音频桥反复退出，请用 13.5.4。
3. **设为默认电话应用。** 按 App 提示操作。不设置就不能接听、挂断和拨号。
4. **授予权限。** 电话、短信和通知是必需的。授予通讯录权限后，Telegram 里会显示联系人姓名。
5. **绑定机器人。** 在 Telegram 机器人里获取配对码，点开配对链接，或在 App 的“绑定 Telegram 机器人”里填写服务器地址和 8 位配对码，然后点“绑定”。首页显示“已连接 @机器人”就完成了。
6. **允许后台运行。** 在 App 的“设置 → 后台运行”里点“允许后台运行”，系统有自启动开关的也要打开，否则锁屏后可能断开。

App 每 15 分钟检查一次，后台服务被系统关掉就自动重新启动。没做第 6 步时，系统可能拦下重启，这时会收到“TeleSIM 已停止运行”的通知，点一下就恢复。想彻底停用，在系统的应用信息里点“强行停止”。

运营商给的卡名或号码不对时，在 App 的“设置 → SIM 卡名称和号码”里改，Telegram 面板会跟着变。改的内容跟着卡走：换卡槽不变，换上别的卡不会沿用，插回来自动恢复。卡换到另一台手机要重新填。

换服务器或机器人时，点“设置”最上面的“Telegram 机器人”，选“重新绑定”。如果首页提示“已在 Telegram 端解除绑定”，也要重新绑定。通话期间不能更改绑定。

## 检查通话声音

1. 首页的“音频桥”应显示“运行中”，“权限通道”应显示已连接。
2. 打一通测试电话，双方轮流说话，确认两边都能听到。
3. 听不到时，在首页打开“通话诊断”，点有问题的一站查看原因，或点右上角的分享按钮导出诊断。

音频桥没有运行时，App 会拒绝从 Telegram 接听，电话继续响铃，不会接起来没有声音。

## 构建和测试

需要 JDK 21 或更新版本、Android SDK Platform 37.2、Build Tools 37.0.0 和 Python 3。macOS 和 Linux 都可以。

```sh
export JAVA_HOME=/path/to/jdk
export ANDROID_SDK_ROOT=/path/to/android-sdk   # 也可以用 ANDROID_HOME

./apps/android/format.sh            # 格式化 Java 和 Kotlin
./apps/android/build.sh             # 输出 apps/android/build/apk/telesim-debug.apk
./apps/android/test.sh              # 先构建，再跑全部单元测试
./apps/android/test.sh relay core   # 只跑这两个套件
```

构建和测试共用输出目录，不要同时运行。

debug 版信任手机里用户安装的 CA 证书，方便连测试服务器；release 版只信任系统证书。两种版本都只用 HTTPS 连接服务器。

构建 release 版要设置签名，输出 `telesim-release.apk`。版本号取自根目录的 `package.json`。

| 环境变量                            | 内容                |
| ----------------------------------- | ------------------- |
| `TELESIM_ANDROID_BUILD_VARIANT`     | `release`           |
| `TELESIM_ANDROID_KEYSTORE`          | keystore 的绝对路径 |
| `TELESIM_ANDROID_KEY_ALIAS`         | 密钥别名            |
| `TELESIM_ANDROID_KEYSTORE_PASSWORD` | keystore 密码       |
| `TELESIM_ANDROID_KEY_PASSWORD`      | 密钥密码            |

覆盖安装必须用同一个签名。keystore 和密码不要提交到仓库。
