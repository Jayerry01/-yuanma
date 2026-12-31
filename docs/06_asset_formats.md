# 规格三：9.07 全资产二进制与文本格式规范

本规格总结了《流星蝴蝶剑 9.07》全部原生资源文件格式、字节布局与坐标系契约，所有解析规则均经过全量原版文件无残留 EOF 校验与 `Meteor.exe` 读取例程对照确认。

---

## 1. 坐标系与 UV 方向铁律

1. **世界空间 vs 局部骨骼空间**：
   - 原版世界坐标系为 **Z-up**（常规比例换算参考 `20 单位 = 1 米`）。
   - 角色蒙皮顶点、骨骼局部变换、武器 `.gmb/.gmc`、特效 `.ef` 内部节点坐标均位于水平镜像空间 `M_char(x, y, z) = (-x, z, -y)`（行列式 `det = -1`，导出三角网格须翻转绕序 `(i0, i2, i1)` 以保持外法线）。
   - `M_char` 四元数映射：`Quat(w, x, y, z) -> Quat(w, x, -z, y)`（归一化）。**不可直接对原始关键帧四元数取共轭**——`0x582270 -> 0x478670` 与 `0x476e80` 实证原版行向量旋转 `v * R(q)` 与标准哈密顿旋转等价。
2. **UV 的 V 轴方向**：
   - `.gmb`、`.gmc` 与 `.skc` 的贴图 `V` 坐标在原版中本身就是**自下而上（bottom-up）**（例如 `p0.skc` 头顶 `V ≈ 0.95`、脚底 `V ≈ 0.14`；`w0_0.GMC` 剑尖 `V = 0.935` 落在贴图顶部剑锋像素）。转换到 bottom-up 渲染引擎时必须原样保留 `V`，**不得再做 `1 - V` 翻转**。

---

## 2. 资源打包与核心数据库

### 2.1 `.pak` 贴图与音效包
- 本质为**标准 ZIP 压缩包**（魔数 `PK\x03\x04`）。
- 伴生同名灰度 `.bmp` 遮罩需与 `.jpg` 合并为 Alpha 通道（用于树叶、栅栏、雕窗镂空）；22 张地图 `.pak` 内含 26 个 `.ifl` 动画序列描述，其中 22 个被 `.gmb` 实际引用，另有 4 个未被引用遗留条目（`sn10s00.ifl`、`sn22000.ifl`、`sn22L001.ifl`、`sn22L002.ifl`）。

### 2.2 `Meteor.res`（`MTTM Meteor Resource file Version 1.0`）
由 `0x4d2900` 装载，总长精确 **`61,630` 字节**：
- 文件头 `0x3C` 字节；偏移 `0x34` 为 `int16 recordCount = 732`。
- 自 `0x3C` 起顺序排列 732 条变长记录（**不按 4 字节对齐**），精确落到 `61,630B` EOF（0 字节残留）：

```text
int32 type;               // 1=59武器, 2=41道具, 3=600招式, 4=10 IP道具/占位, 5=22地图
int32 id;
int32 len1; byte[len1] name;    // 武器 Big5 / 地图与道具 GBK，含结尾 \0
int32 len2; byte[len2] key;     // ASCII: W3_0 / Item01 / SN01 / NoneName
int32 len3; byte[len3] extra;
int32 propCount;   propCount   × 12B  ([key, value, reserved])
int32 effectCount; effectCount × 40B  (10 × int32)
```

- **关键语义**：
  - 效果块：`[0]flags=2`、`[2]attr ∈ {1..6}`（1血上限/2HP/3攻/4防/5移速%/6怒气）、`[3]periodSec`、`[4]durationSec`、`[5]op`、`[6]value`。
  - 招式伤害：600 条 type 3 中有 **264 条**含 `(flags=2, attr=3, op=1)` 伤害效果，其中 **16 条显式为 `value=0`**（起手/非直接伤害段，不可回退默认 1.0）；`key=16`（43 条）指向投射物 type 2 Id，`key=18`（6 条）指向自身 Buff 道具 Id。
  - 地图（type 5）：`prop 11 = mode_mask`（`& 0x20` 为单机剧情 9 关）、`prop 12 = ticket`、`prop 1 = 关卡顺序`。

---

## 3. 几何、场景描述与混合模式

