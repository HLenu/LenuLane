<p align="center">
  <img src="app/src/main/res/drawable-nodpi/ic_lenulane_logo.png" width="92" alt="LenuLane Logo" />
</p>

<h1 align="center">LenuLane</h1>

<p align="center">
  <b>轻量 Android 网络加速与工具箱 · 双路径智能分流</b><br/>
  纯 Kotlin + Jetpack Compose · 零原生 <code>.so</code> 依赖 · 雾蓝 <code>#53699A</code> / 浅蓝 <code>#8AA8DC</code> / 冷雾背景 <code>#E9EDF7</code>
</p>

<p align="center">
  <a href="https://github.com/HLenu/LenuLane/releases/latest"><b>下载最新版本 v1.5.0</b></a>
  &nbsp;·&nbsp;
  <a href="https://github.com/HLenu/LenuLane/releases">全部版本</a>
  &nbsp;·&nbsp;
  <a href="LICENSE">GPL-3.0 协议</a>
</p>

---

## 项目简介

**LenuLane**（原名 WattKit）是一款面向 Android 的开源轻量网络加速与实用工具箱。标志由交织的**双 L**构成，对应产品的核心网络模型——**双路径智能分流（Dual-Lane Smart Split）**：

```mermaid
flowchart LR
    A[应用流量] --> B{VpnService 接管}
    B -->|命中加速规则| C[Fake-IP 198.18.0.0/15]
    C --> D[进程内 TUN 引擎]
    D --> E[防污染 DoH + TLS 分片]
    E --> F[目标服务]
    B -->|未命中| G[Wi-Fi / 5G 物理网卡直连]
```

- **加速轨（Accel Lane · `#53699A`）**：仅为命中的域名分配 `198.18.0.0/15` Fake-IP，经进程内防污染 DoH 解析与自适应 TLS SNI 分片转发，绕过浅层 SNI 阻断与 DNS 污染。
- **直连轨（Direct Lane · `#8AA8DC`）**：未命中规则的日常流量保持系统原生直连，不引入额外延迟。
- **无需 Root、无需自定义 CA 证书**；应用流量经 Android 标准 `VpnService` 接口接管。

---

## 核心能力

### 1. 进程内高吞吐 TUN 转发引擎

- **纯 Kotlin 网络内核（`TunPacketEngine`）**：不依赖 Go 运行时或外部 `tun2socks` 子进程，全架构通用，零 `.so` 崩溃风险；R8 + 资源压缩后安装包约 `2.3 MB`。
- **TCP 状态机与背压**：支持 RFC 7323 窗口缩放（单流窗口上限 `512 KB`）、按对端窗口与 MSS 分片发送、按序号/确认号更新窗口、重叠乱序数据重组、仅重传未确认字节、RTO 在累计 ACK 前进时重启、半开连接 15 秒回收、关闭状态等待对端确认 FIN。
- **连接复用正确性**：纯 SYN 会淘汰过期的 TIME_WAIT 条目并按新连接处理，避免浏览器复用临时端口时被陈旧 ACK 卡住 240 秒。
- **空闲与并发控制**：`Os.poll` + `Os.pipe()` 阻塞唤醒、空闲时 CPU 接近零；UDP 收包调度器与会话表容量对齐，上限 64 路，避免第 33 路之后的会话永远收不到回包。
- **双协议本地代理**：同时提供 `127.0.0.1:28282` 的 **SOCKS5 / HTTP CONNECT** 监听，工具页可查看状态并复制地址；端口常量统一为 `LocalProxyServer.DEFAULT_PORT`，绑定在 `start()` 返回前完成，快速重启不会遗留占用端口。

### 2. 防污染 DoH、节点优选与被动 DNS 雷达

- **4 组 DoH 节点 + 一键测速**：腾讯 `1.12.12.12`、阿里 `223.5.5.5`、360 `101.226.4.6`、Cloudflare `1.1.1.1`，支持并发测速并切换最快节点。
- **有界节点竞争**：冷域名查询让首选节点先跑 250 ms，其余节点并行竞争，首个有效答案胜出；节点提前失败立即扩大竞争，整个过程受 6 秒硬上限约束，OkHttp 同时设置 `callTimeout` 防止重试拖过窗口。
- **SmartDNS 缓存与过滤**：512 条 TTL 缓存；过滤私有/保留段与污染网段，合并 CDN Edge 候选池，按 IP 级 EWMA 握手延迟排序；物理 DNS 不可用时每轮通过同一受保护 socket 并发查询两个上游，取首个有效应答。
- **被动 DNS 雷达**：轮询式全表清理改为 15 秒定时执行，不占用 DNS 响应热路径。

### 3. 规则管理与分应用分流

