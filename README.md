# 《流星蝴蝶剑 9.07》（Meteor.exe）逆向工程笔记与工具集

> **重要免责与合规声明（请先阅读）**
>
> 1. **非官方性质**：本项目为独立技术研究与软件考古记录，与原版《流星蝴蝶剑.net》（2002，昱泉国际 InterServ）的版权方、后续相关权利主体及古龙作品相关权利方无任何关联、背书或授权关系。
> 2. **用途限制**：本仓库所有文档、脚本与结构化元数据**仅供学习、技术研究、格式解析探索、历史兼容性验证与个人技术交流**，**严禁用于任何商业用途**。
> 3. **零原版资产分发**：本仓库**不包含**任何受版权保护的原版程序、美术/音频/关卡/脚本资产（如 `Meteor.exe`、`Meteor.res`、`.pak`、`.gmb`、`.gmc`、`.ef`、`.pst`、`.amb`、编解码 DLL 等），**不包含**大段原版反编译源码或 Ghidra 二进制工程，亦**不提供**原版注册表串号或绕过验证的补丁文件。
> 4. **使用者自备原版**：如需在本地复现动态插桩或静态分析，使用者须自行确保拥有合法取得的《流星蝴蝶剑 9.07》原版副本并置于本地只读目录中运行。
> 5. **权利归属**：原游戏软件著作权、角色形象、美术资源、音效配乐、剧情文本及商标均归各自原权利人所有。

---

## 相关链接

- B站视频：https://www.bilibili.com/video/BV1Sb2mzDERb?t=187.9
- 博客：https://jayerry.cv

## 项目定位

本仓库整理并开源针对 **《流星蝴蝶剑》9.07 版（`Meteor.exe`，PE32 x86）** 的**逆向工程完整过程、已验证通过的分析工具脚本、以及独立抽象的 Clean-Room 技术规格文档**。

项目严格遵循「**过程可复现、方法论透明、零原版资源分发、仅保留有效验证路径**」原则：
- 仅保留经过实测验证可稳定运行的 Wine 调试启动模板、Ghidra Headless 脚本、Frida / GDB 动态探针与验证器；
- 已剔除试错过程中失败或产生脏数据的脚本、错误日志与早已被推翻的错误假设；
- 所有引擎行为与二进制格式均以人类可读的规格文档与结构化偏移映射（JSON）形式呈现，不附带原版反编译 `.c` 源码库或任何下游复刻工程实现。

---

## 逆向流程总览

```text
[1. Linux/Wine 运行环境搭建]
   └─ 32 位独立 Prefix + C:\meteor 符号链接 + msvcp60/Indeo 依赖修正 + 注册表参数
        │
        ▼
[2. Ghidra 12.2 + REA 静态分析]
   └─ 识别 8 张核心虚表 → 跳转表/未建函数补建 → 4 层调用图打标 → 汇编核对与证伪
        │
        ▼
[3. Frida + GDB 动态插桩与 Golden Trace]
   └─ 内存差分定位偏移 → 回址过滤防多调 → 帧级录制 + 4 项数学交叉验收 + attr5 覆写 / 武器三形态实录
        │
        ▼
[4. Clean-Room 规格沉淀]
   └─ 对象模型 / 轻功身法物理 / 战斗与五大模式 / 全资产二进制与文本格式规范
```

---

## 目录结构

```text
.
├── README.md                              # 本说明与合规声明
├── LICENSE                                # GNU GPL v3.0（仅覆盖本仓库原创脚本与文档）
├── docs/
│   ├── 01_wine_environment.md             # 阶段一：Linux 下 32 位 Wine + DXVK 运行与调试环境搭建
│   ├── 02_static_re_ghidra.md             # 阶段二：Ghidra 12.2 + REA 静态分析、虚表扫描与调用图分层
│   ├── 03_dynamic_frida_trace.md          # 阶段三：Frida + GDB 动态插桩、内存差分与 Golden Trace 验收
│   ├── 04_engine_and_movement.md          # 规格一：引擎对象模型、状态机、移动积分器与轻功身法规格
│   ├── 05_combat_and_game_modes.md        # 规格二：战斗公式、武器池/怒气表、乾坤刀三形态、锁敌与五大对战模式
│   └── 06_asset_formats.md                # 规格三：全资产格式规范（PAK/MTTM/GMB/GMC/DES/PonEF/FMC/POS/AMB/WP/PST）
├── scripts/
│   ├── wine/
│   │   ├── start-meteor.sh                # 脱敏版 32 位 Wine 启动脚本（路径与注册表键由环境变量注入）
│   │   └── dxvk.conf                      # DXVK 帧率配置（含 d3d8.maxFrameRate 说明）
│   ├── ghidra/
│   │   ├── Phase1Export.java              # 核心虚表 + 4 层调用图 + 语义与清单 JSON 导出脚本
│   │   ├── MeteorTargetDiscovery.java     # 指针表解码、事件总线跳表（0x4bbfe8）与核心逻辑地址定位脚本
│   │   └── qinggong_xref.py               # PyGhidra 关键字符串索引与交叉引用扫描脚本
│   └── frida/
│       ├── attach.sh                      # 附加 Wine 进程脚本（含 yama ptrace_scope 检查）
│       ├── run_capture.py                 # 常驻捕获 runner
│       ├── weapon_speed_table.js          # 5 号移速属性（0x4bb800 case 0x1a）与操作锁监听
│       ├── weapon_dump.js                 # 武器对象池（0x666300..0x666700）内存快照
│       ├── attr_override.js               # 移速属性四档（100/120/90/150）实时覆写验证
│       ├── jump_meter.js                  # 跳跃初速与顶点高度实时测量
│       ├── dodge_measure.js               # 闪避/翻滚帧数与水平位移实时测量
│       ├── diff_probe.js                  # 静止/运动状态内存差分探针（定位 PoseID 等动画字段）
│       ├── frame_dump.js                  # 单帧全状态 JSONL 录制器（含 QPC dt 与回址过滤）
│       ├── trace_runner.py                # Golden Trace 实时采集与 10 项动作验收清单监控器
│       ├── smoke_check.py                 # 采集轨迹 4 项数学交叉验收脚本
│       ├── kunlun_capture.js              # 乾坤刀三形态切换与左右手挂点 Hook
│       ├── capture_kunlun.py              # 乾坤刀三形态事件采集 runner
│       └── gdb_speed_watch.gdb            # Wine32 备选：无感硬件断点 GDB 抓数脚本
└── data/
    ├── manifest.json                      # 静态分析导出清单与蓝图地址勘误
    ├── vtables.json                       # 8 张核心虚表/指针表槽位与分层映射
    ├── callgraph.json                     # 核心逻辑调用图（含主更新 130 槽 virtual_callees）
    └── semantics.json                     # 已交叉验证的对象偏移、关键函数、物理与闪避常量汇总
```

