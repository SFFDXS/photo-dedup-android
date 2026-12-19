# 图片查重（Photo Dedup）

> **Ai创作,非官方应用**

一款纯本地运行的安卓相似图片筛选工具：找出手机里重复保存、压缩变糊或内容高度相似的照片，先由你查看大图并勾选确认，再统一移入回收站；可在应用内“回收站”中恢复或彻底删除。

- 包名：`com.aicreation.photodedup`
- 应用名：图片查重
- 最低系统：Android 10（API 29）
- 目标系统：Android 14（API 34）
- 无第三方依赖、无网络权限、不收集任何数据

## 功能

- **全盘扫描相册**：通过 MediaStore 读取本机图片
- **相似图片分组**：综合感知哈希（pHash / dHash / aHash）、颜色直方图和清晰度，把相似照片分到同一组
- **保留建议**：每组自动标出最清晰、分辨率更高、文件更大的图片，标记为“建议保留”
- **可调阈值**：相似度阈值默认 88%，可在 70%–99% 之间拖动调整并即时重新分组
- **人工筛选**：点击图片查看大图（含分组号、图集/相册名和原始文件夹路径）；点击左上角“删除”切换勾选；支持“智能勾选多余项”和“清空勾选”
- **安全移除**：底部“移入回收站”先弹出应用内确认，再调用系统回收站确认框，不会直接永久删除
- **应用内回收站**：控制卡片的“回收站”入口会列出通过本应用移入系统回收站的图片，可单张恢复、单张彻底删除或清空回收站。部分手机（如 OPPO ColorOS）相册的“最近删除”不会显示第三方应用移入的回收站照片，请在本应用的“回收站”里恢复（系统约 30 天后自动清理）
- **本地缓存**：使用 SQLite 缓存图片指纹（媒体 ID + 修改时间 + 文件大小），重新扫描一般几秒完成；首次全量扫描需要几分钟
- **权限说明**：仅申请读取图片所需权限；Android 14 上跟随系统提供“全部允许 / 选择照片和视频 / 不允许”的权限选择

## 安装

前往本仓库的 **[Releases](https://github.com/SFFDXS/photo-dedup-android/releases)** 页面下载最新 `photo-dedup-v1.1.apk`，在手机上安装即可。

> 安装包使用 Android 调试签名；如需长期分发，建议替换为你自己的正式签名。

## 使用方法

1. 打开应用，按提示允许访问照片。
2. 等待扫描完成，结果会按相似组展示，每张卡片显示所属分组、图集和文件夹路径。
3. 点击图片卡片查看大图；点击左上角“删除”勾选要处理的多余项，也可以使用“智能勾选多余项”。
4. 点击底部“移入回收站 (N)”，在应用内确认后，在系统弹窗里点击“允许”。
5. 图片会进入系统回收站，可在控制卡片的“回收站”入口查看、恢复或彻底删除。部分手机相册的“最近删除”不显示第三方应用移入的照片，请以本应用内的“回收站”为准。

## 构建

环境要求：

- Windows + PowerShell
- JDK 17
- Android SDK：Platform 35（`android-35`）和 Build-Tools 35.0.1
- 无需 Gradle，构建脚本直接调用 `aapt2`、`javac`、`d8`、`zipalign`、`apksigner`

```powershell
$env:JAVA_HOME = "C:\Path\To\jdk-17"
$env:ANDROID_HOME = "C:\Path\To\android-sdk"

# 未指定签名时会自动生成 %USERPROFILE%\.android\debug.keystore
.\build_apk.ps1
```

生成文件：`dist\photo-dedup-v1.1.apk`

可选参数：

| 参数 | 说明 | 默认值 |
| --- | --- | --- |
| `-Version` | 版本名 | `1.1` |
| `-VersionCode` | 版本号（整数） | `2` |
| `-JdkPath` | JDK 目录 | `$env:JAVA_HOME` |
| `-AndroidSdkPath` | Android SDK 目录 | `$env:ANDROID_HOME` 或 `$env:ANDROID_SDK_ROOT` |
| `-BuildToolsVersion` | Build-Tools 版本 | `35.0.1` |
| `-KeystorePath` | 签名文件路径 | `%USERPROFILE%\.android\debug.keystore` |
| `-KeystorePass` | 签名库密码 | `android` |
| `-KeystoreAlias` | 密钥别名 | `androiddebugkey` |
| `-KeyPass` | 密钥密码 | `android` |

## 项目结构

```text
.
├─ AndroidManifest.xml            # 清单：包名、权限、Activity
├─ build_apk.ps1                  # Windows 下的一键构建脚本
├─ java/com/aicreation/photodedup/
│  ├─ MainActivity.java           # 界面与交互逻辑（原生 View 构建）
│  ├─ PhotoScanner.java           # MediaStore 查询本机图片
│  ├─ TrashScanner.java           # 查询 MediaStore 回收站中的图片
│  ├─ ImageAnalyzer.java          # 图片解码与多特征分析
│  ├─ Fingerprint.java            # 指纹数据结构
│  ├─ Grouping.java               # 相似度计算与并查集分组
│  └─ FingerprintCache.java       # SQLite 指纹缓存
└─ res/                           # 图标、字符串、主题
```

## 相似度算法简介

每张图片会计算以下几类本地特征：

- **pHash**：32×32 灰度图做 DCT 变换，取低频 8×8 系数比较（权重 0.62）
- **dHash**：相邻像素差分哈希（权重 0.22）
- **aHash**：平均哈希（权重 0.10）
- **颜色直方图**：64 桶颜色分布（权重 0.06）
- **清晰度**：拉普拉斯方差，用于在相似组中推荐最清晰的一张保留

综合得分超过当前阈值（默认 88%）的图片会被归为同一组。阈值越高越严格，越低越容易把相似但不同的图片归到一起。

## 隐私说明

- AndroidManifest 中**没有声明网络权限**，应用不会上传图片或任何信息
- 所有图像分析都在手机本地完成
- 清除应用数据或卸载应用后，本地指纹缓存会被删除

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。