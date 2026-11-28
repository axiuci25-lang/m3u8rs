# Android 构建环境（aarch64 proot / Ubuntu 24.04）

在 Android 手机上的 Ubuntu 24.04 proot 容器里（无 root、aarch64、8 核、可用内存约 2 GB、磁盘 50 GB），
用纯命令行构建 `targetSdk 36` 的 JetBrains Compose Multiplatform + Miuix Android APK。
本文件记录**实测可用**的一套版本组合、配置片段、目录布局与踩过的坑。

结论：**可以构建**。clean + 冷依赖（无 build-cache）全量 `:app:assembleDebug` 耗时 **16m22s（985 s）**，
增量构建 **42 s**，产物 `app-debug.apk` 约 **11.5 MiB**，`aapt2 dump badging` 校验 compileSdk=36 / minSdk=26 / targetSdk=36 正确。

---

## 1. 版本组合（已实测）

| 组件 | 版本 | 说明 |
| --- | --- | --- |
| JDK | 17.0.21.1（`/usr/lib/jvm/java-17-openjdk-arm64`） | AGP 8.13 要求 JDK 17+；本机自带 |
| Gradle | **8.14.3**（bin 发行版） | AGP 8.13.x 要求 Gradle ≥ 8.13，取 8.14.3 稳定版 |
| AGP | **8.13.2** | aliyun google 镜像上 8.13 线最新稳定版（8.14 尚未发布） |
| Kotlin | **2.3.20** | Miuix 0.8.8 的 pom 直接依赖 kotlin-stdlib 2.3.20 |
| Compose Multiplatform | **1.10.3** | Miuix 0.8.8 的 pom 直接依赖 compose foundation 1.10.3 |
| Miuix | `top.yukonga.miuix.kmp:miuix-android:0.8.8` | maven central（走 aliyun public 镜像） |
| compileSdk / targetSdk / minSdk | 36 / 36 / 26 | Android 16 platform（`Platform.Version=16`，`AndroidVersion.ApiLevel=36`） |
| build-tools | 36.0.0 | aapt2 版本字符串 `2.20-13193326` |
| NDK | r27c（27.2.12479018） | 已解压备用；本次验证工程未使用（无 native/abiFilters） |

**为什么是这套**：一句话结论 —— 版本不是「各取最新」，而是被 Miuix 0.8.8 的 pom 钉死的：它同时要求
`org.jetbrains.compose.foundation:1.10.3` 与 `org.jetbrains.kotlin:kotlin-stdlib:2.3.20`，而 Kotlin 2.3.20 的
Compose 编译器插件与 CMP 1.10.3 是配套发布的一组；AGP 只要能跟上 Gradle 8.14 且接受 JDK 17 即可，
8.13.2 是本地镜像上最新的稳定版（8.13 线比 8.9 线对 Kotlin 2.3 的 `jvmTarget`/KMP 元数据支持更好）。

---

## 2. 完整可复制的关键配置

### 2.1 settings.gradle.kts

```kotlin
pluginManagement {
    repositories {
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/public")
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/public")
        maven("https://repo1.maven.org/maven2")
    }
}

rootProject.name = "buildenv"
include(":app")
```

> `google()` / `mavenCentral()` 一律换成 aliyun 镜像：`dl.google.com` 在本机不可达；`repo1.maven.org` 直连可用，作为兜底。

### 2.2 根 build.gradle.kts（插件版本集中声明）

```kotlin
plugins {
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.3.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.20" apply false
    id("org.jetbrains.compose") version "1.10.3" apply false
}
```

### 2.3 app/build.gradle.kts

```kotlin
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

android {
    namespace = "ru.yourok.m3u8rs.test"
    compileSdk = 36
    buildToolsVersion = "36.0.0"          // 显式钉住，避免 AGP 去下载别的版本

    defaultConfig {
        applicationId = "ru.yourok.m3u8rs.test"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    buildFeatures { compose = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(compose.runtime)
    implementation(compose.foundation)
    implementation(compose.ui)
    implementation(compose.material3)
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("top.yukonga.miuix.kmp:miuix-android:0.8.8")
}
```

### 2.4 gradle.properties（低内存 + aapt2 桥接，**关键**）

