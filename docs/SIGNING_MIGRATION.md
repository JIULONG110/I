# 发布签名迁移（发布前必读）

历史版本把发布密钥放进了公开仓库。即使从当前分支删除，历史提交仍可获取，必须将旧密钥视为已泄露。**不要再把签名文件、口令或生成的 lineage 提交到仓库。**

v1.0.70 经维护者选择沿用旧签名，以便 v1.0.69 用户直接在应用内覆盖更新。该例外仅适用于 v1.0.70；后续版本仍须完成以下密钥迁移。

## 当前发布门槛

- CI 从 GitHub Actions Secrets 读取新签名的 `ANDROID_KEYSTORE_BASE64`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`、`ANDROID_EXPECTED_SIGNER_SHA256`，以及旧签名的 `ANDROID_OLD_KEYSTORE_BASE64`、`ANDROID_OLD_KEYSTORE_PASSWORD`、`ANDROID_OLD_KEY_ALIAS`、`ANDROID_OLD_KEY_PASSWORD` 和 `ANDROID_SIGNING_LINEAGE_BASE64`。Tag 构建还要求 `ANDROID_SIGNING_MIGRATION_APPROVED=true`，并拒绝公开过的旧证书作为新证书；缺任一项时发布失败。构建阶段只接收公开证书指纹，私钥仅在编译完成后的签名步骤读取并清理。普通分支只做未签名 Release 编译检查。指纹是新签名证书的 SHA-256 十六进制摘要，不是密钥口令。
- Tag 发布前，CI 自动在 API 26、28 和 33 模拟器上用 v1.0.69 的 APK 覆盖安装候选版；任一失败都会阻止 Release。API 26 的原位升级仍依赖不安全的旧证书。
- Debug 使用 Android 默认调试签名。GitHub Release 只发布 Release APK。
- 更换密钥前，备份现有密钥到离线安全介质，生成全新的私钥并保存在离线介质或受控签名服务。旧密钥不能作为安全的最终发布密钥。

## 优先保留原位升级

1. 在离线环境准备两套 keystore，设置脚本要求的 `ANDROID_*` 环境变量，运行 `bash scripts/create-signing-lineage.sh` 生成 APK Signature Scheme v3 lineage。CI 会使用 `scripts/sign-release-with-lineage.sh`：API 26–27 的 v2 签名仍用旧证书，API 28 及以上用新证书和 lineage。先核实旧签名、新签名和 lineage 确实匹配，再设置 Secrets。
2. 用已公开的上一版 Release APK 安装到 API 28、29、33、35 的设备，创建节点与设置；随后运行 `bash scripts/verify-signing-upgrade.sh previous.apk candidate.apk` 检查覆盖安装，再逐项核对数据保留、连接、应用内下载与安装。每种 ABI 都要验证签名证书与安装结果。旧版应用的更新预检可能拒绝新证书，无法靠修改新版代码修复；首次迁移需从可信发布页下载新版 APK，并由 Android 系统安装器完成原位覆盖，之后再验证新版的应用内更新。
3. Android 8 / 8.1（API 26–27）不支持 v3 签名轮换。上述双签名方式可保留旧版原位升级，但该系统版本仍信任已公开的旧证书，**无法获得新证书带来的完整安全性**。为这部分用户提供备份后迁移到独立新签名安装包或升级 Android 的指引；不能长期把旧证书当作安全方案。
4. 迁移期间停止自动发布 Tag。完成以上测试后再启用新版签名 Secrets；检查 GitHub Release 产物和应用内更新均使用新证书。删除公开仓库当前分支的旧文件不能撤销历史泄露；必要时另行清理历史及撤销相关凭据。

在把 `ANDROID_SIGNING_MIGRATION_APPROVED` 设为 `true` 前，还要在真机分别验证 Xray / sing-box 的实际 VPN 连接、Wi-Fi 与移动网络互切、系统撤销 VPN 权限、断线重连和网络锁。模拟器 CI 覆盖真实 TUN 建立、双向内核切换和失败回滚，但不能替代蜂窝网络与厂商后台限制测试。

旧版应用可能仍接受旧密钥签发的更新，这个风险无法通过只修改新版代码消除。应通过可信发布渠道告知用户迁移方式。
