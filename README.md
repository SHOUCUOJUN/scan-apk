# 纸净扫描

> 把纸质文件变成清晰扫描件：拍照 / 选图 → 自动拉正去阴影 → 保存图片或导出多页 PDF。纯本地运行，免费、无广告、无追踪。

一个用业余时间手搓的安卓小工具，把付费扫描 App 里的核心功能做成独立、干净的单用途应用。

[下载最新版 APK](https://github.com/SHOUCUOJUN/scan-apk/releases/latest) · [所有版本](https://github.com/SHOUCUOJUN/scan-apk/releases) · [反馈问题](https://github.com/SHOUCUOJUN/scan-apk/issues)

## 为什么做这个

市面上的扫描类 App 大多免费版带水印、限制页数，或者塞满广告和会员弹窗。这个工具只做一件事：**把你拍的文件照片处理成干净的扫描件**，不加任何多余东西。

- 完全免费、开源，源码可查
- 无账号、无广告、无第三方统计 SDK
- 断网也能用，所有处理都在手机本地完成

## 功能

**两种处理模式，按需切换：**

- **图像修复**：保留原件样貌，自动拉正、去除阴影 — 适合合同、证件、票据、手写稿
- **OCR 文字重排**：识别图中中文，重新排版打印到干净的 A4 纸面 — 适合纯文字文档、文件资料（识别后可校对再导出）

**通用能力：**

- 拍照扫描，或从相册一次选多张图片批量处理
- 缩略图预览，点击切换查看每一张
- 保存为 JPG 图片到相册（JPEG 质量 92）
- 多张扫描件合并导出为一个多页 PDF，存到手机的「下载 / Download」目录

## 隐私

- 不申请网络权限，无服务器，不上传任何图片或文字
- 无广告、无埋点、无账号体系
- 中文 OCR 使用随包打包的 ML Kit 离线模型，识别过程不联网

## 安装

从 Releases 下载 APK 后直接安装。由于未上架应用商店，首次安装系统可能提示「未知来源」或 Play Protect 风险，属正常现象，选择允许 / 仍要安装即可。

**从旧版覆盖安装无需卸载。** 应用使用正式签名，同签名版本可直接覆盖升级。

> 最低系统版本：Android 7.0（API 24）

## 下载

前往 [Releases 页面](https://github.com/SHOUCUOJUN/scan-apk/releases/latest) 下载最新版，文件名 `scanner.apk`。想校验完整性，可用发布页提供的 SHA-256 值：

```bash
# Windows
certutil -hashfile scanner.apk SHA256
# macOS / Linux
shasum -a 256 scanner.apk
```

## 构建

原生 Android 项目，Kotlin + Gradle（AGP 8.x，Gradle 8.4），JDK 17。

```bash
./gradlew assembleRelease
```

正式签名用的密钥库不在仓库内。自行构建时需在 `app/build.gradle` 的 `signingConfigs.release` 中配置你自己的 keystore，或改用 debug 构建。密钥信息见仓库所有者的本地记录，**切勿把 `.jks` 或密码提交进仓库**。

## 技术栈

- Kotlin + AndroidX / Material Components
- ML Kit 中文文字识别（bundled 离线模型）
- 自研图像几何拉正与透视校正、PDF 合成

## 关于作者

手搓君 — 把付费软件的功能手搓成独立小 app，并记录过程。更多手搓日记可搜「手搓君」。

## 许可证

源码供个人学习交流使用。如需商用或二次分发，请与作者联系。