```properties
org.gradle.jvmargs=-Xmx1200m -XX:MaxMetaspaceSize=512m -Dfile.encoding=UTF-8
org.gradle.parallel=false
org.gradle.daemon=false
org.gradle.caching=true
org.gradle.configureondemand=false
android.useAndroidX=true
android.nonTransitiveRClass=true
kotlin.incremental=false
kotlin.daemon.jvmargs=-Xmx768m

# aarch64 主机上的 x86_64 aapt2 桥（见第 5 节「坑 1」）
android.aapt2FromMavenOverride=/root/android-tools/aapt2
```

### 2.5 local.properties

```properties
sdk.dir=/root/android-sdk
```

---

## 3. SDK 目录布局与来源

```
/root/android-sdk/
├── platforms/android-36/        # android.jar + build.prop(ro.build.version.sdk=36)
│                                #   ← /root/dl/platform-36_r02.zip
│                                #   https://mirrors.cloud.tencent.com/AndroidSDK/platform-36_r02.zip
├── build-tools/36.0.0/          # aapt2 2.20-13193326 / d8 / apksigner / zipalign
│                                #   ← /root/dl/build-tools_r36_linux.zip（腾讯镜像同名文件）
├── platform-tools/              # adb / fastboot
│                                #   ← https://mirrors.cloud.tencent.com/AndroidSDK/platform-tools-latest-linux.zip
└── ndk/                         # r27c, Pkg.Revision=27.2.12479018
                                 #   ← https://mirrors.cloud.tencent.com/AndroidSDK/ndk.zip（顶层 android-ndk-r27c/）
```

**没有用 `sdkmanager`**（不可达 / 会去 dl.google.com），全部手工解压组 SDK。

归位脚本（腾讯镜像的 platform / build-tools 压缩包顶层目录名都是错乱的 `android-16`，必须手工归位）：

```bash
SDK=/root/android-sdk; cd $SDK
# platform: platforms/* -> platforms/android-36/*
mkdir -p platforms/android-36
for f in platforms/*; do case "$f" in platforms/android-36) ;; *) mv "$f" platforms/android-36/ ;; esac; done
# build-tools: android-16 -> build-tools/36.0.0
mkdir -p build-tools/36.0.0
for f in android-16/*; do mv "$f" build-tools/36.0.0/; done; rmdir android-16
# platform-tools
unzip -q -o /root/dl/platform-tools-latest-linux.zip
chmod +x platform-tools/* build-tools/36.0.0/*
```

Gradle 发行版：`https://services.gradle.org/distributions/gradle-8.14.3-bin.zip`（可达，137 MB），
解压到 `/root/gradle/gradle-8.14.3/`。工程里生成了 `gradlew`，其 `gradle-wrapper.properties` 的
`distributionUrl` 指向本地 zip：`file:/root/gradle/gradle-8.14.3-bin.zip`（由已解压的
`/root/gradle/gradle-8.14.3/` 重打包，zip 顶层目录即 `gradle-8.14.3/`），避免重复下载 137 MB。

---

## 4. 成功构建的命令与耗时

```bash
cd /root/workspace/m3u8rs/build-env
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64
export ANDROID_HOME=/root/android-sdk
./gradlew :app:assembleDebug --no-daemon --console=plain
```

| 场景 | 耗时 |
| --- | --- |
| 首次（下载全部依赖 + 清 build-cache 冷构建） | **985 s / 16m22s**，37 个 task 全部执行 |
| 增量（改一个 .kt 文件后） | 42 s，8 executed / 29 up-to-date |
| 增量 + 真实内容变更（`compileDebugKotlin` + `packageDebug` 真跑，走 qemu aapt2 打包） | 77 s，4 executed / 33 up-to-date |
| `./gradlew --version`（wrapper 已在 dists 缓存） | 3.2 s |

产物：

```
/root/workspace/m3u8rs/build-env/app/build/outputs/apk/debug/app-debug.apk
12,025,149 字节（11.5 MiB）
```

自检：

