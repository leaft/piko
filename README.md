# Piko · leaft 个人版

本仓库基于 [NihilDigit/piko](https://github.com/NihilDigit/piko)，主要为用 PikPak 备份手机照片和视频的用户改进浏览体验。下方保留上游项目介绍，其中的 Release 链接指向上游版本。

**只想看备份照片？** 在「设置 → 浏览与播放 → 显示的网盘文件夹」中取消勾选无关目录并保存。回到文件页，打开「相册模式」，选择「按日期分组」。如果希望每次启动都看到相册，可在 Android 的「浏览与播放」中开启「启动时打开相册模式」。

## 本分支的主要改动

### 1. 选择要显示的网盘文件夹

- 文件列表、网格和相册共用一套显示范围。默认全部显示，在文件页可临时切换「按我的设置」和「全部文件夹」，无需修改已保存的选择。
- 点箭头展开文件夹，按需加载下一层，滚动到底自动翻页。取消勾选父目录会隐藏整个分支，部分子目录被隐藏时父目录显示半选。
- 设置按账号和文件夹 ID 保存，同名目录可分别选择。相册扫描会跳过隐藏分支。隐藏仅影响浏览，不会删除云端文件，也不限制其他客户端访问。

### 2. 相册模式与日期浏览

- 上游的「瀑布流」在本分支称为「相册模式」。沿用默认包含图片的行为，递归展示当前目录及子目录的媒体。Android 可选择冷启动直接进入相册。
- 保留「分散浏览」，新增「最近存入优先」和「最早存入优先」。排序和日期分组依据网盘存入时间，可能与照片的 EXIF 拍摄时间不同。
- 开启「按日期分组」后，当前日期会固定在顶部，滚到下一组时自动替换。
- 在「设置 → 自定义 → 文件外观 → 缩略图」开启「相册模式使用方形图片」，图片按 1:1 排布，视频保持原布局。该开关按账号保存在本机。

### 3. 本地时间线与增量更新

- 云盘目录首次按时间浏览时，应用自动扫描所选范围并建立本地 SQLite 索引，无需手动滚到最后一张。大目录首次准备可能需要一些时间。
- 索引记录完整排序和日期分组，重启后可直接分页读取。切换显示范围时可复用已扫描的目录，设备时区变化时重新计算日期归属。
- 收到文件变更后，按受影响的目录和内容更新索引。删除当前显示的文件时尽量保留滚动位置，若范围内还有同内容副本，可由副本补位。

在云盘相册顶部下拉，或使用工具栏刷新，可立即触发网盘同步。相册也会跟随应用已有的自动同步更新。同步失败或因文件操作暂缓时可以重试。选择「最近存入优先」并停留在顶部时可直接看到最新存入的照片，向下浏览时会尽量保留当前照片的位置。

### 4. 信息流视频排序与播放

- 在「设置 → 浏览与播放 → 信息流视频排序」保留默认的随机分散，或按存入时间从新到旧、从旧到新。时间模式需先收集当前范围的视频，再按顺序展示，加载较快的后续视频不会抢先出现。
- 开启「信息流默认从头完整播放」后，视频从头播放至片尾。云端视频使用原画流，可能比默认的 30 秒片段消耗更多流量。更改后重新打开信息流生效。
- 调整 Android 横竖屏切换时的视频尺寸和翻页停止后的画面位置，减少画面偏离中心的问题。

### 5. 相册启动与诊断

已有可用索引时减少不必要的准备提示。导出的日志记录索引读取、目录扫描、首屏布局和首张缩略图加载进度，便于排查打开相册时等待过久的问题。

### 6. Android 构建与更新

在 [GitHub Actions 的 Test 工作流](https://github.com/leaft/piko/actions/workflows/test.yml) 手动运行时，关闭桌面端选项即可只生成一个通用 Android 调试 APK。构建会自动递增版本号、使用固定调试签名并校验签名证书。APK 保留 7 天。

同包名、同签名且版本号符合升级要求时可以覆盖安装。较早的临时签名包可能无法直接升级，请勿为覆盖安装而直接卸载，以免丢失本地设置和索引。

---

<p align="right"><b>简体中文</b> | <a href="README.zh-Hant.md">繁體中文</a> | <a href="README.ko.md">한국어</a> | <a href="README.ja.md">日本語</a> | <a href="README.en.md">English</a></p>

<p align="center">
<picture>
<source media="(prefers-color-scheme: dark)" type="image/avif" srcset="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/banner-dark.avif">
<source type="image/avif" srcset="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/banner.avif">
<source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/banner-dark.jpg">
<img src="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/banner.jpg" alt="Piko">
</picture>
</p>

<p align="center">
<b>优雅、易用、高性能的 PikPak 客户端</b><br>
<sub>支持 Android、Windows、macOS、Linux、iOS 与 iPadOS</sub>
</p>

<p align="center">
<a href="https://github.com/NihilDigit/piko/releases/latest"><img alt="Release" src="https://img.shields.io/github/v/release/NihilDigit/piko?style=flat-square&color=306EFF&label=Release&logo=github&logoColor=white"></a>
<a href="https://github.com/NihilDigit/piko/attestations"><img alt="SLSA Build L3" src="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/badges/slsa-l3.svg"></a>
<a href="LICENSE"><img alt="License AGPL-3.0-or-later" src="https://img.shields.io/badge/License-AGPL--3.0-306EFF?style=flat-square&logo=data:image/svg%2bxml;base64,PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAyNCAyNCI+PHBhdGggZmlsbD0id2hpdGUiIGQ9Ik0xIDIxdi0yaDEwVjcuODI1UTEwLjM1IDcuNiA5Ljg3NSA3LjEyNVQ5LjE3NSA2SDZsMyA3cTAgMS4yNS0xLjAyNSAyLjEyNVQ1LjUgMTZxLTEuNDUgMC0yLjQ3NS0uODc1VDIgMTNsMy03SDNWNGg2LjE3NXEuMy0uODc1IDEuMDc1LTEuNDM3VDEyIDJxLjk3NSAwIDEuNzUuNTYzVDE0LjgyNSA0SDIxdjJoLTJsMyA3cTAgMS4yNS0xLjAyNSAyLjEyNVQxOC41IDE2cS0xLjQ1IDAtMi40NzUtLjg3NVQxNSAxM2wzLTdoLTMuMTc1cS0uMjI1LjY1LS43IDEuMTI1VDEzIDcuODI1VjE5aDEwdjJIMVptMTUuNjI1LThoMy43NUwxOC41IDguNjUgMTYuNjI1IDEzWm0tMTMgMGgzLjc1TDUuNSA4LjY1IDMuNjI1IDEzWk0xMiA2cS40MjUgMCAuNzEzLS4yODhUMTMgNXEwLS40MjUtLjI4OC0uNzEzVDEyIDRxLS40MjUgMC0uNzEzLjI4OFQxMSA1cTAgLjQyNS4yODguNzEzVDEyIDZaIi8+PC9zdmc+Cg=="></a>
</p>

<p align="center">Telegram 更新频道 <a href="https://t.me/piko_dev">@piko_dev</a> ｜ <a href="https://t.me/+mTkqVFyYnjszMjA1">交流群</a></p>

<p align="center">
<a href="https://trendshift.io/repositories/263280?utm_source=repository-badge&amp;utm_medium=badge&amp;utm_campaign=badge-repository-263280" target="_blank" rel="noopener noreferrer"><img src="https://trendshift.io/api/badge/repositories/263280" alt="NihilDigit%2Fpiko | Trendshift" width="250" height="55"/></a>
</p>

## 工作区

面向大目录浏览与多任务整理，在桌面端与移动端均保持一致的流畅体验，支持多标签、固定目录与本地文件夹挂载。

<p align="center">
<picture>
<source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/screenshots/hero-dark.jpg">
<img src="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/screenshots/hero.jpg" alt="桌面端与手机端的自适应工作区">
</picture>
</p>

## 浏览方式

利用相册模式和信息流，在海量视频与图片中快速定位感兴趣的内容。

<p align="center">
<picture>
<source media="(prefers-color-scheme: dark)" type="image/avif" srcset="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/screenshots/feed-dark.avif">
<source type="image/avif" srcset="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/screenshots/feed.avif">
<source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/screenshots/feed-dark.jpg">
<img src="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/screenshots/feed.jpg" alt="左侧相册模式浏览与右侧信息流实时播放">
</picture>
</p>

## 链接解析与压缩包

预解析磁力、种子与分享链接，保存前预览挑选或免空间引用；云端压缩包免解压直接浏览。

<p align="center">
<picture>
<source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/screenshots/links-dark.jpg">
<img src="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/screenshots/links.jpg" alt="待保存虚拟目录预览与磁力链接文件树解析面板">
</picture>
</p>

## 文件处理

支持无损截取视频片段、批量规范重命名、跨目录查重与归档释放空间，并基于本地索引提供全盘秒搜与空间分布图。

<p align="center">
<picture>
<source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/screenshots/tools-dark.jpg">
<img src="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/screenshots/tools.jpg" alt="手机端无损片段截取、批量重命名与跨目录查重">
</picture>
</p>

## 自定义

按照你的使用习惯，自由调整文件视图与播放器界面。

<p align="center">
<picture>
<source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/screenshots/customize-dark.jpg">
<img src="https://raw.githubusercontent.com/NihilDigit/piko/main/docs/screenshots/customize.jpg" alt="手机端文件外观自定义与桌面端播放器控件自定义">
</picture>
</p>

## 传输、账号与同步

多连接并发绕开慢节点，优化高延迟与代理线路下的播放和下载；蜗牛模式独立限速，不影响播放。

支持密码与 Google 登录及多账号切换。设置、固定标签与星标通过网盘跨设备同步，压缩包密码与刮削配置支持独立口令加密。

## 安装

前往 [Releases](https://github.com/NihilDigit/piko/releases/latest) 下载。项目源码完全开源，所有安装包均由 GitHub Actions 从源码公开构建，附带 [SLSA Build L3 来源证明](https://github.com/NihilDigit/piko/attestations)，构建过程全程可审计；桌面端与 Android 端均支持应用内更新。

| 平台 | 支持状态 | 系统要求 | 安装包与说明 |
| --- | --- | --- | --- |
| **Android** | 正式支持 | Android 8.0+ | 按架构选择 APK，不确定时选 `universal` |
| **Windows** | 正式支持 | x64 需 Windows 10+，arm64 需 Windows 11+ | `.msi` 安装版或 `.7z` 便携版（Win10 可用 [NanaZip](https://apps.microsoft.com/detail/9n8g7tscl18r) 或 7-Zip 解压） |
| **macOS** | 实验性 | macOS 12+（Apple 芯片） | 首次打开需在「系统设置 → 隐私与安全性」中放行 |
| **Linux** | 实验性 | x64，glibc 2.38+（Ubuntu 24.04、Debian 13、Fedora 39+） | AppImage 添加执行权限后直接运行 |
| **iOS / iPadOS** | 实验性 | iOS 15+ | 未签名 `.ipa`，通过 AltStore、SideStore、Sideloadly 或 TrollStore 侧载 |

## 贡献

- 欢迎提交 Issue 与 PR；小的 Bug 修复、崩溃排查与文档补充可以直接提交 PR。
- **新增较大功能或调整架构前请先提交 Issue**，说明使用场景与拟定方案，确认方向后再实现。
- **使用 LLM 辅助编写代码时，须充分理解新增逻辑，并在真机上完成验证**。
- 提交 PR 前须签署[贡献者协议](CLA.md)，源码构建与提交流程详见 [CONTRIBUTING.md](CONTRIBUTING.md)。

## 许可与致谢

- 源码以 [AGPL-3.0-or-later](LICENSE) 许可证开源；Android 安装包内置以 GPLv3 构建的 mpv 与 FFmpeg。
- PikPak 接口与部分设计思路参考了 [52funny/pikpakcli](https://github.com/52funny/pikpakcli)、[digbug82/PikPak_Enhancement_Master](https://github.com/digbug82/PikPak_Enhancement_Master) 与 [tonyflux/pkp](https://github.com/tonyflux/pkp) 等优秀的社区开源项目。
- 感谢 [open-ani](https://github.com/open-ani) 社区的 [Animeko](https://github.com/open-ani/animeko) 与 [MediaMP](https://github.com/open-ani/mediamp)：Piko 的桌面端播放基于 MediaMP，KMP 媒体应用与开源工程实践也得益于在 Animeko 社区中的协作经历。

## Star History

<a href="https://www.star-history.com/#nihildigit/piko&Date">
<picture>
<source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=nihildigit/piko&type=Date&theme=dark&legend=bottom-right">
<img alt="Star History Chart" src="https://api.star-history.com/svg?repos=nihildigit/piko&type=Date&legend=bottom-right">
</picture>
</a>
