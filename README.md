# 网络测试 (NetTest)

<p align="center">
  <b>面向 Android 设备的移动网络基带监测与测试工具</b><br/>
  Root直读高通 / 联发科 / 三星基带底层数据 · 全载波 CA 矩阵 · 信令解码 · 原生灵动岛 · 锁频控制
</p>

<p align="center">
  <a href="https://github.com/DYSBRT/nettest/releases/latest">
    <img src="https://img.shields.io/github/v/release/DYSBRT/nettest?label=Latest%20Release&logo=github&logoColor=white&color=5E6AD2" alt="Latest Release"/>
  </a>
  <img src="https://img.shields.io/badge/Android-9.0%2B%20(API%2028%2B)-3DDC84?logo=android&logoColor=white" alt="Android 9+"/>
  <img src="https://img.shields.io/badge/ABI-arm64--v8a%20%7C%20armeabi--v7a-0284C7" alt="ABI"/>
  <img src="https://img.shields.io/badge/License-Free%20%26%20Non--Commercial-059669" alt="Free & Non-Commercial"/>
  <a href="tencent://message/?uin=3148784692&Site=&Menu=yes">
    <img src="https://img.shields.io/badge/QQ-3148784692-12B7F5?logo=tencentqq&logoColor=white" alt="QQ 3148784692"/>
  </a>
</p>

<p align="center">
  💬 交流反馈 / 问题联系 QQ：<b>3148784692</b>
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
- **定制主题**：高清全身立绘背景，支持自定义神情、不透明度、水平/垂直位置与缩放比例。
- **液态玻璃 / 纯色无模糊双模式**：柔和毛玻璃质感（支持透明度调节）与极致省电的纯色无模糊模式（默认），两者均支持底栏与开关的切换动画；5 套主题强调色自适应深浅模式，支持切换 6 种桌面应用图标颜色（默认靛蓝）。
- **省电与后台控制**：支持设置「后台自动停用定位」、「退出后是否保留后台」；首页返回一次隐藏底栏、返回两次呼出完全退出菜单；内置按需导出软件诊断日志（常态零后台日志记录、零额外耗电）与启动自动检测 GitHub 新版本。
- **隐私与长截图**：支持一键隐藏/打码 Cell ID、PCI、TAC、TMSI、IP；支持整页长截图、自动裁剪底部留白与自定义隐藏浮窗。
- **全量中文本地化**：保留专业射频/通信术语，其余设置、测速、脚本、车载模式、锁频、备份恢复均已完整汉化。

---

## 📸 页面截屏


| 首页信号与 CA 矩阵 | 基站配置与设备/承建方识别 | 灵动岛 |
| :---: | :---: | :---: |
| <img width="1440" height="3200" alt="Screenshot_2026-12-16-10-11-13-094_com dysbrt nettest" src="https://github.com/user-attachments/assets/b90ef297-a10d-4fab-94a2-fa0691dab856" /> | <img width="864" height="1920" alt="b76e7ef29331da1c3c40eb404b33a0f7" src="https://github.com/user-attachments/assets/9971cd3e-612e-43e9-8aa6-8b519b9a7760" /> | <img width="1440" height="255" alt="Screenshot_2026-12-16-10-13-36-930_com miui home-edit" src="https://github.com/user-attachments/assets/789a887d-6791-4951-8dc6-384d45dc5bca" /> |

| 锁频与模板管理 | 基带信息查看与编辑 | SA 会话页面 |
| :---: | :---: | :---: |
| <img width="1440" height="3200" alt="Screenshot_2026-12-16-10-14-41-449_com dysbrt nettest" src="https://github.com/user-attachments/assets/665709ff-0d50-4c7a-81b7-fef079c59f44" /> | <img width="1440" height="3200" alt="Screenshot_2026-12-16-10-16-47-601_com dysbrt nettest" src="https://github.com/user-attachments/assets/5f54dfa9-ddaf-42e0-80ab-aabc1b04694f" /> | <img width="1440" height="3200" alt="Screenshot_2026-12-15-05-34-14-292_com dysbrt nettest" src="https://github.com/user-attachments/assets/bcef2fa0-ab4f-4dc3-b529-f576af562a28" /> |