```bash
export QEMU_LD_PREFIX=/opt/x86_64-root
qemu-x86_64-static /root/android-sdk/build-tools/36.0.0/aapt2 dump badging app-debug.apk | head -3
# package: name='ru.yourok.m3u8rs.test' ... compileSdkVersion='36'
# minSdkVersion:'26'
# targetSdkVersion:'36'
$JAVA_HOME/bin/java -jar /root/android-sdk/build-tools/36.0.0/lib/apksigner.jar verify --print-certs app-debug.apk
# Signer #1 certificate DN: C=US, O=Android, CN=Android Debug
```

`assembleRelease` 未验证签名（debug 已足够证明工具链可用；release 需要 `signingConfig`）。

---

## 5. 已知坑（按踩坑顺序）

### 坑 1（最硬）：build-tools 只有 x86_64 二进制，aarch64 主机执行不了 aapt2
- 现象：`/root/android-sdk/build-tools/36.0.0/aapt2: cannot execute binary file: Exec format error`。
  用 Python 读 ELF 头确认 `aapt2 / aapt / zipalign / aidl` 的 `e_machine = 0x3e (x86_64)`；
  maven 上 `com.android.tools.build:aapt2:8.13.2-14304508-linux.jar` 内部的 aapt2 **也是 x86_64**，
  且 aliyun 镜像没有 `linux-aarch64` 分类器（404）。
- 解决：用 qemu-user 跑 x86_64 aapt2，并用 AGP 的 `android.aapt2FromMavenOverride` 指过去。

```bash
apt-get install -y qemu-user-static      # 提供 /usr/bin/qemu-x86_64-static

# aapt2 需要 x86_64 的 loader + libgcc：从 aliyun ubuntu pool 直接取 deb 解包（proot 无 root 也能做）
mkdir -p /root/dl/amd64 && cd /root/dl/amd64
curl -O https://mirrors.aliyun.com/ubuntu/pool/main/g/glibc/libc6_2.39-0ubuntu8.12_amd64.deb
curl -O https://mirrors.aliyun.com/ubuntu/pool/main/g/gcc-14/libgcc-s1_14.2.0-4ubuntu2~24.04.1_amd64.deb
mkdir -p /opt/x86_64-root
for d in *.deb; do dpkg-deb -x "$d" /opt/x86_64-root; done
cd /opt/x86_64-root && ln -sfn usr/lib lib && ln -sfn usr/lib64 lib64   # Debian merged-/usr 必须有这两个链接
```

```bash
# /root/android-tools/aapt2（文件名必须叫 aapt2，见坑 2）
#!/bin/bash
export QEMU_LD_PREFIX=/opt/x86_64-root
exec /usr/bin/qemu-x86_64-static /root/android-sdk/build-tools/36.0.0/aapt2 "$@"
```

然后 `gradle.properties` 加 `android.aapt2FromMavenOverride=/root/android-tools/aapt2`。
aapt2 的 `daemon` 模式在 qemu 下也能工作（`echo "" | aapt2 daemon` 返回 `Ready`），AGP 会正常复用。
单次 `aapt2 version` 约 150 ms，资源编译在本工程规模下完全可接受。

### 坑 2：自定义 aapt2 路径必须叫 `aapt2`
- 现象：`IllegalStateException: Custom AAPT2 location does not point to an AAPT2 executable: .../aapt2-wrapper`。
- AGP 会校验文件名（以及可执行位），所以 wrapper 脚本必须命名为 `aapt2`，不能叫 `aapt2-wrapper`。

### 坑 3：腾讯镜像的 zip 顶层目录名错乱
- `platform-36_r02.zip` 解压出 `platforms/android.jar`、`build.prop` 等**直接散落在 platforms/ 下**，
  `build-tools_r36_linux.zip` 顶层目录叫 `android-16`（内容是 build-tools 36.0.0）。
- 交付前必须按第 3 节的脚本归位到 `platforms/android-36/` 与 `build-tools/36.0.0/`，
  否则 AGP 会报 `Failed to find target with hash string 'android-36'`。
- 校验 platform 版本别只看目录名：`cat platforms/android-36/build.prop` 应有 `ro.build.version.sdk=36`，
  `source.properties` 应有 `AndroidVersion.ApiLevel=36`（`Pkg.Desc` 里的 "Platform 16" 是 Android 16 的代号，不是 API 16）。

