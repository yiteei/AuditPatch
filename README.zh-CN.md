# Audit Patch

[English](README.md) | **简体中文**

Audit Patch 是一个面向已 root Android 设备的 Zygisk Next 原生模块。它通过 PLT hook 拦截 `logd` 里的 `vasprintf`，在 SELinux AVC 审计日志进入内存之前改写内容：把 `scontext=` / `tcontext=` 中的 root 上下文替换为 `priv_app`，并丢弃提到敏感 root 路径的 `avc: denied` 行，防止应用从审计日志里发现 root 实现。

[反馈问题](https://github.com/yiteei/AuditPatch/issues)

## 使用要求

- ARM64 或 x86_64 的 Android 设备，Android 8.0（API 26）及以上。
- 已安装 KernelSU 或 Magisk，并且 Zygisk 实现暴露 Zygisk Next API v4 接口表：Zygisk Next v4-0.9.2 及以上，或 YukiZygisk。不支持从 recovery 安装。
- 不要同时安装多种 root 方案。

## 安装

1. 确认已安装并启用兼容的 Zygisk 实现（Zygisk Next API v4 或 YukiZygisk）。
2. 从 Releases 或手动运行的 **Build AuditPatch** 工作流产物下载模块 ZIP，在 KernelSU / Magisk 应用内安装，不要从 recovery 安装。
3. 重启设备。模块的 `service.sh` 会在开机完成后重启 `logd`，让 hook 在 `post-fs-data` 之后注入。

### logd 重启

`logd` 在开机很早阶段就会启动，此时 Zygisk 还不能注入原生服务，所以 `service.sh` 会在开机完成后重启它（`resetprop -w sys.boot_completed 0`，随后执行 `setprop ctl.restart logd`）。这是预期行为：重启之前产生的审计行不会被改写。`sepolicy.rule` 另外拒绝了 `appdomain` 与 `app_zygote` 访问 `cgroup_v2`，避免应用通过 cgroup 路径查看真实上下文。

## 使用

- 没有界面也没有设置项，安装并重启后自动生效。
- 要确认 hook 是否生效，在 logcat 中查看 `zn-auditpatch` 标签：成功会输出 `logd PLT hook success`，失败会输出 `logd PLT hook failure, code: ...`。
- 对 `logd` 输出的 SELinux 审计行，hook 会做以下改动：
  - `scontext=` 与 `tcontext=` 中的 `u:r:su:s0`、`u:r:magisk:s0`、`u:r:ksu:s0`、`u:r:apatch:s0`（连同其后的 MLS 后缀，如 `:c512,c768`）会被替换为 `u:r:priv_app:s0:c512,c768`。
  - 同时包含 `avc:`、`denied` 且提到 `/data/adb` 或 `/data/misc/keystore/omk` 的整行会被置空丢弃。
- 不含 root 上下文的其他行保持不变，`vasprintf` 的调用方在无需改写时也不受影响。
- 更新、停用或卸载请在 root 管理器中操作，重启后生效。

## 构建

- 本地构建：`./gradlew zipRelease zipDebug`（需要 JDK 21 及以上、Android SDK 37、NDK 30.0.16248370 以及 CMake 3.22.1 或更新版本）。可刷入的 ZIP 会输出到 `module/release/`，其中的原生库取自构建产出的 APK。
- CI：在 Actions 页面手动触发 **Build AuditPatch** 工作流（`workflow_dispatch`），即可得到 `Audit-Patch-*-release.zip` 与 `Audit-Patch-*-debug.zip` 产物。

## 致谢

- 原始实现与模块结构： [aviraxp/ZN-AuditPatch](https://github.com/aviraxp/ZN-AuditPatch)。
- 背景参考：AOSP 变更 [3725346](https://android-review.googlesource.com/c/platform/system/logging/+/3725346) 以及其他 fork 中的相关改动。
- 本仓库未附带许可证文件，复用代码时请遵循上游项目的条款。