---

## 📥 下载与安装

1. 前往 [**Releases 页面**](https://github.com/DYSBRT/nettest/releases) 下载最新版本的 `nettest_vX.X_Release.apk`。
2. 支持 Android 9.0 及以上系统（推荐 **Root** 设备以获取完整基带底层 DIAG/QMI 数据与锁频能力；无 Root 设备可通过 **Shizuku** 获取部分增强信息）。
3. 首次启动按引导授予 **位置、电话状态、通知权限（用于灵动岛）与 Root 权限** 即可使用。

---

## 🙏 鸣谢与参考

本项目的实现离不开以下优秀开源项目与社区工具的贡献，特此致谢：

- [**Efira**](https://github.com/reyzzxx/efira)（作者：[@reyzzxx](https://github.com/reyzzxx)）—— 感谢原作者构建了如此优秀、现代化的 Android 基带直读与信令解码框架。
- [**SPeedTest_Release**](https://github.com/yuliwen2003-max/SPeedTest_Release)（作者：[@yuliwen2003-max](https://github.com/yuliwen2003-max)）—— 首页顶部一键拉上传 / 下载流量测速功能的灵感来源。
- **NSG-Network-ID** —— 基站设备方（华为 / 中兴 / 爱立信 / 诺基亚 / 大唐 / 三星）、TDD 时隙配比、承建方与广播 PLMN 识别逻辑参考。
- **QMIToolBox** —— 高通 QMI NAS 锁频（特别是骁龙 865 / X55 平台 `0x0033` TLV 组合与回退逻辑）兼容性参考。
- **diag-cleanup** —— 一键清理高通 DIAG 端口功能参考。
- **甘城なつき（Nachoneko）** —— 界面美化所用立绘形象版权归原作者所有，本项目仅作个人交流学习与非商业美化使用。

---

## ⚠️ 免责声明与免费说明

1. **完全免费 · 严禁倒卖**：
   - 本软件为**完全免费**的个人学习与技术交流项目，**不收取任何费用，无任何内购、会员、授权码或付费解锁功能**。
   - **严禁任何个人或组织将本软件二次打包、倒卖、收费分发或用于商业牟利**。如果您是从任何渠道付费购买获得的本软件，说明您已上当受骗，请立即申请退款并举报卖家。
2. **高风险基带操作风险自担（务必仔细阅读）**：
   - 本软件包含涉及 Android Root 权限与调制解调器（Modem）底层的高级功能，包括但不限于：**锁频 / 锁制式 / 锁小区、清理高通 DIAG 端口、基带 EFS 文件浏览 / 备份 / 恢复 / 修改 NV 项、分区备份等**。
   - 对基带、EFS、NV 参数或射频配置进行**任何编辑、写入、恢复或不当操作**，均可能造成不可逆的严重后果，包括但不限于：**无信号、掉基带、IMEI / MEID 丢失、无法入网、系统反复重启、数据丢失乃至设备彻底变砖**。
   - **请务必在操作前自行做好完整基带分区（如 `modemst1` / `modemst2` / `fsg` / `fsc` / `persist`）及个人数据备份，切勿随意修改不了解的基带/EFS 参数。**
3. **无担保与责任豁免**：
   - 本软件按「现状（AS-IS）」提供，不附带任何明示或暗示的担保（包括但不限于适用性、稳定性、准确性或无缺陷保证）。
   - 「设备方」「承建方」「TDD 配比」等识别结果均基于小区广播与信令特征推断，仅供参考，不保证 100% 准确。
   - **使用本软件所产生的一切风险与后果（包括但不限于设备/基带损坏、硬件故障、数据丢失、通信中断、运营商限制或任何直接/间接损失）均由使用者本人自行承担全部责任，开发者及贡献者不承担任何法律责任或经济赔偿。**
4. **合规使用**：
   - 本工具仅供通信技术学习、个人网络信号监测与科研测试使用，严禁用于任何违反国家及当地法律法规、干扰公共通信网络或侵犯他人隐私的用途。下载、安装或使用本软件即视为您已完整阅读、理解并无条件同意本免责声明的全部条款。
