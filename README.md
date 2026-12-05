# I (Android)

一款界面极简、功能全面的开源 Android 科学上网（多协议加密代理 / VPN）客户端，基于 **Kotlin + Jetpack Compose (Material 3)** 构建，支持 **Xray-core** 与 **sing-box** 代理内核，通过 `hev-socks5-tunnel` 接入 Android VPN。

---

## 核心特性

- **极简「I」仪表盘**：超大号一键连接圆环开关、连接状态计时、实时上传/下载速率与累计流量统计。
- **全现代代理协议支持**：
  - `VLESS`（支持 TCP / WebSocket / gRPC / XHTTP、TLS / **REALITY**、XTLS Vision）
  - `VMess`（支持标准 v2rayN Base64 与 URI 格式）
  - `Trojan`（支持 TLS / REALITY / WS / gRPC）
  - `Shadowsocks`（支持 SIP002、传统格式与 SS2022 加密）
  - `Hysteria2`（支持 `hy2://` / `hysteria2://`、Salamander 混淆、`mport` 端口跳跃）
  - `WireGuard`、`SOCKS5`、`HTTP(S)` 及自定义 Xray JSON 节点
- **零门槛导入与订阅管理**：
  - 剪贴板一键智能批量导入（支持单条/多行链接、Base64 订阅、Clash YAML `proxies:` 节点提取）
  - 相机实时扫码 & 手机相册图片识别二维码
  - 订阅流量配额与到期时间解析（`Subscription-Userinfo`）、WorkManager 后台定时自动更新
  - 节点生成二维码分享给其他设备
- **真连接测速与智能分流**：
  - 并发真连接 HTTP 204 延迟测速、一键按延迟排序、一键清理超时节点
  - 播放体验记录：手动标记首帧与缓冲，自动统计 VPN 连接中断和下行估算；可按近期带宽、延迟与已记录的缓冲优选节点，连接中不会自动切换
  - 三种模式：`绕过局域网及中国大陆`、`全局代理`、`直连模式`
  - 广告域名屏蔽（`geosite:category-ads-all`）、自定义直连/代理/屏蔽规则、在线更新 `geoip.dat` / `geosite.dat`
  - **分应用代理**：支持「绕过所选应用」或「仅代理所选应用」
- **系统集成与高级网络增强**：
  - 设置页可切换 Xray / sing-box 内核；sing-box 支持 VLESS、VMess、Trojan、Shadowsocks、Hysteria2、SOCKS、HTTP 节点，其他节点和传输请使用 Xray
  - sing-box 当前不接管 FakeDNS 与自定义分流规则；开启这些选项时会在连接前提示切回 Xray
  - Android **下拉快捷开关磁贴（Quick Settings Tile）**
  - 常驻通知栏实时显示网速并支持一键断开
  - 自定义远程/直连 DNS、FakeDNS、IPv6 开关、Mux 多路复用、TLS Fragment 分片防阻断
  - 局域网共享代理（`0.0.0.0:10808/10809`）、纯本地代理模式、实时彩色运行日志与全量配置 JSON 备份恢复

### 订阅导入兼容范围

| 输入 | 当前处理方式 |
| --- | --- |
| 分享链接及 Base64 链接列表 | 导入可识别的 VLESS、VMess、Trojan、Shadowsocks、Hysteria2、WireGuard、MASQUE、SOCKS5 和 HTTP(S) 节点。无法解析的链接按协议计数提示。 |
| Clash / Mihomo YAML | 提取 `proxies:` 中可识别的节点。未导入的节点会计数提示。`proxy-groups:` 和 `rules:` 需在应用内单独配置。 |
| 完整 Xray JSON | 作为自定义配置节点导入。 |

导入提示和运行日志只报告协议与数量，不记录订阅链接中的凭据。

---

## 零基础 3 步使用教程

1. **下载安装 APK**：
   - 打开本仓库右侧 [**Releases**](../../releases)，下载已签名的 **`app-arm64-v8a-release.apk`**（现代主流安卓手机推荐，约 55 MB）或通用版 **`app-universal-release.apk`**，直接在手机上点击安装即可使用。
2. **导入节点或订阅**：
   - 打开 **I**，首页或「节点」页点击 **从剪贴板一键导入**、**扫码导入** 或 **添加订阅链接**。
3. **点击「I」连接**：
   - 回到首页点击中央超大 **`I`** 按钮，首次使用允许系统弹出的 VPN 连接授权请求，即可开始加密代理上网。

---

## 本地编译构建指南

本工程已在 Gradle 中内置 `downloadCoreAssets` 任务，克隆代码后会自动下载 Xray AAR 与 Geo 规则数据库，并从仓库分块重组、校验 sing-box AAR。若要自行重建 sing-box AAR，请按 [`scripts/build-libbox.sh`](scripts/build-libbox.sh) 使用 Go 1.26、Android NDK r28 和 JDK 17+。对应的 sing-box 源码归档位于 [`third_party`](third_party)。

### 环境要求
- JDK 17+
- Android SDK（Platform `android-37.1` 与 Build-Tools `37.0.0`）

### 编译命令

```bash
# 运行全部单元测试（包含协议解析、订阅解析与 Xray 配置生成测试）
./gradlew testDebugUnitTest

# 构建完整 Debug APK（输出位于 app/build/outputs/apk/debug/）
./gradlew assembleDebug
```

### 全局代理播放回归

在「设置 → 播放体验与节点优选」开始记录，打开播放器后返回应用标记首帧、缓冲开始与结束，播放结束时保存。应用自动记录 VPN 连接中断与下行估算；这些数据不等同于 Netflix 的内部缓冲或视频流量，sing-box 的下行估算还包含本应用其他网络流量。使用同一设备、节点和片源，在 Wi-Fi、蜂窝网络及两者切换时比较报告。播放优选只在断开状态下改变选中节点，不会在播放中切换。「分流规则」页可复制带 UTC 时间戳的运行日志；分享前检查个人信息。

---

## 开源许可

原有应用源码基于 [MIT License](LICENSE) 开源。含 sing-box 的 APK 分发遵循 GPLv3 或更新版本以及上游附加声明，详见 [第三方许可说明](THIRD_PARTY_NOTICES.md)。核心组件致谢：
- [XTLS/Xray-core](https://github.com/XTLS/Xray-core)
- [2dust/AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite)
- [SagerNet/sing-box](https://github.com/SagerNet/sing-box)
- [heiher/hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) / [wgtunnel/hevtunnel](https://github.com/wgtunnel/core)
- [Loyalsoldier/v2ray-rules-dat](https://github.com/Loyalsoldier/v2ray-rules-dat)
