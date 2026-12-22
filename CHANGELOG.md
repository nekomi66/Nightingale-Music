# 更新日志

## v1.10.1 · 2026-12-22

（铃铛响了一下）

这一版把夜莺音乐从 BitChord 的底座上往前推了一步：国内音源、资料库、自动签到、运行期诊断和正式签名发布都重新理过。下面按“新增 / 修复 / 调整 / 已知边界”记。

### 新增

- **运行期 Sentry 收集**：默认开启，可在设置关闭。自动记录未捕获异常、播放错误和自动签到失败；带组件、错误码和平台标签，5 分钟同 key 去重、每小时最多 20 条；发送前清空 request、user 和 breadcrumbs。
- **正式签名发布**：GitHub Actions 从 Secrets 恢复签名 keystore，构建 Android / TV Release APK；Sentry Gradle 插件上传 ProGuard mapping 与 source bundle。
- **汽水公开音轨回退**：`track_v2` 拿不到完整授权时，尝试公开 H5 `seo_track`；只接受完整、未加密、非试听的流，`spade_a` 非空的候选直接跳过。
- **网易云歌单回退**：资料库中自建歌单和“我喜欢的音乐”支持 weapi → 带 Cookie 的 `/api/v6/playlist/detail` → `trackIds` → `song/detail` 的回退。
- **上游鸣谢入口**：About 页把 BitChord 放回第一位，并加入“上游项目”快捷入口；README 顶部也写清楚了项目的二次开发来源。

### 修复

- **酷狗 / 解析**
  - `/v6/priv_url` 的 `album_audio_id` 改为字符串，不再返回 `20010`。
  - v3 搜索读取嵌套 `SQ.Hash` / `HQ.Hash`，标题合并 `Suffix`，不再丢失 Live / DJ 等版本信息。
  - v5 的 `timeLength` 统一按秒处理，超过一小时的音频不会再被当成几秒。
- **酷狗 / 登录与播放**
  - 搜索、取流和歌单请求前按需刷新登录令牌，不再只在每日签到时刷新。
  - 听歌 + 广告 VIP 领取加互斥，部分广告成功后遇到非 `30002` 错误不再把今天记成“已完成”。
  - CDN 保留 HTTP-only 地址，不再强行升级 HTTPS 导致证书失败。
  - 二维码轮询网络成功后清零错误计数；连续失败会把二维码标记为失效。
- **汽水**
  - 推荐流支持 `entity.track_wrapper.track`，匿名也能读取。
  - 会员过期判断、权益查询失败仍调用 `apply_free_vip`、`1000003` 未登录错误码、试听/加密候选校验已修。
  - CDN 请求头改为 `LunaPC/3.7.0` + `Accept-Encoding: identity`，不再带 Referer / Origin。
- **网易云**
  - 资料库歌单详情增加了回退链路，避免只依赖 weapi 详情。
  - 自动签到失败会进入运行期 Sentry；Sentry 默认开启，可在设置关闭。

### 调整

- Android 客户端移除 YouTube / Google 登录与播放链路，传输层拒绝 Google / YouTube 域名。
- About 页、README、Release 说明和更新日志统一成 Nekomi 的语气。
- 仓库历史整理为单个根提交，`v1.10.1-nightingale` 标签与 `main` 指向同一个提交；旧的分支和标签不再保留。

### 已知边界

- **汽水搜索 / 完整曲库播放**：需要官方客户端的 `x-helios` / `x-medusa` 签名，当前没有合规的纯 Kotlin 实现；H5 回退只覆盖部分公开完整音轨。
- **汽水手机端“看广告领 VIP”**：需要官方广告 SDK 的完成凭证，纯 HTTP 不能伪造；目前只能处理活动免费 VIP 接口。
- **网易云资料库歌单**：回退逻辑已有，但还没有用真实账号做点击验收。
- **Bilibili**：首选 CDN 失败时还没有自动切换备用线路；Dolby 音轨还缺设备解码能力门控。
- **自动签到**：Worker 失败重试、跨平台互斥，以及“关掉开关仍被手动强制执行”的处理还在补。

### 许可与上游

本项目基于 [BitChord](https://github.com/kushagrasinghx/BitChord)（GPL-3.0）二次开发，继续以 GPL-3.0 发布。上游与其他参考项目的署名、版权和修改说明见 [README.md](./README.md) 与 [NOTICE.md](./NOTICE.md)。
