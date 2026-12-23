# 夜莺音乐更新策略

本文描述 Android 客户端的内置更新器、发布资产约定和网络策略。实现见
`app/src/main/java/com/music/nightingale/data/AppUpdateChecker.kt` 与
`UpdateDns.kt`。

## 原则

- **来源唯一**：只从官方仓库 `nekomi66/Nightingale-Music` 的 GitHub Releases
  获取更新，不信任第三方镜像或网页下载页。
- **只升不降**：只提示严格高于当前 `VERSION_NAME` 的正式版本；当前版本相同、
  更高或无法解析的 tag 不提示。
- **稳定通道**：使用 `/releases/latest`（GitHub 只返回非草稿、非预发布版本）；
  带 `-beta` / `-rc` 后缀的版本视为预发布，不会覆盖同数字正式版。
- **失败安全**：检查失败不崩溃、不弹错误对话框、不清空之前的可用状态；下一次
  冷启动再次检查。下载失败或校验失败会删除残留 APK。
- **不降低安全性**：只通过 HTTPS 请求 GitHub；不关闭证书校验；不把更新地址交给
  用户可配置的第三方代理。

## 检查时机

1. **每次冷启动必查**：`NightingaleApplication` 建立进程后，在独立 IO 协程中
   清理旧下载缓存并调用 `AppUpdateChecker.check()`。它不和每日签到共用协程，
   不会被酷狗/汽水签到里的长延时阻塞。
2. **并发保护**：`AppUpdateChecker` 用互斥锁串行化检查；同一进程内重复调用不会
   同时发出多个 GitHub 请求。
3. **不做后台常驻轮询**：更新只在 App 启动时检查，不注册后台定时任务，也不在
   每次回到前台时无条件重复请求，避免浪费流量和触发 GitHub API 限流。
4. **检查状态**：`available`、`checking`、`lastCheckError` 三个 StateFlow 可供
   界面或其他入口（例如后续的手动“检查更新”）读取；错误只记录在进程内，不包含
   敏感信息。
5. **限流处理**：GitHub 未认证 API 有频率限制（通常 60 次/小时/IP）。403/429
   会记录为检查失败，本次启动不重试，下一次启动再试；404 表示尚无 Release，
   不视为异常。

## 版本解析与比较

- 云端 tag 形如 `v1.20-nightingale`：去掉开头的 `v`，再忽略发布日期专用的
  `-nightingale` 后缀，得到用于比较和展示的版本 `1.20`。
- `1.10.1-beta2` 这类后缀保留为预发布标记：数字部分相同时，预发布版本低于正式版。
  因此 `1.10.1-beta2` 会收到升级到 `1.10.1`（或 `1.10.1-nightingale`）的提示；
  已经是 `1.10.1` 正式版时不会重复提示。
- 数字部分按点分段比较，缺少的段按 0 处理（例如 `1.10` 等于 `1.10.0`，`1.9` 低于
  `1.10`）。
- 检查到没有新版本时清空 `available`，避免旧提示残留。

## 发布资产命名约定（发布工程必须遵守）

同一 Release 中，手机/平板 APK 使用：

```
Nightingale-Music-arm64-v8a.apk
Nightingale-Music-armeabi-v7a.apk
Nightingale-Music-x86_64.apk
Nightingale-Music-universal.apk
```

TV APK 使用 `Nightingale-Music-TV-android4.4+.apk`，更新器会显式排除所有含
`-TV-` 的资产（以及旧的 `NightingaleTV-` 前缀）。旧命名
`Nightingale-vX.Y.Z_<abi>.apk` 和 `Nightingale-vX.Y.Z.apk` 仍作为兼容格式识别。

## APK 选择算法

1. 只考虑 `state=uploaded`、以 `Nightingale-` 开头、以 `.apk` 结尾的资产。
2. 排除 TV 资产。
3. 按 `Build.SUPPORTED_ABIS` 的顺序匹配 `-_<abi>.apk` 或 `_<abi>.apk`（同一 ABI
   的当前与旧命名都接受）；既支持 `Nightingale-Music-arm64-v8a.apk`，也支持旧
   `Nightingale-v1.9.1_arm64-v8a.apk`。
