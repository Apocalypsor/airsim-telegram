# 第三方声明

本项目改自 [AirSIM](https://github.com/kai-wu-cortex/AirSIM)，许可证见 [LICENSE](LICENSE) 和 [NOTICE](NOTICE)。下面这些组件继续按各自的许可证授权，不受本项目许可证影响。

## 安卓 App

### Android Open Source Project 的彩信代码

`apps/android/src/com/google/android/mms`，按公开 SDK 做过修改。Copyright 2007–2010 Esmertec AG、The Android Open Source Project，[Apache License 2.0](apps/android/res/raw/aosp_mms_license.txt)。许可证全文随 APK 一起发布。

### Material Design 图标

`apps/android/res/drawable/ic_*.xml`，取自 Google 的 [Material Symbols](https://github.com/google/material-design-icons)，转成了安卓矢量图。[Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)。

### AndroidX、Jetpack Compose 和 Kotlin

AndroidX 和 Compose：Copyright The Android Open Source Project。Kotlin、kotlinx.coroutines 和 kotlinx.serialization：Copyright JetBrains s.r.o.。都是 [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)，版本写在 `apps/android/gradle/libs.versions.toml`。

### Backdrop 和 Shapes

<https://github.com/Kyant0/AndroidLiquidGlass>，Copyright 2025 Kyant，[Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)。`apps/android/ui/glass` 里的按压反馈和导航镜片改自它的示例代码。

### Shizuku API 13.1.5

<https://github.com/RikkaApps/Shizuku-API>

```text
MIT License

Copyright (c) 2021 RikkaW

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## 图标

App 和网页的图标是 [Icons8](https://icons8.com) 的 Phone Message（Liquid Glass Color 风格），按署名条款使用。

## 服务端和小程序

npm 依赖列在 `apps/server/package.json` 和 `apps/page/package.json`，版本固定在 `bun.lock`，许可证在各自的包里。

小号来电用的 [NTgCalls](https://github.com/pytgcalls/ntgcalls) 是 [LGPL-3.0](https://www.gnu.org/licenses/lgpl-3.0.html)，以独立的动态库随 Docker 镜像发布，没有修改，可以自行替换 `node_modules` 里的 `ntgcalls.node`。

## 开发用的 skill

`.agents/skills` 里的文件只供写代码的 agent 阅读，不进 App 和服务端。除 `impeccable` 外都来自 [android/skills](https://github.com/android/skills)，`impeccable` 来自 [pbakaus/impeccable](https://github.com/pbakaus/impeccable)，都是 Apache License 2.0，许可证在各自的目录里。
