# nettest
# 网络测试 (NetTest)

<p align="center">
  <b>面向 Android 设备的移动网络基带监测与测试工具（甘城猫猫主题定制版）</b><br/>
  直读高通 / 联发科 / 三星基带底层数据 · 全载波 CA 矩阵 · 信令解码 · 原生灵动岛 · 锁频控制
</p>

<p align="center">
  <a href="https://github.com/DYSBRT/nettest/releases/latest">
    <img src="https://img.shields.io/github/v/release/DYSBRT/nettest?label=最新版本&color=5B6CF9" alt="Latest Release"/>
  </a>
  <img src="https://img.shields.io/badge/Android-9.0%2B%20(API%2028%2B)-3DDC84?logo=android&logoColor=white" alt="Android 9+"/>
  <img src="https://img.shields.io/badge/ABI-arm64--v8a%20%7C%20armeabi--v7a-blue" alt="ABI"/>
</p>

---

## ✨ 核心功能

### 1. 底层基带直读与全维度射频监测
- **支持制式**：NR-SA / NR-NSA（EN-DC）/ LTE / WCDMA / GSM，支持双卡独立查看与切换。
- **载波聚合（CA）矩阵**：完整展示 PCell / PSCell / SCell 频段、频宽、ARFCN/EARFCN、PCI、RSRP、RSRQ、SINR、MIMO / Rank / Layers、RB、MCS、调制比例（64QAM / 256QAM / 1024QAM）、BLER 与实时吞吐率。
- **LTE TDD 精准 TA 测距**：针对 B33–B44 / B46–B53 频段自动按 3GPP 规范扣除 `624 Ts` `N_TA_offset`，与网络信号大师一致。
- **SA Sessions 增强解析**：在部分高通机型屏蔽明文 5G NAS 信令时，支持 Root 兜底完整读取 `cmnet` + `ims` 双会话的 IPv4/IPv6、DNS、P-CSCF、网卡接口与 MTU。
- **实时信令与日志**：解码并展示 RRC / NAS 层信令消息、随机接入（RACH）记录、实时曲线图与日志回放。

### 2. 基站深度识别（Cell Configurations）
- **设备方识别**：基于 LTE SIB2 `deltaFList-PUCCH` 与 NR SIB1 / RRC 建链 / 能力查询多特征评分，识别华为、中兴、爱立信、诺基亚、大唐、三星等设备厂商。
- **TDD 配比计算**：自动解析 NR `tdd-UL-DL-ConfigurationCommon`（单/双周期）与 LTE `tdd-Config`，实时换算上下行时隙配比（如 `8:2`、`7:3`、`FDD`）。
- **承建方 & 可连接运营商**：解析小区 SIB1 广播 PLMN 列表，自动识别承建方（仅供参考）并将承建运营商排在首位，以 `运营商名(PLMN)` 格式完整展示（如 `中国移动(46000)、中国广电(46015)`）。

### 3. 原生超级岛 / 灵动岛实时监测
- 基于 Android 16/17 原生 `PROMOTED_ONGOING` 实时动态通知，适配小米 HyperOS 超级岛、OPPO ColorOS 流体云等原生胶囊形态，无需悬浮窗。
- **高度可自定义**：
  - 左侧支持切换「信号图标」或「载波组合图标」；
  - 右侧纯文本展示，支持自由勾选 **载波组合 / 总频宽 / RSRP / SINR**；
  - 支持自定义刷新间隔与展开卡片显示字段，兼顾流畅与省电；
  - 点击展开卡片一键返回应用。

### 4. 锁频 / 锁制式 / 锁小区与基带工具
- 支持 Root（高通 QMI / 联发科 / 三星）与免 Root（Shizuku）模式下的 **锁制式、锁 NR SA/NSA 模式、锁频段、锁 LTE/NR 小区、锁 PLMN** 及自定义锁频模板。
- 深度适配高通 X52 / X55（如骁龙 865 机型）等基带，内置 `QMI error 17` TLV 自动回退与组合下发修复。
- 首页右上角内置 **一键清理高通 DIAG 端口**，解决与其他路测工具冲突导致的端口占用问题。
- 首页顶部集成 **一键拉上传 / 下载流量** 快捷按钮，测速链接可在设置中自由修改。

