# 阶段三：Frida + GDB 动态插桩与 Golden Trace 采集校验

静态分析能给出精确的指令逻辑与内存偏移，但**运行时状态值、帧率耦合效应、多分支真实命中路径以及部分难以静态解析的虚调用来源**必须通过动态插桩进行交叉验算。

---

## 1. 工具选型与注入机制

- **主方案（Frida）**：利用 Wine32 将 `Meteor.exe` 直接按 PE 虚拟地址映射到 Linux 进程的特性，通过 `frida.attach("Meteor.exe")` 挂钩已知 VA（如 `0x4cc130` 主更新、`0x4bb800` 事件总线）。
- **备选方案（原生 GDB 硬件断点）**：若在特定 Wine 版本下遇到内存布局异常导致 Frida 无法附加，可使用 [gdb_speed_watch.gdb](../scripts/frida/gdb_speed_watch.gdb) 通过 `silent` + `continue` 硬件断点实现零冻帧属性抓取。

---

## 2. 四类动态探针的设计思路

### A. 内存差分定位未知偏移（`diff_probe.js`）
在不确定动画 `PoseID`、当前帧号等字段位于角色结构体哪个偏移时，使用 [diff_probe.js](../scripts/frida/diff_probe.js)：
1. 检测到角色水平速度 `< 1.0` 且连续静止超过 90 帧时，抓取 `char+0x0..0x900` 的全量字节快照；
2. 角色开始移动（`speed > 20`）后间隔冷却 3 秒重新抓取并与快照逐 DWORD 差分；
3. 自动折叠连续变化区间并高亮重点候选偏移，据此实锤定位：`charBase+0x5e0 = PoseID`、`+0x638 = 动作记录指针`、`+0x640 = 播放状态`、`+0xf8 = 帧号(f32)`、`+0x108 = 步进(f32)`、`+0x604 = 已播时间(f32)`。

### B. 返回值覆写验证因果链（`attr_override.js` & `weapon_speed_table.js`）
静态发现事件总线 `0x4bb800` 的 `case 0x1a` 读取 `5` 号属性（移动速度百分比），但最初实测游戏内切换基础武器时该值始终为 `100`：
- 通过 [weapon_speed_table.js](../scripts/frida/weapon_speed_table.js) 结合 [weapon_dump.js](../scripts/frida/weapon_dump.js) 抓取武器对象池 `0x666300..0x666700`，确认移速档位并不绑在 12 类武器静态类上，而是绑在 `Meteor.res` 的具体道具（风/火/山/圣诞系与猫足等 Buff）上；
- 再用 [attr_override.js](../scripts/frida/attr_override.js) 在 `0x4bb800` 的 `onLeave` 阶段仅针对玩家（`charId == 1`）每 8 秒将返回值强制替换为 `100 → 120 → 90 → 150`，端到端实机验证游戏跑速确实按 `v_max = 180 / 216 / 162 / 270` 实时跟随。

### C. 武器三形态与动态挂点实录（`kunlun_capture.js`）
对于具有复杂多形态切换的武器（如乾坤刀持刀/持枪/拔刀三形态），仅靠静态枚举极易与 `.gmb` 文件名顺序混淆。使用 [capture_kunlun.py](../scripts/frida/capture_kunlun.py) + [kunlun_capture.js](../scripts/frida/kunlun_capture.js) 同时挂钩模型加载 `0x568f80`、姿态写入 `0x4dc720`、形态注册 `0x4dc830`、挂点切换 `0x4dc750` 与主更新 `0x4cc130`，在真实出招测试中采集 3,422 条形态切换事件，彻底锁定 `form 0/1/2` 与 `W9_*r/l/a/b` 的真实对应关系。

### D. 单帧全状态录制（Golden Trace：`frame_dump.js` + `trace_runner.py`）
为了得到可用于数学验证与外部仿真器对齐的逐帧轨迹（JSONL），[frame_dump.js](../scripts/frida/frame_dump.js)（v3）解决了 4 个关键工程陷阱：
1. **QPC `dt` 是出参**：`FUN_005499a0(out)` 内部才写入 `*out`，必须在 `onEnter` 暂存指针、在 `onLeave` 读取 `double`。
2. **`model->vt+4` 每帧被多次调用**：主更新、输入采样与碰撞扫掠都会调它；因此用 `this.returnAddress ∈ [0x4cc130, 0x4cc5c6)` 严格过滤，只捕捉主更新本体的前后两次调用，并以 `args[1]` 是否非空精确区分帧初（`pos_before` + `rot_raw`）与帧末（`pos_after`）。
3. **Frida 空指针真值陷阱**：`NativePointer(0x0)` 在 JS 中为 truthy，读指针辅助函数必须显式检查 `.isNull()`。
4. **双速度字段同时采样**：控制器内部存在 `+0x390`（积分器内部速度）与 `+0x8c`（表观位移速度 `(pos_after - pos_before)/dt`），两者在碰撞/根运动时行为不同，必须同时记录。
5. **交互式采集监控**：[trace_runner.py](../scripts/frida/trace_runner.py) 在终端实时显示 FPS、状态、坐标与 **10 项动作覆盖清单**（平地跑停、282 小跳、375 大跳、≥1s 跑墙、跑墙蹬离、空中蹬墙跳、四向闪避、蹲滚 176–179、斜坡、陡坡），避免漏录关键边界。

---

## 3. 轨迹数学交叉验收标准（`smoke_check.py`）

动态数据不可直接轻信，任何新录制的轨迹均需通过 [smoke_check.py](../scripts/frida/smoke_check.py) 的 4 项自动化数学检查（本机 7,683 帧 Golden Trace 实测全过）：

1. **`dt` 有效性**：无 `null` 且 `max(dt) < 0.21`（未异常触发 `0.2s` 上限钳制），可反推真实逻辑帧率（本机 7,683 帧 Golden Trace 实测平均约 `51 FPS`，无锁帧环境下在 `51–53 FPS` 区间）。
2. **速度微分一致性**：跳过首帧后逐帧计算 `(pos_after - pos_before) / dt` 与引擎内部记录的 `vel_obs` 三轴误差，要求 `p95 < 1e-2`。若超标说明读取偏移或 Hook 时机错位。
3. **`rot_raw` 编码判定**：自动检测第 4 分量是否为 0 与前两维模长是否归一化，实证 9.07 主更新输出的是**二维水平朝向向量**（`w ≈ 0`、`hypot(x, y) ≈ 1`、`heading = atan2(y, x)`），而非四元数。
4. **起跳初速实证**：扫描 `move_state: 1 → 0` 跃迁帧，验证垂直初速是否严格落在 `282.0`（小跳）与 `375.0`（大跳）两档。

> 典型排错案例：早期独立跳跃测高脚本曾因 `onLeave` 局部作用域变量未定义抛出异常而吞掉首帧积分，导致测量出 `67.1` 与 `22.8` 的假象并误以为存在“连续可变跳高”。经过静态排查 `0x4cf5b0`（仅 `<0.11s` / `>=0.11s` 两档且松键不截断 `vz`）与修复 [jump_meter.js](../scripts/frida/jump_meter.js) / [dodge_measure.js](../scripts/frida/dodge_measure.js) 后，动静两路数据达成完全一致。