### 3.1 `.gmb` / `.gmc`（`GMDL V1.00`）
- 布局：10B 魔数 `"GMDL V1.00"` → 贴图表 → Shader 表（`TextureIndex`, `BlendMode`, `TwoSided`, `Option`, `Alpha`）→ 网格表（`Name`、36B/顶点含 XYZ/Normal/ARGB/UV、28B/三角含 `ShaderIndex`/ABC）。
- **DX8 混合公式位于 `Option` 字符串（必须精确匹配，严禁 `StartsWith`）**：
  - `DISABLE 1 0`：实体不透明
  - `ENABLE sa 1-sa`：标准半透明（`SrcAlpha, OneMinusSrcAlpha`）
  - `ENABLE sa 1`：Alpha 加色发光（`SrcAlpha, One`）
  - `ENABLE s 1`：源色平方加色发光（`SrcColor, One`，可自然压暗 JPEG 黑底噪点）
  - `ENABLE 0 1-s`：减色阴影/贴花（`Zero, OneMinusSrcColor`）
- **`.gmc` 武器与 `COLORKEY`**：全 52 个 `.gmc` 中有 19 把使用 `BlendMode = COLORKEY`（14 把 8-bit BMP 使用调色板 `palette[0]` 抠图 + 5 把 `km*.jpg` 黑底抠图）；`ShaderIndex == -1` 为辅助碰撞/攻击盒，禁止渲染。

### 3.2 `.des` 场景与武器挂点描述
- 文本块 `Object <Name> { Position: x y z; Quaternion: w x y z; TextureAnimation: <0|1> <u> <v>; Custom: { ... } }`。
- **配对规则**：箱/坛类可破坏物 `D_<base>` 按名称后缀配对内部掉落 `D_it<base>` / `D_wp<base>`（不可按 `model` 配对）。
- **传送门（`sn22` 实测 64 对 1:1）**：`D_tpEC01..32 -> D_tpED01..32`（自由）、`D_tpAC01..16 -> D_tpAD01..16`（蓝队）、`D_tpBC01..16 -> D_tpBD01..16`（红队）；触发半径 `26`、高差容忍 `45`、落点 `+4Z`、清空速度、冷却 `0.85s`。
- **顶点形变**：`Custom` 块内含 `deformsize` / `deformfreq` / `deformrange`（全 22 图共 **156 处**，`animation` 均为 `sin`，仅 4 处 `deformref="xz"`）。
- **武器 `.des`**：位于 `cmodel/w*.des`，定义 `d_wpnRS` / `d_wpnRE` / `d_wpnLS` / `d_wpnLE` 局部刀刃起点/尖端。

---

## 4. 特效格式 `PonEF V1.00`（`.ef` / `.EF`）

全量 SFX 目录共 **1,092 个文件**（990 个 `.ef` + **102 个大写 `.EF`**，包括乾坤刀 56 个与忍刀 46 个——在大小写敏感系统上扫描必须忽略大小写扩展名），全量解析精确落到 0 字节 EOF：

- **文件头（`0x56e4d8`）**：`11B "PonEF V1.00"` + `int32 NodeCount`（`0` 为 15B 空特效，共 104 个）。
- **节点公共头（`0x582d50`）**：`16B Label` + `len_str Name`（首字母 `'a'/'A'` 置攻击特效位 `0x56e7b5`）+ `4×int32` + `len_str FollowPos` + `len_str FollowRot` + 材质块 `0x58e8a0`（`len_str Tex` + 93B 固定字段）+ 关键帧块（`int32 Count` + `N × 112B`）+ `uint32 CustomLen + byte[CustomLen]`。
- **关键帧 112B（28×float）真实槽位**：
  - `Time`, `Pos(3)`, `Quat(4)`, `Scale(3)`, `RGB(3)`, `Reserved(9)` (`+56..+91`), `+92`（恒 0）, **`+96` 真 Alpha**（值域 `[0,1]`，非 UV）, `+100`（恒 1.0）, `+104/+108`（恒 5.0）。
- **历史 36B 块结案（`0x58e8d1` / `0x58e39c`）**：材质 `+16..+51` 与关键帧 `+56..+91` 各 36B 在 `Meteor.exe` 中被连续 `fread` 到同一栈临时空间后直接丢弃，属于 3DS Max 导出器历史遗留槽，运行时不保存也不渲染。
- **隐藏锚点开关（`0x582f66` / `0x585166`）**：材质 `+0xa4`（`[node+0xdc]`）非 0 时跳过渲染（全库 490 个节点，如 `Ball0b00.bmp` 青蓝定位球），但仍需保留节点变换供跟随与粒子引用。
- **挂点解析规则（`0x56e230`）**：
  - `"ROOT"` → 特效实例自身根（`this+0x5c`）；
  - `"Character"` → 所属角色对象根变换；
  - **`"b"` 等其他名称 → 按骨骼表查找**（`b` 为 `.bnc` 第 `0` 号骨盆骨，**不是**角色脚底根，影响 71 个 `.ef` 共 133 处挂点）。
