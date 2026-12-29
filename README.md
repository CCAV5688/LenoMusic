# LenoMusic Android

独立的 Android 手机音乐应用，支持 **Android 10（API 29）及以上**。使用纯 Java + Android SDK 构建，无需 Gradle 依赖即可快速编译打包。

## 直接下载安装

仓库已附带最新构建的签名安装包（v3.0）：

- **[release/LenoMusic.apk](release/LenoMusic.apk)**（约 97 KB，Android 10+）

> 如果你之前装过本仓库调试签名构建的旧版，可直接覆盖安装；如提示签名不一致，请先卸载旧版再安装。

## 主要功能

- **5 大音源聚合搜索**：并行搜索 **网易云 / 酷我 / QQ音乐 / 酷狗 / 音乐库**，顶部支持横向滑动筛选标签并实时显示各源结果数。
- **多音源直链与兜底解析**：
  - 酷我：优先使用 `kwplayerhd` 等 4 通道解锁完整曲目（含 FLAC / 320k MP3），并支持 `nxinxz` / `haitangw` 兜底。
  - 网易云：官方直链 + `dm.jfjt.cc`（支持高品/FLAC）+ `haitangw` 兜底。
  - QQ音乐：`musicu` 官方接口 + `vkeys V2` + `smartbox` 搜索；`M800`/`M500`/`C400`/`F000` 及多级兜底解析。
  - 酷狗：`mobilecdn v3` 自动挑选最高免费档 hash + Web 封面合并，`trackercdn` 及多级兜底。
  - 音乐库：HTTPS 优先、HTTP 自动回退。
  - 跨源同版本匹配：单一音源暂无可用链时，自动按歌名 / 歌手 / 时长匹配其他音源完整版；所有直链均做音频魔数校验，自动过滤加密容器和短试听提示音。
  - 在线播放优先 320k MP3（快速起播），下载优先无损 FLAC。
- **多平台歌单导入**：
  - 支持直接粘贴 **QQ 音乐 / 网易云 / 酷狗 / 酷我 / Apple Music / Spotify / YouTube Music** 公开分享链接或分享文案（也支持系统「分享到此应用」）。
  - 支持导入 **CSV / TXT / M3U / M3U8 / JSON** 歌单文件，或按「歌手 - 歌名」每行粘贴一首；导入前可预览并自定义歌单名。
- **每日推荐**：
  - 结合新歌榜与热歌榜每天生成 20 首随机推荐，支持「随机听」与「换一批」。
- **批量管理与删除**：
  - 歌单列表、歌单详情、我的下载均支持长按或点「管理 / 多选」进入多选模式，支持全选 / 取消全选 / 批量移除或批量删除本地文件。
- **同步歌词显示**：
  - 播放页支持「歌曲 / 歌词」切换（点击封面也可切到歌词），支持网易云、QQ 音乐、酷我官方歌词、酷狗、音乐库多源歌词与跨源兜底、自动滚动高亮及点击某句跳转进度。
- **简洁双栏界面（无冗余“发现”页）**：
  - 底部仅保留 **歌单** 和 **下载** 两个标签，带平滑滑动指示胶囊。
  - **歌单**顶部直接提供搜索框与「最近播放」入口；支持新建 / 重命名 / 删除歌单、增删单曲、顺序播放。
  - **下载**页顶部保留搜索入口；音频保存至系统共享目录 `Music/LenoMusic`，播放时优先读取本地已下载文件。
- **流畅动画与性能**：
  - 列表使用完整 `ViewHolder` 复用，搜索筛选与多源增量返回均原地更新不重建列表。
  - 全屏播放页、迷你播放条与底部弹窗常驻，使用硬件加速 `translationY + alpha` 过渡；封面按尺寸降采样缓存。
  - 支持后台播放、音频焦点管理与系统媒体控制通知，播放页显示当前实际命中的音源与格式（如 `网易云 · MP3`）。

## 从源码构建

### 方式一：Windows PowerShell 一键构建（推荐，无需 Gradle）

需要安装 **JDK（含 `javac` / `keytool` / `java`）** 与 **Android SDK（Platform 35、Build Tools 35.0.0）**，设置好 `JAVA_HOME` 和 `ANDROID_HOME` 后运行：

```powershell
.\build.ps1
```

脚本会自动生成并校验 `build/LenoMusic.apk`（首次运行会生成本地调试签名 `.leno-debug.jks`，该文件已在 `.gitignore` 中排除，切勿提交到公开仓库）。

### 方式二：Android Studio

用 Android Studio 打开本目录，配置 Android SDK 35、JDK 17 和 Gradle 8.9 后直接运行 `app` 模块即可。

## 离线测试

启动 Android 模拟器并设置 `ANDROID_SERIAL` 后运行：

```powershell
.\test\run.ps1
```

覆盖多音源元数据解析、去重、跨平台 ID 隔离、歌单顺序持久化及试听/无效响应识别。

## 目录结构

```text
├── app/src/main/
│   ├── AndroidManifest.xml
│   ├── java/io/leno/music/
│   │   ├── MainActivity.java   # 双栏界面、5 源搜索、每日推荐、批量管理与播放页动画
│   │   ├── Playlists.java      # 多平台分享链接与文本/文件歌单导入
│   │   ├── DailyMix.java       # 每日推荐抽样与缓存
│   │   ├── MixArt.java         # 每日推荐黑胶卡片绘制
│   │   ├── Lyrics.java         # 多音源歌词抓取、解码与缓存
│   │   ├── LyricView.java      # 同步歌词列表与点击跳转
│   │   ├── Catalog.java        # 跨源解析、直链与试听校验、网络请求
│   │   ├── Providers.java      # QQ / 酷狗 / 音乐库及多级兜底映射
│   │   ├── Playback.java       # 后台播放服务与 MediaSession 控制
│   │   ├── Library.java        # 歌单异步持久化、历史记录与系统下载管理
│   │   ├── Art.java            # 矢量图标缓存与封面降采样缓存
│   │   ├── Screen.java         # 基础 UI 辅助与底部弹窗动画
│   │   └── Song.java           # 歌曲模型与 JSON 序列化
│   └── res/
├── test/                       # 离线回归测试
├── release/LenoMusic.apk       # 预构建安装包
├── build.ps1                   # 免 Gradle 打包脚本
└── LICENSE                     # Apache-2.0
```

## 说明与许可

- 本项目沿用 **[Apache-2.0](LICENSE)** 协议开源。
- 应用仅按用户操作解析音频直链与下载，不分发音频内容；请遵守各音乐平台服务条款，仅用于个人学习与有权保存的内容。
- 平台接口、地区限制与网络环境可能影响部分曲目的搜索与可用性。
