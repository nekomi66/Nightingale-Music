# Nightingale Music（夜莺音乐）

> 我是 Nekomi。这个仓库是我在 [BitChord](https://github.com/kushagrasinghx/BitChord)（GPL-3.0）上面继续改出来的夜莺音乐——Android、TV、桌面和 Web 共用一套国内多源、歌词、播放缓存与音频 DSP。

它不是一个从零写的项目。上游是 BitChord，我不是把它的名字和版权拿掉重来；版权声明、GPL-3.0 许可证和修改记录都留在 `LICENSE`、`NOTICE.md` 和源文件头部。我做的事，是在这套底座上把国内音源、播放链路和日常使用一点点补齐。

仓库里有 Android 手机端、Android TV、Compose Desktop、Web 播放器和浏览器扩展。国内的音源解析、歌词、播放缓存和音频 DSP 放在公共 Kotlin 模块里。

> [!CAUTION]
> **🔴 重要提示：分发与宣传联系建议（GPL-3.0 合规声明）**
>
> **任何分发和宣传建议先通过 `support@7319520.xyz` 支持邮箱发送，之后再宣传和分发。**
>
> *GPL-3.0 协议合规说明：以上提示仅为维护者的社区协作与礼仪**建议**（非强制前置许可或附加限制），不构成对 [GNU General Public License v3.0](./LICENSE) 第 7 条的任何附加限制，亦不影响任何人依法享有自由使用、研究、修改及再分发本软件的全部权利。*

> [!IMPORTANT]
> **免责声明与版权合规说明（Disclaimer & DMCA Notice）**
> - 本项目仅为开源音频播放技术、音频 DSP 与跨平台客户端架构的学习研究项目，**不托管、不存储、不分发任何受版权保护的音视频或歌词内容**，亦与任何商业音乐平台无关联或授权关系。
> - 请优先配合本地无损曲库、个人自建服务器（Navidrome / OpenSubsonic / WebDAV / SMB）使用；访问任何第三方服务时请遵守当地法律法规与对应平台用户协议，**严禁用于商业用途、批量抓取或二次分发**，请支持正版音乐。
> - Android 客户端首次启动时提供强制法律免责确认弹窗；自动签到默认为**关闭**状态（需用户自行在设置中知情开启），崩溃诊断（Sentry）亦仅在用户同意声明后才会初始化。
> - **权利人通知与移除（DMCA / 侵权投诉）**：如任何版权方或平台认为本仓库包含侵权或不当集成内容，请通过本仓库 GitHub Issues 或 [`SECURITY.md`](./SECURITY.md) 中列明的渠道联系维护者，我们将在核实后第一时间配合移除相关代码或功能。

---

## 现在能做的事

### 国内多源与曲库

- **网易云音乐**：WEAPI / EAPI、游客与 Cookie 登录、扫码登录、Hi-Res / 无损音质回退、歌单与每日推荐。资料库里的“我喜欢的音乐”和账号自建歌单，详情请求有 weapi → 带 Cookie 的 `/api/v6/playlist/detail` → `trackIds` 再查歌曲的回退。
- **酷狗音乐概念版**：账号与设备标识、搜索、取流、歌词、个人歌单和每日听歌 VIP。v3 搜索的嵌套 SQ/HQ Hash、标题 Suffix、v6 的 `album_audio_id` 类型、v5 长音频的时长单位、CDN 的 HTTP-only 主机、个人歌单 `/v4/get_list_all_file_v3` 都已经按实际返回值改过。
- **汽水音乐 / 抖音音乐**：推荐流和 `/luna/search/track` 搜索可以匿名读；扫码登录后可以读取账号歌单。取流优先公开 H5 `/luna/h5/track_v2`，只接受完整、未加密、非试听的流，公开音轨通常为 AAC/M4A，不把试听伪装成无损。
- **Bilibili 音乐**：匿名指纹与 WBI 签名、DASH / FLAC / Dolby 音轨、HTML5 回退、CC 字幕；已保留备用 CDN 并加入 Dolby 设备解码能力门控。
- **Navidrome / OpenSubsonic**：自建音乐服务器浏览与播放。
- **本地与远程文件**：本地媒体库、SMB、WebDAV、本地歌单、离线缓存与下载。

### 播放与音频

- Media3 / ExoPlayer 播放管线，支持 FLAC、ALAC、DSD、Dolby 等格式。
- 缺少平台解码器时用 FFmpeg 软件解码兜底。
- USB DAC 独占输出、比特精确输出（Bit-perfect）与输出设备管理。
- 15 段均衡器、AutoEQ 预设、ReplayGain、响度处理。
- 自动母带处理、声学特征分析、相似曲目与 AutoMix / 无缝过渡。
- 立体声展宽、延迟、混响、合唱、限幅、频谱可视化与变速变调。

### 歌词与界面

- YRC、酷狗 KRC、Enhanced LRC、TTML、Bilibili CC 等逐字歌词。
- 歌词翻译（现在用国内可达的有道接口）、逐字动画、悬浮桌面歌词与蓝牙 AVRCP 歌词。
- Apple Music 风格界面、动态封面、流体背景、迷你播放器与完整播放队列。
- Android Auto、桌面小部件、通知播控与沉浸式锁屏。
- HarmonyOS 4.2 播控中心适配（控制器白名单、封面内嵌、进度与按键同步）。

### 每天的小事：自动签到

- **酷狗概念版**：刷新登录令牌，领取今日听歌 VIP；广告领取有互斥，部分失败不会再把今天记成“已完成”。
- **汽水音乐**：先校验账号会话，再读真实权益和过期时间；不再通过纯 HTTP 尝试 `apply_free_vip`，广告 VIP 需要在汽水 App 内完成。
- **网易云音乐**：每日签到并记录结果。
- 自动签到支持平台开关、互斥执行和失败重试；登录成功后会触发一次检查。

### 诊断与隐私

- Android 客户端已移除 YouTube / Google 登录与播放链路，传输层也会拒绝 Google / YouTube 域名。
- 崩溃诊断使用 Sentry，**默认开启**，可以在设置里关掉；禁用默认 PII、自动会话跟踪与 NDK 上报，发送前会清空 request、user 和 breadcrumbs。
- 运行期会收集未捕获异常；可恢复的播放错误只写诊断日志，恢复耗尽才记录业务告警，自动签到的常规业务失败不再当成 Sentry 错误。第三方 HTTP 5xx 不会被 Sentry 的 OkHttp 拦截器误报。之前那批 `[BugAudit]` 是审计事件，和运行期收集不是一回事。
- 账号 Cookie 与会话信息保存在应用私有加密存储中。
- 内置更新器每次冷启动检查 GitHub Releases，按 ABI 选择手机 APK 并校验大小与
  SHA-256；更新请求会从多个 DoH 线路中自动选择最快可用线路，详见
  [`docs/UPDATE_STRATEGY.md`](./docs/UPDATE_STRATEGY.md)。

---

## 项目结构

| 路径 | 内容 |
| :--- | :--- |
| `app/` | Android 手机端（Kotlin + Compose） |
| `tv/` | Android TV 端 |
| `desktop/` | Compose Desktop 端 |
| `web/` | Web 播放器与浏览器扩展 |
| `shared/` | 数据模型、音源、歌词、播放与网络公共逻辑 |
| `sharedUi/` | 公共 Compose UI 与播放器界面 |
| `native/` | 音频分析、LoopMix、FFmpeg 等原生源码 |
| `models/` | Automix / 音轨分析模型 |
| `docs/` | 构建与功能说明 |

---

## 从源码构建

### 环境要求

- **JDK**：OpenJDK 21（Gradle JVM toolchain 17 / 21）
- **Android SDK**：`compileSdk = 37`、`targetSdk = 36`、`minSdk = 26`
- **Native 工具链**：Android NDK `27.0.12077973`、CMake `3.22.1`
- **Web**：Node.js 22+、pnpm 12+

> Android 构建需要在 `local.properties` 中提供 `sdk.dir` 或设置 `ANDROID_HOME`。缺少 Android SDK 时，Gradle 只构建设备无关的桌面目标。

### 构建命令

```bash
# Android 手机端 + TV（Debug）
./gradlew :app:assembleProdDebug :tv:assembleDebug

# 仅桌面端
./gradlew :desktop:createDistributable -PskipAndroid=true

# Web
cd web
pnpm install --frozen-lockfile
pnpm build
# Arch Linux / Manjaro / EndeavourOS 原生一键安装（从 GitHub Releases 下载 .pkg.tar.zst 后）
sudo pacman -U Nightingale-Music-1.35-linux-x86_64.pkg.tar.zst
```

Release / APK 签名配置见 `keystore.properties.example` 与 `.github/workflows/android.yml`。

---

## 开源许可与上游致谢

本项目采用 **[GNU General Public License v3.0 (GPL-3.0)](./LICENSE)** 发布。

相对上游项目的修改记录、版权保留说明与 GPLv3 修改声明见 [`NOTICE.md`](./NOTICE.md)。这一版改了什么、哪些还没做完，见 [`CHANGELOG.md`](./CHANGELOG.md)。

上游参考项目：

- [BitChord](https://github.com/kushagrasinghx/BitChord) — GPL-3.0（上游底座、设计体系、Media3 / 原生音频基础）
- [NeriPlayer](https://github.com/cwuom/NeriPlayer) — GPL-3.0（网易云 / Bilibili / Navidrome 多源、歌词与同步）
- [BoomingMusic](https://github.com/mardous/BoomingMusic) — GPL-3.0（本地曲库、均衡器、ReplayGain 等）
- [MonsterMusic](https://github.com/ZTFtrue/MonsterMusic) — Apache-2.0（DSP、频谱、变速变调参考）
- [JamesDSP](https://github.com/james34602/JamesDSPManager) — GPL-3.0（专业音效台：双耳交叉馈送、动态低频、立体声展宽与胆机谐波理念参考）
- [Airwindows](https://github.com/airwindows/airwindows) — MIT（至臻母带泛音激励、空气感高频与透明软拐点动态处理理念参考）
- [BS2B](https://bs2b.sourceforge.net/) — MIT（Bauer 双耳声学头影交叉馈送模型参考）
- [Freeverb](https://ccrma.stanford.edu/~jos/pasp/Freeverb.html) — Public Domain（全景声与演唱会厅堂早期反射混响拓扑参考）
- [Auralis](https://github.com/matiaszanolli/Auralis) — Auto-Mastering 与声学特征理念参考
- [MeloX-Third/MeloX-Android](https://github.com/MeloX-Third/MeloX-Android) — 汽水音乐账号 / 权益接口与酷狗每日领取语义参考
- [guowenye/qishui-api](https://github.com/guowenye/qishui-api) — MIT，汽水音乐 PC 接口与 Cookie 登录参考
- [MakcRe/KuGouMusicApi](https://github.com/MakcRe/KuGouMusicApi) — MIT，酷狗概念版签名、扫码登录与每日 VIP 接口参考
- [weixiao888/KuGouLiteVipAutoClaim](https://github.com/weixiao888/KuGouLiteVipAutoClaim) — 酷狗领取结果状态码参考
- [lane128/mygo-music-qishui](https://github.com/lane128/mygo-music-qishui) — 汽水音乐会话 Cookie 与账号校验参考
- [develop202/kgcheckin](https://github.com/develop202/kgcheckin) — 酷狗概念版每日听歌 + 广告 VIP 领取流程与登录令牌周刷新参考
- [Sentry](https://github.com/getsentry/sentry-java) — MIT，崩溃诊断 SDK（默认开启，可在设置关闭）