### 5. 个性化视觉、省电与隐私
- **甘城猫猫定制主题**：高清全身立绘背景，支持自定义神情、不透明度、水平/垂直位置与缩放比例。
- **液态玻璃 / 毛玻璃双材质**：仿 iOS 液态玻璃浮动底栏与磨砂卡片，可在设置中切换为普通毛玻璃或关闭玻璃特效以降低功耗；多套主题色自适应深浅模式。
- **省电与后台控制**：支持设置「后台自动停用定位」及「退出后是否保留后台」。
- **隐私与长截图**：支持一键隐藏/打码 Cell ID、PCI、TAC、TMSI、IP；支持整页长截图、自动裁剪底部留白与自定义隐藏浮窗。
- **全量中文本地化**：保留专业射频/通信术语，其余设置、脚本、车载模式、锁频、备份恢复均已完整汉化。

---

## 📸 页面截屏

> **提示**：在 GitHub 网页端编辑本 `README.md` 时，直接把手机截图拖进下方表格对应单元格，GitHub 会自动上传并生成图片链接。

| 首页信号与 CA 矩阵 | 基站配置与设备/承建方识别 | 灵动岛与顶部快捷测速 |
| :---: | :---: | :---: |
| *(在此拖入首页截图)* | *(在此拖入 Cell Configurations 截图)* | *(在此拖入灵动岛截图)* |

| 锁频与模板管理 | 甘城猫猫外观与主题设置 | SA 会话与信令页面 |
| :---: | :---: | :---: |
| *(在此拖入锁频页截图)* | *(在此拖入设置页截图)* | *(在此拖入 SA Sessions / 信令截图)* |

---

## 📥 下载与安装

1. 前往 [**Releases 页面**](https://github.com/DYSBRT/nettest/releases) 下载最新版本的 `nettest_vX.X_Release.apk`。
2. 支持 Android 9.0 及以上系统（推荐 **Root** 设备以获取完整基带底层 DIAG/QMI 数据与锁频能力；无 Root 设备可通过 **Shizuku** 获取部分增强信息）。
3. 首次启动按引导授予 **位置、电话状态、通知权限（用于灵动岛）与 Root 权限** 即可使用。
4. 推荐使用 [Obtainium](https://github.com/ImranR98/Obtainium) 订阅本仓库地址 `https://github.com/DYSBRT/nettest` 实现自动检测更新。

---

## 🙏 鸣谢与参考

本项目的实现离不开以下优秀开源项目与社区工具的贡献，特此致谢：

- [**Efira**](https://github.com/reyzzxx/efira)（作者：[@reyzzxx](https://github.com/reyzzxx)）—— 本项目基于 Efira 开源代码进行二次开发与深度定制，感谢原作者构建了如此优秀、现代化的 Android 基带直读与信令解码框架。
- [**SPeedTest_Release**](https://github.com/yuliwen2003-max/SPeedTest_Release)（作者：[@yuliwen2003-max](https://github.com/yuliwen2003-max)）—— 首页顶部一键拉上传 / 下载流量测速功能的灵感来源。
- **NSG-Network-ID** —— 基站设备方（华为 / 中兴 / 爱立信 / 诺基亚 / 大唐 / 三星）、TDD 时隙配比、承建方与广播 PLMN 识别逻辑参考。
- **QMIToolBox** —— 高通 QMI NAS 锁频（特别是骁龙 865 / X55 平台 `0x0033` TLV 组合与回退逻辑）兼容性参考。
- **diag-cleanup** —— 一键清理高通 DIAG 端口功能参考。
- **甘城なつき（Nachoneko）** —— 界面美化所用立绘形象版权归原作者所有，本项目仅作个人交流学习与非商业美化使用。

---

## ⚠️ 免责声明

- 本工具仅供通信技术学习、网络信号测试与个人研究使用，请勿用于任何违反当地法律法规的用途。
- 「设备方」「承建方」等识别结果基于小区广播及信令特征推断，仅供参考，不保证 100% 准确。
- 锁频、锁小区及基带操作涉及调制解调器底层配置，请谨慎操作；如遇无服务，使用「清除全部锁定」或开关飞行模式即可恢复。