- **22 组内置规则 + 自定义域名规则**：覆盖 Steam、Pixiv、GitHub、Discord、Epic、EA、Ubisoft、Nexus Mods 等，可按规则切换 TLS 分片 / 镜像节点 / DoH 直连 / 自定义上游代理。
- **三种分流范围**：全部应用 / 白名单（仅加速选中应用）/ 黑名单（绕过选中应用）。应用选择器的图标统一缩放到 108 px，避免大量应用时占用数十 MB 位图内存。
- **路由模式**：智能分流（默认）或全局 TUN 接管，可在引擎配置中切换。

### 4. 独立 Steam Guard 令牌

- **硬件级隔离加密**：密钥经 Android Keystore `AES-256-GCM` 保存，与 VPN 开关完全独立。
- **多格式导入与导出**：`.maFile` JSON、`otpauth://totp/...` URI、Base64 `shared_secret` 手动录入，以及批量 JSON 备份。
- **官方校时与交易确认**：通过独立 DoH + TLS 分片链路同步 Valve 官方时钟并持久化偏差；含 `identity_secret` 的账号可生成交易/市场确认 Hash（`conf`）。

### 5. 诊断与 Hosts 工具箱

- **全链路加速雷达**：使用 Android 系统信任链严格校验目标站点的 DoH 解析 IP、TLS 版本与证书主题，避免虚假连通提示。
- **Hosts 核查与生成**：扫描 `/system/etc/hosts` 历史劫持冲突，并可通过当前防污染 DoH 批量生成加速 Hosts 映射文本。
- **本地代理信息**：工具页集中展示 SOCKS5/HTTP 地址、监听状态与复制入口。

---

## 技术规格

| 项目 | 说明 |
| :--- | :--- |
| 最新版本 | **v1.5.0**（`versionCode = 9`） |
| 包名 | `net.steampp.wattkit`（debug 构建带 `.debug` 后缀，可与正式版并存） |
| 系统要求 | Android 7.0+（`minSdk 24`，`compileSdk / targetSdk 34`） |
| 安装包体积 | release `2,449,601` 字节（约 `2.3 MB`，R8 + 资源压缩，零 `.so`、无相机权限）；debug 约 `16.7 MB` |
| 签名 | v1.5.0 release APK 使用与 v1.4.2 相同的本地 **Watt Toolkit Repair Test** 证书（`f45653e0…0767de5`）；debug 构建与 CI 产物使用调试证书 |
| 自动化测试 | 87 项纯 JVM JUnit 4 单元测试：SNI / TLS 分片 / Happy Eyeballs / TUN TCP 状态机与背压 / TIME_WAIT 复用 / DoH 节点竞争 / Fake-IP LRU / 规则索引 / DNS 缓存 / TCP 校验与 WSOPT / TOTP / 备份加密 |
| 视觉设计 | 雾蓝 `#53699A` · 浅蓝 `#8AA8DC` · 冷雾背景 `#E9EDF7` · 悬浮液态玻璃底栏 |

---

## 验证情况

### 自动化

- `./gradlew clean testDebugUnitTest lintRelease assembleDebug assembleRelease` 全量通过。
- **87 项 JVM 测试通过，0 失败**；`lintRelease` 为 0 error / 11 warning（历史启动图标与未使用资源告警，无新增）。
- GitHub Actions 对每个 PR 与 `master` 推送运行相同任务，并把两种 APK 与 JUnit 报告作为 7 天产物上传。
- `zipalign -c` 与 `apksigner verify` 均通过。

### 真机（OPPO PGEM10 / Android 17 API 37）

| 场景 | 实测结果 |
| :--- | :--- |
| 隧道建立 | `tun0 = 10.0.0.2/24`，Fake-IP 网段与网关按预期进入 tun 路由表；持续通知存在 |
| ICMP | `ping 10.0.0.1` 2/2 回包，平均 1.1 ms |
| TUN TCP HTTPS | `github.com` 200（DNS 18 ms / 建连 29 ms / TLS 414 ms / 总 1.94 s）；`store.steampowered.com` 200（约 1 MB，总 3.6–4.6 s）；`www.baidu.com` 直连 0.28 s |
| 全局 TUN | 默认路由切到 `tun0` 后 baidu 0.31 s、github 2.41 s |
| **TIME_WAIT 四元组复用** | 固定源端口 45000 + 固定目标连续 12 次连接，**12/12 全部 200**；修复前第 2 次起会被陈旧 ACK 阻塞 |
| SOCKS5 | 经 `adb forward` 到 28282 后，三个站点均 200 |
| 稳定性 | logcat 无崩溃；DoH 竞争败者被正常取消 |