- **11 类尾段长度**：`AUDIO(str+4B)`、`BILLBOARD/PLANE(8B, 2 floats)`、`BOX(12B, 3 floats)`、`CYLINDER/SPHERE(20B, 5 floats)`、`DONUT(24B, 6 floats)`、`DRAG(4B+2str)`、`MODEL(1str)`、`PARTICLE(96B+3str, 含 28B=7×float)`、`PATH(0B)`。其中 `CYLINDER`（`0x47cdb0` / `0x588ed0`）`TailFloats[1]` 为底环半径（`V=0`）、`TailFloats[0]` 为顶环半径（`V=1`），`flags[0]==1` 时顶点 `y ∈ [0, h]`，`flags[0]==0` 时居中 `[-h/2, +h/2]`。

---

## 5. 动画、骨骼、路点与关卡脚本

### 5.1 `.fmc` + `.pos`（`GModel Animation File V1.0`）
- 用于场景可破坏物与机关动画（共 37 套）。网格顶点处于静止姿态烘焙空间，播放帧 `f` 时必须计算相对增量 `pose(f) * inverse(pose(0))`（不可直接覆盖绝对位姿）。`.pos` 解析需容忍原版 `sn03Door.pos` 的 `edn` 与 `}pose` 粘连笔误。

### 5.2 `.skc` / `.bnc` / `.amb` / `P0..P19.POS` / `character.act`
- **共享骨架**：全 22 名角色（`p0..p21`）共用完全一致的 **30 根基础骨骼名称**与顺序。
- **`P0..P19.POS`**：全 20 套表共 574 个 Pose，攻击片段与伤害参数完全一致（`attackDiffs == 0`），角色间仅存在动作帧范围与个别特效 ID 差异。解析文本时需避免将 `LoopStart`/`LoopEnd` 误匹配为 `Start`/`End`。
- **`character.amb`（`BANIM`）**：`21B` 头 + `17,061` 帧 × `698B/帧` = `11,908,599` 字节（30fps，30 骨 + 6 Dummy，`Dummy 0 = d_base`）；Dummy 通道偏移 `0x1f4 + d*33 + 5`（`3f pos + 4f quat wxyz`），`d_wpnR/L` 的动态通道需跟随同源骨骼动画。

### 5.3 `.wp` 路点图（`0x4c2de0`）
- 除 `sn22` 外共 21 张图，总计 `7,528` 条有向边：`mode 0 = 6,411`（步行）、`mode 1 = 1,052`（跳跃）、`mode 2 = 65`（**单向高台坠落**，`dz ∈ [-172.327, -75.042]`，全图 0 条反向边）。

### 5.4 `.pst` 脚本系统（110 个文件全量实测）
- **文件构成**：22 个剧情关卡 `snXX_.pst`、51 个 NPC 配置 `npcXX_YY.pst`、22 个场景机关 `snXX.pst`、`sn21box.pst`、6 个 `PScriptLib` 头文件与 4 个 Sample。
- **编码与预处理**：字符均为原始 **GBK**；22 个场景脚本均 `#include "..\PScriptLib\Def.h"`（路径反斜杠归一化，单次展开），包含木箱 `100`、大箱 `200`、椅 `100`、桌 `150`、坛 `100`、石像 `3000` 等真实耐久。
- **时间口径差异**：`GetGameTime()` 返回**秒**（用于剧情延时）；`Misc("gettime")` 返回**毫秒**（用于门开关等待如 `7000`）。
- **特殊内置与原版容错**：`MakeString(out, prefix, i)` 为输出参数 `%02d` 格式化；`Spawn` 字段为 `.wp` 路点下标而非 `D_user`；`Think` 数值越大决策越快；原版脚本含 `Perofrm`、`Distanve`、`InitBBoxs` 拼写错误须容错。机关回调分为 `_OnAttack`、` _OnTouch`（`sn22` 传送门）、`_OnPickUp`（`sn02` 道具触发升降台）与 `_OnIdle`（碎裂后）。