---

## 快速开始（自备本地原版副本）

### 1. 运行环境（Linux + 32 位 Wine）

```bash
# 将本地合法持有的 9.07 目录路径与注册表参数通过环境变量传入（脚本不内置串号）
export METEOR_GAME_DIR="/path/to/your/meteor907"
export METEOR_WINE_PREFIX="$HOME/.local/share/meteor907-wine"
export METEOR_SERIAL="<YOUR_SERIAL>"
export METEOR_SHAREKEY="<YOUR_SHAREKEY>"

./scripts/wine/start-meteor.sh
```

环境依赖细节（`msvcp60` 冲突处理、Indeo 视频解码、`mountmgr` 盘符问题与 `dxvk.conf`）详见 [docs/01_wine_environment.md](docs/01_wine_environment.md)。

### 2. 静态导出结构化元数据（Ghidra 12.2 Headless）

```bash
export METEOR_RE_OUT="$PWD/data_out"
# 默认仅导出 vtables.json / callgraph.json / semantics.json / manifest.json，不落盘反编译 C 源码
analyzeHeadless /path/to/ghidra-proj MeteorProj \
  -process Meteor.exe -noanalysis \
  -scriptPath "$PWD/scripts/ghidra" \
  -postScript Phase1Export.java
```

详细静态分析与防误判校验方法见 [docs/02_static_re_ghidra.md](docs/02_static_re_ghidra.md)。

### 3. 动态抓取 Golden Trace 并做数学交叉验收

```bash
# 需要临时允许非子进程 ptrace（重启失效）
sudo sysctl -w kernel.yama.ptrace_scope=0

# 录制 150 秒全帧状态与 10 项动作覆盖检查
python3 scripts/frida/trace_runner.py 150 --out traces/sample.jsonl

# 运行 4 项数学与物理交叉验收（dt、速度微分一致性、朝向编码、起跳初速）
python3 scripts/frida/smoke_check.py traces/sample.jsonl
```

动态插桩踩坑与轨迹验收标准详见 [docs/03_dynamic_frida_trace.md](docs/03_dynamic_frida_trace.md)。

---

## 核心已验证成果摘要

- **引擎对象模型**：`Global`（`vtable 0x5a9068`，单例 `0x6659b8`）、`Char`（`vtable 0x5a9fe0`，225 槽）、`Controller`（`vtable 0x5aa6a8`，130 槽，大小 `1320` 字节）、`Weapon` 12 类单例池（`0x666300..0x666640`）及 3D 均匀碰撞网格（`cell 0x58B`）。
- **轻功与物理**：可变帧时间半隐式欧拉积分（`dt <= 0.2s`、`G = -882.0`）、两档蓄跳（`<0.11s -> 282` / `>=0.11s -> 375`，无松键截断）、单次起跳令牌制跑墙（`1.8s`、`0.1G`、`800` 推力）、空中蹬墙跳（`180/260`）、根运动驱动与双速度字段（`+0x390` 积分内部速度 vs `+0x8c` 表观位移速度）。
- **战斗与对战**：伤害公式 `rawAtk - def` 与受击涨怒公式分离、友伤 `0.2f`、五大模式分派（`0x4aef70`：盟主/劫镖/护城/暗杀/死斗）、乾坤刀三形态（`0x4dc720/0x4dc830/0x4dc750`）与目标锁定边界（3D 距离 `240` / 高差 `100`）。
- **全资产格式**：`.pak`（ZIP）、`Meteor.res`（`MTTM`，732 条记录精准落到 `61,630B` EOF）、`.gmb`/`.gmc`（DX8 混合选项与 `COLORKEY`）、`PonEF V1.00`（1,092 文件 EOF 校验，确认读入即弃的 36B 旧槽与 `+96` 真 Alpha）、`.fmc`/`.pos`、`.amb`（`BANIM` 28 组闪避位移）、`.wp` 与 `.pst` 脚本语言及内置 API。

---

## 开源协议

本仓库中的**原创逆向脚本、工具与技术文档**采用 **GNU General Public License v3.0（GPL-3.0）** 开源，完整协议正文见 [LICENSE](LICENSE)。

> 本协议仅适用于本仓库作者原创编写的代码与文字内容，不涵盖任何第三方软件或原版游戏产品的知识产权。
