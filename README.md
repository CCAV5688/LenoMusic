# LenoMusic

安卓手机音乐播放器，Android 10 及以上可用。目前站正在迭代，有需求的提issues

## 安装

直接下载 [release/LenoMusic.apk](release/LenoMusic.apk) 安装。如果和旧版本签名冲突，先卸载旧版再装。

## 功能

- **多源搜歌**：支持网易云、酷我、QQ 音乐、酷狗、音乐库同时搜索和筛选，能放完整版就放完整版。
- **歌单导入**：贴链接（QQ 音乐、网易云、酷狗、酷我、Apple Music、Spotify、YouTube Music）或直接选 TXT / CSV / M3U / JSON 文件就能导进来，也支持从别的 App 分享过来。
- **每日推荐**：每天从新歌榜和热歌榜里随机抽 20 首，不满意点「换一批」。
- **歌词同步**：播放页点「歌词」或点封面就能看，滚动高亮，点哪句跳哪句。
- **批量管理**：歌单、歌单里的歌、下载记录都支持长按多选，批量删除。
- **离线下载**：歌曲存到手机 `Music/LenoMusic`，播歌时优先读本地文件。

## 自己打包

需要 JDK 和 Android SDK（Platform 35、Build Tools 35.0.0），设好 `JAVA_HOME` 和 `ANDROID_HOME` 后在 PowerShell 里跑：

```powershell
.\build.ps1
```

产物在 `build/LenoMusic.apk`。也可以直接用 Android Studio 打开编译。

## 说明

- 协议：[Apache-2.0](LICENSE)
- 仅供个人学习交流，音频版权归各平台与权利人所有。
