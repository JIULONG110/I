package com.iproxy.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iproxy.app.BuildConfig
import com.iproxy.app.core.update.AppUpdateInfo
import com.iproxy.app.core.update.InstallLaunchResult
import com.iproxy.app.core.util.FormatUtils
import com.iproxy.app.ui.theme.ErrorRed

/**
 * 开屏结束后、或手动触发的软件更新 3D 蓝色实体玻璃弹窗
 */
@Composable
fun AppUpdateDialog(
    updateInfo: AppUpdateInfo,
    isDownloading: Boolean,
    downloadProgress: Float?,
    downloadError: String?,
    hasPendingInstallApk: Boolean,
    signatureMismatch: InstallLaunchResult.SignatureMismatch?,
    onDownloadAndInstall: () -> Unit,
    onRetryInstall: () -> Unit,
    onExportBackup: () -> Unit,
    onSaveApkAndUninstall: () -> Unit,
    onRetryCheck: () -> Unit,
    onDismiss: () -> Unit
) {
    AnimatedVisibility(
        visible = true,
        enter = fadeIn(tween(220)) + scaleIn(initialScale = 0.94f, animationSpec = tween(220))
    ) {
        GlassDialog(
            onDismissRequest = { if (!isDownloading) onDismiss() },
            title = "发现新版本 ${updateInfo.tagName}",
            dismissOnBackPress = !isDownloading,
            dismissOnClickOutside = !isDownloading,
            headerExtra = {
                TubeBrandLogo(size = 34.dp)
            },
            content = {
                Text(
                    text = "v${BuildConfig.VERSION_NAME} → ${updateInfo.tagName}",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color(0xFF4BE8FF),
                    fontWeight = FontWeight.SemiBold
                )

                LiquidGlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 16.dp,
                    particleCount = 18
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp)
                    ) {
                        Text(
                            text = updateInfo.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = ProtoTextPrimary
                        )
                        if (updateInfo.releaseNotes.isNotBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = updateInfo.releaseNotes,
                                style = MaterialTheme.typography.bodySmall,
                                color = ProtoTextMuted
                            )
                        }
                        updateInfo.apkAsset?.let { asset ->
                            Spacer(modifier = Modifier.height(8.dp))
                            val sizeLabel = if (asset.sizeBytes > 0) {
                                " (${FormatUtils.formatBytes(asset.sizeBytes)})"
                            } else ""
                            Text(
                                text = "匹配安装包: ${asset.name}$sizeLabel",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF79D1FF)
                            )
                        } ?: Text(
                            text = "新版安装包正在准备中，请稍后在 App 内重试检查。",
                            style = MaterialTheme.typography.labelSmall,
                            color = ProtoTextMuted
                        )
                    }
                }

                if (isDownloading) {
                    Spacer(modifier = Modifier.height(6.dp))
                    GlassLoadingBar(progress = downloadProgress)
                    Text(
                        text = if (downloadProgress != null) {
                            "正在下载安装包 ${(downloadProgress * 100).toInt()}%..."
                        } else {
                            "正在连接下载服务器..."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = ProtoTextMuted
                    )
                }

                if (signatureMismatch != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(ErrorRed.copy(alpha = 0.14f))
                            .border(1.dp, ErrorRed.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                            .padding(12.dp)
                    ) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.WarningAmber,
                                    contentDescription = null,
                                    tint = ErrorRed,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "签名不一致，无法直接覆盖安装",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = ErrorRed
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "当前签名 (${signatureMismatch.installedCertShort}...) 与新版 (${signatureMismatch.archiveCertShort}...) 不同。" +
                                    "请先复制节点备份，再保存安装包到「下载/I」并卸载旧版重装；升级到统一签名版后，今后更新均可直接覆盖安装。",
                                style = MaterialTheme.typography.bodySmall,
                                color = ProtoTextMuted
                            )
                        }
                    }
                }

                if (!downloadError.isNullOrBlank()) {
                    Text(
                        text = downloadError,
                        style = MaterialTheme.typography.bodySmall,
                        color = ErrorRed
                    )
                }

                if (signatureMismatch != null && hasPendingInstallApk) {
                    GlassSecondaryButton(
                        onClick = onExportBackup,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("1. 复制节点与配置备份到剪贴板")
                    }
                    GlassActionButton(
                        onClick = onSaveApkAndUninstall,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("2. 保存安装包到「下载」并卸载旧版", fontWeight = FontWeight.SemiBold)
                    }
                } else if (hasPendingInstallApk) {
                    GlassActionButton(
                        onClick = onRetryInstall,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("立即安装已下载安装包", fontWeight = FontWeight.SemiBold)
                    }
                } else if (updateInfo.apkAsset != null) {
                    GlassActionButton(
                        onClick = onDownloadAndInstall,
                        enabled = !isDownloading,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (isDownloading) "正在下载..." else "立即下载更新", fontWeight = FontWeight.SemiBold)
                    }
                }
            },
            buttons = {
                if (updateInfo.apkAsset == null) {
                    GlassSecondaryButton(onClick = onRetryCheck, enabled = !isDownloading) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("在 App 内重新检查")
                    }
                }
                GlassGhostButton(
                    onClick = onDismiss,
                    enabled = !isDownloading
                ) {
                    Text("暂不更新")
                }
            }
        )
    }
}
