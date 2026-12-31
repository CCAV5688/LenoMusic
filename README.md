# 12.31晚上跨年夜更新，修复一些已知bug
# LenoMusic 3.1

简洁的手机音乐播放器，已适配 Android、iPhone 和鸿蒙。打开就是歌单和下载，在歌单页可以直接搜歌、导入歌单或听每日推荐。有问题欢迎在 [Issues](https://github.com/oweninfra/LenoMusic/issues) 反馈。

## 安装

- **Android 10+**：下载 [release/LenoMusic.apk](release/LenoMusic.apk) 或前往 [Releases](https://github.com/oweninfra/LenoMusic/releases) 安装。签名一致才能覆盖安装，卸载会清空本地歌单。
- **iPhone（iOS 16+）**：用 Xcode 打开 [ios/LenoMusic.xcodeproj](ios/LenoMusic.xcodeproj)，选自己的团队和 Bundle ID 后真机运行（暂未提供签名 IPA）。
- **HarmonyOS NEXT 5.0+**：用 DevEco Studio 打开 [harmony](harmony)，配置签名后安装到真机。

## v3.1 更新

在「播放全部」旁或播放页下方点当前模式即可切换，会自动记住上次选择：

- **顺序播放**：播完最后一首停止
- **随机播放**：每轮打乱不重复，上一首按听歌历史回退
- **列表循环**：播完从第一首继续
- **单曲循环**：单曲重播，手动切歌正常切

其他特性：
- 多源搜歌：网易云、酷我、QQ 音乐、酷狗、音乐库并行搜索与筛选，原来源不可用时自动跨源匹配同录音（核对歌名、歌手、时长，保留 Live 等标记）。
- 歌单导入：支持 QQ 音乐、网易云、酷狗、酷我、Apple Music、Spotify、YouTube Music 公开链接，以及 TXT / CSV / M3U / M3U8 / JSON 文件和 `歌手 - 歌名` 逐行粘贴。
- 每日推荐、同步歌词（点击跳转）、长按多选批量删除、离线下载（安卓存 `Music/LenoMusic`，iOS 与鸿蒙存应用内，播放优先读本地）。

## 构建与测试

### Android

配置 JDK、Android SDK Platform 35 与 Build Tools 35.0.0，设好 `JAVA_HOME` 和 `ANDROID_HOME` 后运行：

```powershell
.\build.ps1
# 离线测试（需先启动模拟器）
$env:ANDROID_SERIAL = 'emulator-5554'
.\test\run.ps1
```

产物在 `build/LenoMusic.apk`。

### iPhone

在 Mac（Xcode）下运行 `bash ios/check.sh`，会先跑队列/匹配/歌词/导入测试再编译模拟器包。

### HarmonyOS

进入 `harmony` 目录执行 `ohpm install` 和 `hvigorw assembleHap --mode module -p product=default -p module=entry@default`；离线逻辑测试用 Node.js 24 运行 `node harmony/test/check.mjs`。

## 许可

采用 [Apache-2.0](LICENSE) 协议，仅供个人学习交流，音频版权归各平台与权利人所有。