详见 [PR #7](https://github.com/HLenu/LenuLane/pull/7)。

---

## 本地构建

环境依赖：**JDK 17+** 与 **Android SDK 34**。

```bash
git clone https://github.com/HLenu/LenuLane.git
cd LenuLane
./gradlew clean testDebugUnitTest lintRelease assembleDebug assembleRelease
```

产物路径：

- `app/build/outputs/apk/release/app-release.apk`
- `app/build/outputs/apk/debug/app-debug.apk`

正式签名可通过环境变量提供密钥，也可写入本机 `local.properties`（该文件已被 `.gitignore` 排除）：

```bash
export WATTKIT_STORE_FILE=/path/to/release.keystore
export WATTKIT_STORE_PASSWORD=******
export WATTKIT_KEY_ALIAS=your-alias
export WATTKIT_KEY_PASSWORD=******
```

```properties
wattkit.storeFile=/path/to/release.keystore
wattkit.storePassword=******
wattkit.keyAlias=your-alias
wattkit.keyPassword=******
```

未提供密钥时 release 会回退 debug 签名，因此 GitHub Actions 上的 APK 仅用于验证；发布资产由持有密钥的本地构建产出。

---

## 已知限制

- v1.5.0 release APK 可用本地正式证书直接覆盖 v1.4.2；debug APK 与 CI 产物使用**调试证书**，与正式版签名不同，覆盖安装前需先卸载。
- 超过 32 路并发 UDP 会话的收益来自调度器容量修正与代码推导，尚未在受控网络下做并发压测：测试机没有可用的 UDP 应答服务，NTP 查询在关闭 VPN 后同样无回包。
- 高负载吞吐未做基准对比：测试环境的公网带宽约 100 KB/s，且手机与主机不在同一网段。
- Android 14 模拟器曾记录「启动期系统服务反复重启」；本轮在 Android 17 真机上未复现，也未改动 VPN 生命周期。
- 分应用白名单、SAF、生物识别与双主题的完整目视回归尚未覆盖。

---

## 版本历史

- **[v1.5.0](https://github.com/HLenu/LenuLane/releases/tag/v1.5.0)**：整合 PR #5 的 TUN TCP 状态机与背压修复（握手 ACK 校验、SYN-ACK 重传、半开回收、窗口/MSS 分片、乱序重组、按未确认字节重传、关闭等待确认）；修复 TIME_WAIT 四元组复用、UDP 会话收包饥饿、DoH 串行回退、SmartDNS 物理上游串行、DNS 雷达热路径全表清理、本地代理绑定竞态；限制应用图标内存占用；工具页暴露本地代理地址；CI 上传 APK 与测试报告；新增 7 项回归测试，并完成 Android 17 真机验证；release 使用与 v1.4.2 相同的本地正式证书，可直接覆盖升级。
- **[v1.4.2](https://github.com/HLenu/LenuLane/releases/tag/v1.4.2)**：修复 R8 Full Mode 下 Compose 生命周期反射导致的启动闪退；修复首包读取期间 `SocketTimeoutException` 未捕获导致的进程崩溃；修复 DoH 候选分数并发更新触发 `TimSort` 比较契约异常，并补充回归测试。
- **[v1.4.1](https://github.com/HLenu/LenuLane/releases/tag/v1.4.1)**：启用 R8 与资源压缩，APK 从 `10.45 MB` 降至 `1.40 MB`；新增 Happy Eyeballs 并发建连、活跃会话保护的 Bounded LRU Fake-IP、无锁域名后缀索引；拆分 TUN 引擎四路协程调度器并实现接收窗口背压与零窗口探测；加固 Keystore 解密、DoH 分段锁、DNS 来源校验与 Compose 生命周期收集。
- **[v1.4.0](https://github.com/HLenu/LenuLane/releases/tag/v1.4.0)**：清理 ML Kit / CameraX 与相机权限，APK 瘦身 `52.3%`；支持 RFC 7323 `512 KB` 滑窗与独立 RTO；新增 512 项 SmartDNS 缓存、360 DoH、优选测速、自适应双模式 TLS 分片、IP EWMA 排序与扩展污染过滤；新增分应用分流、自定义规则、`otpauth://` 导入与交易确认 Hash。
- **[v1.2.2](https://github.com/HLenu/LenuLane/releases/tag/v1.2.2)**：品牌焕新为 LenuLane，实装双 L 图标与雾蓝色系，首页新增双路径分流指示条。
- **[v1.2.1](https://github.com/HLenu/LenuLane/releases/tag/v1.2.1)**：`Os.poll` + `Os.pipe()` 消除 `/dev/tun` 空载 CPU 占用与 GC 抖动，修复 `VpnService.protect()` FD 绑定与 DoH 并发去重。
- **[v1.2.0](https://github.com/HLenu/LenuLane/releases/tag/v1.2.0)**：移除 `libtun2socks.so` 子进程，重构为纯 Kotlin 进程内 TUN + Fake-IP + DoH + TLS 分片引擎并解耦 Steam Guard。
- **[v1.0.1](https://github.com/HLenu/LenuLane/releases/tag/v1.0.1)**：加固 SNI 解析与 Keystore 加密存储，接入 CI 与单元测试。
- **[v1.0.0](https://github.com/HLenu/LenuLane/releases/tag/v1.0.0)**：首个正式版本。

---

## 开源许可

本项目基于 [GNU General Public License v3.0](LICENSE) 开源。
