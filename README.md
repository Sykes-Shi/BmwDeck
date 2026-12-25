# BmwDeck

BmwDeck（原 CarDeck-BMW）基于开源项目 [CarDeck](https://github.com/shaonialife/cardeck)，针对宝马 iDrive 7 车机的无线 CarPlay 连接与使用体验进行优化。项目运行在 Android 手机上，通过 CarPlay 将手机应用界面投送至车机。

BmwDeck is an experimental Android project based on [CarDeck](https://github.com/shaonialife/cardeck), optimized for BMW iDrive 7 head units. It builds on the upstream project's wireless CarPlay sender and adds BMW-specific compatibility and interface work.

## 新手入口

- [V70 阶段更新](CHANGELOG.md#v70--中控侧栏与音频诊断) · [首次连接教程](docs/QUICKSTART.md) · [V61 历史发布说明](https://github.com/Sykes-Shi/BmwDeck/releases/tag/v61-compat-source)
- 初次体验可按下方「从源码构建」生成手机端应用。
- GitHub 现提供源码和版本说明。V46、V47 的历史安装包已撤下，仍可查阅 [V47 版本说明](https://github.com/Sykes-Shi/BmwDeck/releases/tag/v47-public-preview)和 [V55 手机界面更新说明](https://github.com/Sykes-Shi/BmwDeck/releases/tag/v55-update-notes)。

## 车机兼容性：社区试用反馈（2026 年 11 月）

- 据抖音群友反馈，iDrive 6（ID6）和 iDrive 8.5 各有成功连接的个例；这不代表同代车机或全部功能均已验证兼容。
- **ID6 补充**：另有一位抖音视频评论区用户反馈，其原车带无线 CarPlay 的 ID6 已实现安卓手机直连。

这些是用户反馈的连接个例；车机固件、手机型号、系统版本及其他功能尚未全面验证，不代表对应代际的所有车型均可用，也不代表原车不带无线 CarPlay 的车机可用。本项目仍主要围绕 iDrive 7 优化，更多车型与手机组合正在探索。欢迎在 [Issues](https://github.com/Sykes-Shi/BmwDeck/issues) 补充配置与测试结果。

手机和车机档案可分别保存各组合的设置。没有对应专属档案时，可在「偏好 → 车机、手机与音频模式」选择「通用适配」。对真我 GT5 配 iDrive 9 这一组合，自动声音模式会检查双方的格式支持。若车机声明支持 AAC 48 kHz 且手机具备相应编码器，就优先尝试该格式。其他组合按实际声明协商，也可手动选择。车机是否持续出声需要在对应车辆上验证。

## 项目状态

当前主分支提供 **V70 中控兼容版**源码（`0.1.13-v70-compat.218`，versionCode 218）。两种构建配置均生成兼容版。连接和音频的专项调整已做单元测试，相关车机和手机组合仍在停车复测。请在停车时完成首次配置。[V61 历史源码](https://github.com/Sykes-Shi/BmwDeck/tree/v61-compat-source) · [免责声明](DISCLAIMER.md)

仪表导航测试版作为独立版本开发，使用不同的应用 ID；其源码见 [cluster-test 分支](https://github.com/Sykes-Shi/BmwDeck/tree/cluster-test)，相关功能仍在实验与验证中。两版应分别安装授权，使用时一次只运行并连接其中一版。

各版本的主要变化见[版本更新记录](CHANGELOG.md)。反馈问题时请注明手机型号、车机系统和 BmwDeck 版本。[GitHub Issues](https://github.com/Sykes-Shi/BmwDeck/issues)

## 主要功能与优化

- 选定已配对车机后，可在手机「偏好 → 车机、手机与音频模式」为每组车机和手机保存声音设置。默认自动协商，也可手动选 PCM 或 AAC，并指定首选格式不可用时是否尝试其他格式。下次连接生效。
- 中控桌面可在小组件、地图和音乐首页、应用列表三页之间切换。手机端的「桌面横屏预览」可查看布局和调整主题。
- 手机连接页显示蓝牙、车机热点、邀请、投屏会话和首帧的进度。再次上车时可查看卡在哪一步。「诊断 → 车端定位观测」显示有效定位的到达时间与更新间隔，地图沿用原定位来源。
- 在「中控地图」选择已安装的地图应用，默认使用百度地图汽车版。「回家」「去公司」继续使用百度地图汽车版中保存的地址。手机上的地图可独立导航。
- 增加旋钮、方向盘及车机快捷键相关的输入处理、诊断和校准功能；具体可用按键取决于车机上报的信号。
- 首页音乐卡、车载播放页和媒体按键可跟随正在播放的应用，也可固定使用同一音乐来源。支持媒体信息与歌词显示，可选择使用在线歌词查询。
- 提供网络连接、声音和输入等诊断信息，便于排查兼容问题。

## 使用条件

- 推荐 Android 14 或更新版本的手机。项目的最低构建版本为 Android 12（API 31），部分功能依赖较新系统。
- 安装并启动 Shizuku，按应用提示授权 BmwDeck。虚拟显示和触控依赖该服务。[Shizuku 启动指南](https://shizuku.rikka.app/)
- 支持无线 CarPlay 的宝马 iDrive 7 车机；实际可用性取决于手机、车机和系统配置。

在线歌词是可选功能。开启后，在需要查询时会向 LRCLIB、网易云音乐公开曲库发送歌名和歌手；专辑与时长用于本地匹配。网络重试选项可在应用中设置。

添加天气小组件后，可在手机上选择城市。搜索时会将输入的城市名发给 Open-Meteo，更新天气时使用所选城市的中心坐标。地名来自 GeoNames，免费天气接口用于非商业用途。[Open-Meteo 使用条款](https://open-meteo.com/en/terms)

## 从源码构建

需要 JDK 17、Android SDK 及 API 34 平台。项目提供 Gradle Wrapper（8.10.2），首次构建需要下载 Gradle 和依赖。

```bash
# macOS / Linux
./gradlew :app:assembleDebug

# Windows
gradlew.bat :app:assembleDebug
```

构建完成后，可将本机生成的 `app/build/outputs/apk/debug/app-debug.apk` 安装到 Android 手机。开发构建的版本名为 `0.1.13-v70-compat.218-dev`，应用 ID 为 `io.github.shaonialife.cardeck.bmwprobe.compat.dev`。首次使用需单独授予 Shizuku 权限，一次只连接其中一个应用。

`release` 构建的应用 ID 为 `io.github.shaonialife.cardeck.bmwprobe.compat`，版本为 `0.1.13-v70-compat.218`（versionCode 218）。Gradle 通过环境变量 `CARDECK_RELEASE_STORE`、`CARDECK_RELEASE_PASSWORD` 读取仓库外的 PKCS12 签名文件与口令，alias 为 `cardeck-bmw`。省略这些配置会生成未签名产物。要覆盖手机上已有的同包名应用，签名须与原安装一致。

## 致谢与许可

本项目基于 [shaonialife/cardeck](https://github.com/shaonialife/cardeck) 开发，源码基线为上游提交 [`09eebb0`](https://github.com/shaonialife/cardeck/commit/09eebb0f2a51c961c101e8fb49134ca7769b2d94)，感谢原作者及贡献者。上游版权声明为 **Copyright (c) 2026 lizhihua**，项目依照 [MIT License](LICENSE) 开源。

日间默认壁纸由图像生成工具制作。

本项目是独立的非官方实验项目，与宝马、Apple 及相关品牌无关联或认证。CarPlay、AirPlay 等名称及商标归各自权利人所有。
