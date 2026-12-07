# I

开源的 Android 代理 / VPN 客户端。深色玻璃界面，支持多种代理协议，可在 Xray 与 sing-box 内核之间切换。

[![Latest Release](https://img.shields.io/github/v/release/JIULONG110/I)](https://github.com/JIULONG110/I/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/JIULONG110/I/total)](https://github.com/JIULONG110/I/releases)
[![License](https://img.shields.io/github/license/JIULONG110/I)](LICENSE)

## 界面预览

<table>
  <tr>
    <td align="center" valign="top">
      <img src="docs/screenshots/1-home.png" width="220" alt="连接首页"><br>
      <sub>连接首页</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/2-node-picker.png" width="220" alt="选择节点"><br>
      <sub>选择节点</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/3-nodes.png" width="220" alt="节点页"><br>
      <sub>节点</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/4-add-menu.png" width="220" alt="添加节点或订阅"><br>
      <sub>添加节点或订阅</sub>
    </td>
  </tr>
  <tr>
    <td align="center" valign="top">
      <img src="docs/screenshots/5-routing.png" width="220" alt="分流页"><br>
      <sub>分流</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/6-settings.png" width="220" alt="设置页"><br>
      <sub>设置</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/7-notification.png" width="220" alt="通知栏"><br>
      <sub>通知栏</sub>
    </td>
  </tr>
</table>

## 功能特性

### 连接与界面

- 连接首页以点阵地球为连接开关；无声启动文字结束后，地球伴随音效出现。
- 连接后可查看通道状态、连接时长，以及上传 / 下载速率。
- 首页同时展示当前节点、协议和延迟，并可一键「全部测速」。
- 左右滑动切换「连接」「节点」「分流」「设置」四页，底部仅显示页码指示。
- 系统通知栏以胶囊样式显示试管图标、当前节点和实时速率。
- 也可将「I」添加到系统下拉快捷开关，方便一键开关代理。

### 节点与订阅

- 可按节点名称、地址或协议搜索，订阅卡片会显示到期时间和剩余流量。
- 导入方式：从剪贴板导入分享链接、扫描相机二维码、识别图片中的二维码，或添加订阅链接。
- 也可手动添加自定义配置、策略组、链式代理或自定义出站。
- 支持对节点做真连接延迟测速、刷新订阅，以及清理超时节点。
- 兼容常见分享链接与 Base64 链接列表，可从 Clash / Mihomo YAML 的 `proxies:` 中提取可识别节点，也可将完整 Xray JSON 作为自定义配置导入。
- 订阅支持后台定时自动更新。

### 分流与规则

- 三种分流模式：绕过大陆、全局代理、直连，并提供当前规则预览。
- 可按 GeoSite 拦截常见广告域名，并在线更新 GeoIP / GeoSite 规则库。
- 分应用代理：关闭、绕过所选应用，或仅代理所选应用。
- 自定义规则：按域名或 IP / CIDR 强制走代理、强制直连或屏蔽。
- 内置域名分流测试，可查看当前规则的匹配走向。
- 连接后可在分流页查看运行日志。

### 设置与系统集成

设置页提供连接、DNS 和备份等相关选项，主要包括：

- **连接与内核**：可在 sing-box 与 Xray 之间切换；以及断线后自动重连、网络锁、开机自动连接、局域网共享代理、仅本地代理模式（不开 VPN）、启用 IPv6 路由、FakeDNS 加速、Mux 多路复用、TCP Fast Open、TLS Fragment 分片防阻断，并可申请忽略电池优化。
- **连接自检**：检测连接状态，查看出口 IP、所在地、运营商，分别展示 DNS 模块解析与 DNS 出口实测；探测失败只显示无法验证，并可复制不含节点地址与 IP 的诊断摘要。
- **DNS 与本地端口**：可设置境外代理 DNS（支持 IP 以及 DoH / DoT）、国内直连 DNS，以及本地 SOCKS5 / HTTP 端口和 MTU。
- **播放体验与节点优选**：可检查 Netflix 网站是否响应（不代表影片可播放），记录播放过程，并按近期带宽、延迟和已记录的缓冲为节点排序；可选择在连接前自动优选，以及重连失败时尝试一个近期测通的备用节点。这两项默认关闭。
- **配置备份与恢复**：导出或导入包含全部节点、订阅与设置的 JSON 备份。
- **关于软件 I**：查看版本信息，并检查软件更新。

使用 sing-box 内核时，FakeDNS 与自定义分流规则暂不可用；如需这些功能，请改用 Xray。

## 支持的协议

VMess、VLESS、Shadowsocks、Trojan、Hysteria2、WireGuard、MASQUE、SOCKS、HTTP。

仓库说明中还列出了常见的传输与安全方式，例如 WebSocket、gRPC、XHTTP、TLS、REALITY、XTLS Vision，以及 Shadowsocks 2022 和 Hysteria2 的常见参数。

## 下载安装

v1.0.70 沿用 v1.0.69 的签名，现有 Android 用户可在应用内下载并覆盖更新。维护者后续更换签名前请阅读[签名迁移与覆盖安装说明](docs/SIGNING_MIGRATION.md)；旧发布签名材料曾进入公开仓库历史。

1. 打开 [Releases](https://github.com/JIULONG110/I/releases) 页面，下载最新的 APK。
2. 需要 **Android 8.0（API 26）** 或更高版本。
3. 大多数手机请选择 `app-arm64-v8a-release.apk`。如果不确定设备架构，可以使用 `app-universal-release.apk`。另提供 `armeabi-v7a`、`x86_64` 和 `x86` 的 Release 安装包。
4. 请下载文件名带 `release` 的安装包，不必使用 debug 包。
5. 首次安装时，按系统提示允许从此来源安装应用即可。

## 快速上手

1. 打开「节点」页，通过剪贴板、扫码、图片二维码或订阅链接导入节点。
2. 在列表中点选要使用的节点；也可以从首页的当前节点卡片进入「选择节点」。
3. 回到「连接」页，点击顶部的竖向试管开关。首次连接时，请允许系统弹出的 VPN 授权。
4. 按需要在「绕过大陆」「全局代理」「直连」中选择分流模式。

## 常见问题

**安装时提示禁止未知来源？**  
在系统设置中允许从此来源安装即可。本应用通过 GitHub Releases 分发，不经过应用商店。

**为什么会弹出 VPN 连接请求？**  
I 通过 Android 系统 VPN 接口转发流量，需要系统授权后才能连接。这是正常步骤。

**该下载哪个 APK？**  
常见的 64 位手机选择 `app-arm64-v8a-release.apk`。如果不确定，下载 `app-universal-release.apk`。

## 致谢

本应用基于以下开源项目构建：

- [XTLS/Xray-core](https://github.com/XTLS/Xray-core)
- [2dust/AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite)
- [SagerNet/sing-box](https://github.com/SagerNet/sing-box)
- [heiher/hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) / [wgtunnel/hevtunnel](https://github.com/wgtunnel/core)
- [Loyalsoldier/v2ray-rules-dat](https://github.com/Loyalsoldier/v2ray-rules-dat)
- [MetaCubeX/meta-rules-dat](https://github.com/MetaCubeX/meta-rules-dat)

界面使用 Kotlin 与 Jetpack Compose 编写，并通过 `hev-socks5-tunnel` 接入 Android VPN。

## 许可证

应用源码以 [MIT License](LICENSE) 开源。安装包中包含 sing-box，合并后的 APK 分发遵循 GPLv3 或更新版本以及上游附加声明，详见 [第三方许可说明](THIRD_PARTY_NOTICES.md)。