4. 没有 ABI 匹配时，选择明确标记 `-universal` / `_universal` 的包，或旧格式的
   无 `_ABI` 的 universal 包（`Nightingale-vX.Y.Z.apk`）。
5. 找不到手机 APK 时返回 null，更新对话框改为打开发布页，绝不把 TV 包或错误 ABI
   包交给安装器。
6. 同时保留每个资产在 GitHub 上发布的 `size` 和 `sha256` 摘要，供下载后校验。

## 下载、校验与安装

1. 下载到应用私有缓存的 `updates/`，文件名 `nightingale-<version>.apk`；开始前
   清理旧文件。
2. 支持取消：取消后删除半成品并回到 Idle。
3. 必须满足：HTTP 成功、字节数与 Release 的 `size`（若提供）一致、SHA-256 与
   Release 的 `digest`（若提供）一致。任一失败删除文件并进入 Failed。
4. 交给系统安装器前检查 APK 的 `packageName` 与当前应用一致；不一致删除文件并
   报错。`FileProvider` + `ACTION_INSTALL_PACKAGE` 交给系统完成最终安装确认。
5. 不静默安装，不绕过“未知来源”授权；设备不支持安装时可回退到打开的 Release
   页面手动下载。

## 更新网络与最优 DNS 线路

更新器使用独立的 OkHttpClient（只用于 `api.github.com` 和 Release/资产重定向
域名），不会修改系统 DNS，也不会影响播放、歌词或其他音源的 DNS。流程如下：

1. 为每个主机并行查询多个 DoH 线路：AliDNS（`dns.alidns.com`）、DNSPod
   （`doh.pub`）、Cloudflare（`cloudflare-dns.com`），只接收 JSON `Status=0`
   且 `type=1` 的合法 IPv4 A 记录；单次 DoH 请求有 1.8 秒上限，整体等待预算
   2.2 秒。
2. **选择最优线路**：取最先返回有效结果的健康 DoH 线路作为本次解析结果；失败或
   超时的线路被跳过。若所有 DoH 线路都失败，回退到系统 `Dns.SYSTEM`。
3. **同一线路内再选最快 IP**：对解析出的 IPv4 地址并发做 TCP:443 连接探测（单次
   650 ms 超时，整体探测预算 900 ms），按连接延迟升序返回给 OkHttp，失败/超时
   的地址排在最后；后续地址仍可作为 OkHttp 的连接备选。
4. **缓存**：成功解析结果缓存 10 分钟；过期后重新选择线路。缓存只在当前进程内，
   每次冷启动重新探测。
5. **IPv4 优先**：当前只解析 A 记录，避免部分移动网络 IPv6 不通时拖慢启动。
6. 下载也复用同一套 DNS 客户端；每个主机独立走上述线路选择。

## 发布工程检查清单

- 版本号更新：`build.gradle.kts` 中的 `nightingaleVersionName` 与
  `nightingaleVersionCode` 单调递增；发布版本不加 beta 后缀。
- tag 使用 `v<versionName>-nightingale`；GitHub Release 名称与之匹配。
- 必须上传至少 `arm64-v8a`、`armeabi-v7a`、`x86_64`、`universal` 四个手机 APK，
  以及一个 `-TV-` 命名的 TV APK；所有资产先完成上传再让用户检查更新。
- 发布前在测试设备上验证：`/releases/latest` 返回的版本能被解析、ABI 选择正确、
  SHA-256 校验通过、安装器能完成升级；至少覆盖 arm64 和 x86_64 模拟器。
- 版本发布后观察 GitHub Actions 构建结果；旧版本首次启动即可收到新版本提示。

## 已知边界

- 更新只支持 GitHub Releases；没有 GitHub Release 或仓库被迁移时无法更新。
- GitHub API 未登录时受 IP 限流影响；限流期间只在下次启动重试。
- DoH 线路和 TCP 探测受运营商/网络环境影响；全部失败时使用系统 DNS。
- 本策略不改变 CI 的签名流程：正式 APK 仍由仓库 Secrets 中的密钥签名，客户端
  只验证包名、大小和摘要，不内置公钥做额外签名验证（系统安装器会校验签名与当前
  已安装包一致）。
