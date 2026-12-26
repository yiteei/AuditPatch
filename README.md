# Audit Patch

**English** | [简体中文](README.zh-CN.md)

Audit Patch is a Zygisk Next native module for rooted Android devices. It PLT-hooks `vasprintf` inside `logd` and rewrites SELinux AVC audit lines before they reach memory: root contexts in `scontext=` / `tcontext=` are replaced with `priv_app`, and `avc: denied` lines that mention sensitive root paths are dropped. The goal is to stop apps from learning about the root implementation from the audit log.

[Report an issue](https://github.com/yiteei/AuditPatch/issues)

## Requirements

- ARM64 or x86_64 Android device, Android 8.0 (API 26) or newer.
- KernelSU or Magisk, and a Zygisk provider that exposes the Zygisk Next API v4 table — Zygisk Next v4-0.9.2 or later, or YukiZygisk. Installing from recovery is not supported.
- Do not install more than one root implementation at the same time.

## Installation

1. Make sure a compatible Zygisk provider (Zygisk Next API v4 or YukiZygisk) is installed and enabled.
2. Download the module ZIP from Releases or from the manual **Build AuditPatch** workflow artifact, then install it from the KernelSU / Magisk app. Do not install from recovery.
3. Reboot the device. The module's `service.sh` waits for boot to complete and then restarts `logd` so the hook is injected after `post-fs-data`.

### logd restart

`logd` starts very early in the boot process, before Zygisk can inject native services, so `service.sh` restarts it once boot has finished (`resetprop -w sys.boot_completed 0` followed by `setprop ctl.restart logd`). This is expected: audit lines generated before the restart are not rewritten. `sepolicy.rule` also denies `appdomain` and `app_zygote` access to `cgroup_v2`, so apps cannot inspect the real context through cgroup paths.

## Usage

- There is no UI and no settings. After installing and rebooting, the hook runs automatically.
- To check that the hook is active, look for the `zn-auditpatch` tag in logcat: a successful hook logs `logd PLT hook success`; failures log `logd PLT hook failure, code: ...`.
- What the hook changes, for SELinux audit lines emitted by `logd`:
  - `scontext=` and `tcontext=` values `u:r:su:s0`, `u:r:magisk:s0`, `u:r:ksu:s0` and `u:r:apatch:s0` (with any trailing MLS suffix such as `:c512,c768`) are replaced with `u:r:priv_app:s0:c512,c768`.
  - Any `avc: denied` line that mentions `/data/adb` or `/data/misc/keystore/omk` is dropped entirely.
- Lines without a root context are left untouched, and `vasprintf` callers are unaffected when no rewrite applies.
- Update, disable or uninstall the module through your root manager; a reboot applies the change.

## Building

- Local build: `./gradlew zipRelease zipDebug` (requires JDK 21+, Android SDK 37, NDK 30.0.16248370 and CMake 3.22.1 or newer). The flashable zips are written to `module/release/`, and the APK used for the build is also where the stripped libraries are taken from.
- CI: run the **Build AuditPatch** workflow manually (`workflow_dispatch`) from the Actions tab to produce `Audit-Patch-*-release.zip` and `Audit-Patch-*-debug.zip` artifacts.

## Credits

- Original implementation and module structure: [aviraxp/ZN-AuditPatch](https://github.com/aviraxp/ZN-AuditPatch).
- Background: AOSP change [3725346](https://android-review.googlesource.com/c/platform/system/logging/+/3725346) and the follow-up work in other forks of this module.
- This repository does not ship a license file; follow the upstream project's terms when reusing the code.