### 坑 4：`dl.google.com` 不可达
- `google()` 仓库、`sdkmanager`、`dl.google.com/dl/android/maven2` 全部不通。
- 全链路只用：aliyun `google`/`public`/`gradle-plugin` 三个镜像 + `repo1.maven.org` 兜底 + 腾讯 AndroidSDK 镜像。

### 坑 5：Miuix 的 `MiuixTheme` 命名参数不是 `colorScheme`
- 现象：`e: No parameter with name 'colorScheme' found.` / `No value passed for parameter 'controller'`。
- Miuix 0.8.8 有两个重载：`MiuixTheme(controller: ThemeController, ...)` 与 `MiuixTheme(colors: Colors, ...)`，
  默认重载选中的是 controller 版。改用**位置参数**让类型决定重载：

```kotlin
MiuixTheme(lightColorScheme()) {
    // Miuix 组件，例如 top.yukonga.miuix.kmp.basic.Text / .Switch
}
```

### 坑 6：`--no-daemon` 仍会 fork 一个 single-use daemon
- 日志里 `To honour the JVM settings for this build a single-use Daemon process will be forked` 属正常现象，
  不是配置失效（`org.gradle.daemon=false` + 自定义 jvmargs 时 Gradle 必须另起进程）。

### 坑 7：内存与 IO
- 可用内存约 2 GB：`-Xmx1200m` + `MaxMetaspaceSize=512m` + `parallel=false` 可稳定构建；
  想再快点可把 `org.gradle.workers.max=2` 加上，但收益不明显。
- `kotlin.incremental=false`：proot 下文件系统 IO 慢、chmod/时间戳语义弱，增量缓存反而经常失效，关掉更稳。
- 依赖缓存全在 `~/.gradle/caches`（首次约 600 MB+），依赖齐备后加 `--offline` 可跳过全部网络探测。

### 坑 8：proot 里不能直接用 Android bionic 二进制
- `/system/bin/linker64` 存在但 `/apex` 不可读，Termux 那种 bionic 版 aapt2 在 proot 下跑不起来；
  所以走 qemu-user + glibc 方案，而不是「拿个 arm64 的 aapt2」。

---

## 6. 验证工程

`/root/workspace/m3u8rs/build-env/` 是一个最小可构建工程（applicationId `ru.yourok.m3u8rs.test`）：

```
build-env/
├── gradlew, gradle/wrapper/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
├── local.properties
└── app/
    ├── build.gradle.kts
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/ru/yourok/m3u8rs/test/MainActivity.kt   # MiuixTheme + Text + Switch
        └── res/values/{strings,themes}.xml
```

`MainActivity` 里用了 `MiuixTheme(lightColorScheme())` + `top.yukonga.miuix.kmp.basic.Text` + `Switch`，
证明 Miuix 0.8.8 在 Kotlin 2.3.20 / CMP 1.10.3 / compileSdk 36 下可编译、可打包。

---

## 7. 环境漂移注意事项（实测踩到）

`/root/dl` 是临时目录，**会被清理**（本机实测：SDK 解压完成后不久整个 `/root/dl` 消失）。所以：

- 已下载的 zip 不要当作长期依赖：SDK 只保留解压结果 `/root/android-sdk/`；重装时按第 3 节的腾讯镜像 URL 重新 `curl`。
- gradle 发行版 zip 放在 `/root/gradle/gradle-8.14.3-bin.zip`，由解压目录重打包而来，随时可重建：

```bash
cd /root/gradle && rm -f gradle-8.14.3-bin.zip && zip -1 -qr gradle-8.14.3-bin.zip gradle-8.14.3
```

- 若 `distributionUrl` 指向的 zip 丢失，`./gradlew` 报
  `java.io.FileNotFoundException: /root/....zip (No such file or directory)`；直接改回官方地址也能用：
  `distributionUrl=https\://services.gradle.org/distributions/gradle-8.14.3-bin.zip`（本机可达）。
- `/opt/x86_64-root`（amd64 glibc）与 `/root/android-tools/aapt2` 是构建的硬依赖，不要删；它们很小（约 60 MB）。
- 已解压的 dist 缓存在 `/root/.gradle/wrapper/dists/...`，`./gradlew --version` 稳定 3 s 左右。

