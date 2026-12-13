# ARCH Hytera Public

ARCH 海能达对讲公开版 Android 源码，当前版本 `1.1.2-HYTERA-PUBLIC`。

## 功能

- 面向海能达 PDC760 等设备的公开版数字对讲客户端。
- 支持 DMR、模拟、网络房间、APRS、联系人、扫描和数字中继通话组。
- 数字中继页面自动加载账号分配的 talkgroups。
- 仅保留海能达公开版 flavor，不包含协会版、海外版或其他私有版本源码。

## 构建

需要 JDK 17 和 Android SDK 34：

```bash
./gradlew clean assembleHyteraInternalRelease
```

输出 APK 位于 `app/build/outputs/apk/hyteraInternal/release/`。

## 发布包

- `releases/1.1.2/ARCH-Hytera-Public-1.1.2.apk`
- `releases/1.1.2/ARCH-Hytera-Public-1.1.2-aligned.apk`

## 许可

GNU GPL v3.0，详见 `LICENSE`。第三方组件遵循各自许可证。
