#!/usr/bin/env python3
# 烟雾测试自动验收（4 项标准）+ rot_raw 编码判定
# 用法: smoke_check.py <trace.jsonl 路径>
import json
import math
import os
import sys

if len(sys.argv) < 2:
    raise SystemExit("用法: python3 smoke_check.py <trace.jsonl 路径>")
path = sys.argv[1]

frames = []
with open(path, encoding="utf-8") as fh:
    for line in fh:
        line = line.strip()
        if line:
            try:
                frames.append(json.loads(line))
            except Exception:
                pass

print(f"=== 烟雾验收: {path} ===")
print(f"总帧数: {len(frames)}")
if not frames:
    sys.exit(1)

# ---- 1. dt 分布 ----
dts = [f["dt"] for f in frames if isinstance(f.get("dt"), (int, float)) and f["dt"] > 0]
nulls = sum(1 for f in frames if f.get("dt") is None)
print(f"\n[1] dt: 有效 {len(dts)} / null {nulls}")
if dts:
    print(
        f"    min={min(dts):.4f} avg={sum(dts)/len(dts):.4f} max={max(dts):.4f}"
        f"  → 逻辑帧率 ≈ {1/(sum(dts)/len(dts)):.0f} FPS"
    )
    ok1 = nulls == 0 and max(dts) < 0.21
    print(f'    判定: {"✓ 通过" if ok1 else "✗ 异常(有null或触发0.2s钳位)"}')

# ---- 2. (pos_after-pos_before)/dt ≈ vel_obs ----
errs = []
for f in frames:
    if f.get("frame", 0) <= 1:
        continue
    pb, pa, dt, vo = f.get("pos_before"), f.get("pos_after"), f.get("dt"), f.get("vel_obs")
    if not (pb and pa and isinstance(dt, (int, float)) and dt > 0 and vo):
        continue
    if any(v is None for v in vo) or any(v is None for v in pa) or any(v is None for v in pb):
        continue
    for i in range(3):
        errs.append(abs((pa[i] - pb[i]) / dt - vo[i]))
print(f"\n[2] 速度交叉验证: {len(errs)} 轴样本")
if errs:
    errs.sort()
    print(
        f"    误差 p50={errs[len(errs)//2]:.4f} p95={errs[int(len(errs)*0.95)]:.4f} max={errs[-1]:.4f}"
        f'  → 判定: {"✓ <1e-2 通过" if errs[int(len(errs)*0.95)] < 1e-2 else "△ 有离群(检查坐标读取)"}'
    )

# ---- 3. rot_raw 编码判定 ----
rots = [f["rot_raw"] for f in frames if f.get("rot_raw")]
print(f"\n[3] rot_raw: {len(rots)} 样本")
if rots:
    norms = [math.sqrt(sum(v * v for v in r if v is not None)) for r in rots]
    print(f"    模长 min/avg/max = {min(norms):.3f}/{sum(norms)/len(norms):.3f}/{max(norms):.3f}")
    xy_norms = [math.hypot(r[0], r[1]) for r in rots]
    w_zero = sum(1 for r in rots if abs(r[3]) < 1e-6)
    xy_unit = sum(1 for n in xy_norms if abs(n - 1.0) < 0.02)
    if w_zero > len(rots) * 0.8 and xy_unit > len(rots) * 0.8:
        headings = [math.atan2(r[1], r[0]) for r in rots]
        print(f"    → 判定: 二维朝向向量（{w_zero}/{len(rots)} 个 w≈0，{xy_unit}/{len(rots)} 个 xy 模长≈1）")
        print(f"    heading=atan2(y,x) 范围 {min(headings):.3f}..{max(headings):.3f} rad")
    else:
        q = sum(1 for nm in norms if abs(nm - 1.0) < 0.02)
        if q > len(norms) * 0.8:
            print(f"    → 判定: 四元数（{q}/{len(norms)} 模长≈1）")
        else:
            w_var = len(set(r[3] for r in rots)) if all(len(r) >= 4 for r in rots) else 0
            print(f"    → 判定: 疑似欧拉角/其他（第4分量变化种类 {w_var}），正式轮前再标定")
    changes = sum(1 for i in range(1, len(rots)) if rots[i] != rots[i - 1])
    print(f"    帧间变化率: {changes}/{len(rots)-1}（应随转身实时变化）")

# ---- 4. 动作覆盖 + 起跳帧 vz 跳变 ----
def pose_id(f):
    anim = f.get("anim") or {}
    if anim.get("pose_id") is not None:
        return anim.get("pose_id")
    return (f.get("anim_probe") or {}).get("c_5e0")


poses = sorted(set(pose_id(f) for f in frames if pose_id(f) is not None))
states = sorted(set(f.get("move_state") for f in frames if f.get("move_state") is not None))
print(f"\n[4] move_state 出现: {states}（期望含 0/1，跑墙/闪避时含 2/6）")
print(f"    pose_id 种类: {poses[:24]}")
jumps = [f for f in frames if f.get("move_state_before") == 1 and f.get("move_state") == 0]
print(f"    起跳帧: {len(jumps)} 个")
for f in jumps[:4]:
    vi = f.get("vel_int_after") or [None] * 3
    print(f"    frame {f['frame']}: vz0={vi[2]}（期望 282=小跳 / 375=大跳）")
print(f'    判定: {"✓ 捕获到跳跃" if jumps else "△ 本轮没跳（正式轮补）"}')
print("\n=== 验收结束 ===")
