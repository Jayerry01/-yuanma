#!/usr/bin/env python3
import argparse
from collections import deque
from datetime import datetime
import json
import math
import os
import shutil
import signal
import sys
import threading
import time

import frida

HERE = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(os.path.dirname(HERE))
JS = os.path.join(HERE, "frame_dump.js")
CHECKLIST = [
    ("flat_run_stop", "平地跑停"),
    ("small_jump", "282 小跳"),
    ("big_jump", "375 大跳"),
    ("long_wallrun", "跑墙持续 ≥1.0s"),
    ("wallrun_kick", "跑墙蹬离"),
    ("air_wall_jump", "空中蹬墙跳"),
    ("four_dodge", "四向闪避（state=6 四个 Pose）"),
    ("crouch_roll", "蹲滚 176–179"),
    ("slope", "斜坡 wall_normal.z<0.95"),
    ("steep_slope", "陡坡 wall_normal.z<0.42"),
]


def num(value, default=0.0):
    return value if isinstance(value, (int, float)) else default


def vec3(value):
    return value if isinstance(value, list) and len(value) >= 3 else [0.0, 0.0, 0.0]


def speed3(value):
    v = vec3(value)
    return math.sqrt(sum(num(x) ** 2 for x in v[:3]))


def pose_id(rec):
    anim = rec.get("anim") or {}
    if anim.get("pose_id") is not None:
        return anim.get("pose_id")
    return (rec.get("anim_probe") or {}).get("c_5e0")


class LiveMonitor:
    def __init__(self, stall_seconds=1.5):
        self.stall_seconds = stall_seconds
        self.lock = threading.Lock()
        self.events = deque()
        self.latest = None
        self.started = time.monotonic()
        self.frame_times = deque()
        self.last_frame = None
        self.stall_alerted = False
        self.sim_time = 0.0
        self.prev = None
        self.checks = {key: False for key, _ in CHECKLIST}
        self.wallrun_time = 0.0
        self.run_stop_armed = False
        self.dodge_poses = set()

    def add_event(self, text):
        with self.lock:
            self.events.append(text)

    def _event(self, text):
        self.events.append(f"[{self.sim_time:7.2f}s] {text}")

    def _mark(self, key, detail=""):
        if self.checks[key]:
            return
        self.checks[key] = True
        label = dict(CHECKLIST)[key]
        suffix = f" — {detail}" if detail else ""
        self._event(f"★ {label}{suffix}")

    def update(self, rec):
        now = time.monotonic()
        with self.lock:
            self.latest = rec
            self.last_frame = now
            self.frame_times.append(now)
            while self.frame_times and now - self.frame_times[0] > 1.0:
                self.frame_times.popleft()
            if self.stall_alerted:
                self._event("角色帧已恢复")
                self.stall_alerted = False
            self._evaluate(rec)

    def _evaluate(self, rec):
        dt = max(0.0, num(rec.get("dt")))
        self.sim_time += dt
        state = rec.get("move_state")
        before = rec.get("move_state_before")
        pose = pose_id(rec)
        vel_before = vec3(rec.get("vel_int_before") or rec.get("vel_obs"))
        vel = vec3(rec.get("vel_int_after") or rec.get("vel_obs"))
        vz_before = num(vel_before[2])
        vz = num(vel[2])
        horizontal = math.hypot(num(vel[0]), num(vel[1]))
        wall_normal = vec3(rec.get("wall_normal"))
        wall_z = num(wall_normal[2])
        input_after = rec.get("input_after") or [0, 0]
        prev = self.prev

        if before == 1 and state == 0:
            if abs(vz - 282.0) < 5.0:
                self._mark("small_jump", f"vz_after={vz:.0f}")
            if abs(vz - 375.0) < 5.0:
                self._mark("big_jump", f"vz_after={vz:.0f}")
        if prev and prev.get("move_state") == 1 and before == 0 and state == 0:
            if abs(vz_before - 282.0) < 5.0:
                self._mark("small_jump", f"vz_before={vz_before:.0f}")
            if abs(vz_before - 375.0) < 5.0:
                self._mark("big_jump", f"vz_before={vz_before:.0f}")

        if state == 1 and horizontal > 150.0 and any(input_after):
            self.run_stop_armed = True
        elif self.run_stop_armed and state == 1 and not any(input_after) and horizontal < 30.0:
            self._mark("flat_run_stop", f"松键后速度={horizontal:.1f}")
            self.run_stop_armed = False

        if state == 2:
            self.wallrun_time += dt
            if self.wallrun_time >= 1.0:
                self._mark("long_wallrun", f"持续={self.wallrun_time:.2f}s")
        else:
            self.wallrun_time = 0.0

        if prev and (prev.get("move_state") == 2 or before == 2) and state == 0:
            prev_speed = speed3(prev.get("vel_int_after") or prev.get("vel_obs"))
            kick_speed = max(speed3(vel_before), speed3(vel))
            if kick_speed > prev_speed + 20.0:
                self._mark("wallrun_kick", f"速度 {prev_speed:.1f}→{kick_speed:.1f}")

        if prev and prev.get("move_state") == 0 and before == 0 and state == 0:
            prev_vel = vec3(prev.get("vel_int_after") or prev.get("vel_obs"))
            prev_vz = num(prev_vel[2])
            vz_peak = max(vz_before, vz)
            if pose in {157, 159, 160} or vz_peak - prev_vz > 100.0:
                self._mark("air_wall_jump", f"vz {prev_vz:.0f}→{vz_peak:.0f}, pose={pose}")

        if state == 6 and isinstance(pose, int) and (164 <= pose <= 175 or 501 <= pose <= 512):
            self.dodge_poses.add(pose)
            if len(self.dodge_poses) >= 4:
                self._mark("four_dodge", "Pose=" + ",".join(map(str, sorted(self.dodge_poses))))
        if pose in {176, 177, 178, 179}:
            self._mark("crouch_roll", f"PoseID={pose}")

        if 0.05 < wall_z < 0.95:
            self._mark("slope", f"wall_normal.z={wall_z:.3f}")
            if wall_z < 0.42:
                self._mark("steep_slope", f"wall_normal.z={wall_z:.3f}")

        self.prev = rec

    def poll_stall(self):
        now = time.monotonic()
        with self.lock:
            last = self.last_frame or self.started
            if not self.stall_alerted and now - last > self.stall_seconds:
                self._event(f"已停止收到角色帧 {now - last:.1f}s（可能暂停或回到选人界面）")
                self.stall_alerted = True

    def drain_events(self):
        with self.lock:
            items = list(self.events)
            self.events.clear()
            return items

    def fps(self):
        if len(self.frame_times) < 2:
            return 0.0
        span = self.frame_times[-1] - self.frame_times[0]
        return len(self.frame_times) / span if span > 0.05 else 0.0

    def hud(self):
        with self.lock:
            rec = self.latest
            done = sum(self.checks.values())
            fps = self.fps()
            if not rec:
                return f"FPS {fps:4.0f} | 等待角色帧... | checklist {done}/{len(CHECKLIST)}"
            dt = num(rec.get("dt"))
            state = rec.get("move_state")
            pose = pose_id(rec)
            pos = vec3(rec.get("pos_after"))
            vel = vec3(rec.get("vel_int_after"))
            wall = vec3(rec.get("wall_normal"))
            coll = rec.get("coll_flags")
            return (
                f"FPS {fps:4.0f} | dt {dt:.4f} | state {state} | pose {pose} | "
                f"pos({pos[0]:.1f},{pos[1]:.1f},{pos[2]:.1f}) | "
                f"v({vel[0]:.0f},{vel[1]:.0f},{vel[2]:.0f}) | "
                f"n({wall[0]:.2f},{wall[1]:.2f},{wall[2]:.2f}) | coll {coll} | "
                f"checklist {done}/{len(CHECKLIST)}"
            )

    def checklist_lines(self):
        with self.lock:
            return [f"  [{'x' if self.checks[key] else ' '}] {label}" for key, label in CHECKLIST]


def parse_args():
    parser = argparse.ArgumentParser(description="Golden Trace 实时采集与情景验收")
    parser.add_argument("seconds", nargs="?", type=int, default=150, help="录制秒数，默认 150")
    parser.add_argument("--out", help="输出 JSONL 路径；默认写入 traces/trace_<timestamp>.jsonl")
    parser.add_argument("--no-hud", action="store_true", help="禁用终端原地刷新状态栏")
    parser.add_argument("--stall", type=float, default=1.5, help="多少秒无角色帧后告警，默认 1.5")
    parser.add_argument("--diff-probe", action="store_true", help="额外注入 diff_probe.js（默认关闭）")
    return parser.parse_args()


def main():
    args = parse_args()
    if args.seconds <= 0:
        raise SystemExit("seconds 必须大于 0")
    if args.stall <= 0:
        raise SystemExit("--stall 必须大于 0")

    if args.out:
        out = os.path.abspath(os.path.expanduser(args.out))
    else:
        out = os.path.join(REPO_ROOT, "traces", f"trace_{datetime.now():%Y%m%d_%H%M%S}.jsonl")
    if os.path.exists(out):
        raise SystemExit(f"[!] 拒绝覆盖已有文件: {out}")

    try:
        scope = open("/proc/sys/kernel/yama/ptrace_scope").read().strip()
    except Exception:
        scope = "0"
    if scope != "0":
        raise SystemExit(
            f"[!] kernel.yama.ptrace_scope={scope} — 先执行: "
            "pkexec sysctl -w kernel.yama.ptrace_scope=0 （或 sudo 运行本脚本）"
        )

    js_list = [open(JS, "r", encoding="utf-8").read()]
    if args.diff_probe:
        diff_probe = os.path.join(HERE, "diff_probe.js")
        if not os.path.exists(diff_probe):
            raise SystemExit(f"[!] 找不到差分探针: {diff_probe}")
        js_list.append(open(diff_probe, "r", encoding="utf-8").read())

    os.makedirs(os.path.dirname(out), exist_ok=True)
    session = frida.attach("Meteor.exe")
    try:
        fh = open(out, "x", encoding="utf-8", buffering=1)
    except FileExistsError:
        session.detach()
        raise SystemExit(f"[!] 拒绝覆盖已有文件: {out}")

    monitor = LiveMonitor(args.stall)
    frames = [0]
    scripts = []
    write_lock = threading.Lock()
    closed = False
    use_hud = sys.stdout.isatty() and not args.no_hud

    def close_output():
        nonlocal closed
        with write_lock:
            if not closed:
                closed = True
                fh.close()

    def on_message(msg, data):
        nonlocal closed
        msg_type = msg.get("type")
        if msg_type == "send":
            payload = msg["payload"]
            with write_lock:
                if closed:
                    return
                fh.write(json.dumps(payload, ensure_ascii=False) + "\n")
            frames[0] += 1
            monitor.update(payload)
            if frames[0] % 500 == 0:
                monitor.add_event(f"已记录 {frames[0]} 帧")
        elif msg_type == "log":
            monitor.add_event(msg.get("payload", ""))
        elif msg_type == "error":
            monitor.add_event("[script-error] " + (msg.get("stack") or msg.get("description") or str(msg)))

    def emit(line):
        if use_hud:
            print("\r\033[K", end="")
        print(line, flush=True)

    try:
        for i, js in enumerate(js_list):
            script = session.create_script(js)
            script.on("message", on_message)
            script.load()
            scripts.append(script)
            emit(f"[*] script#{i} loaded")
        emit(f"[*] golden trace live loaded — {args.seconds}s, JSONL → {out}")
        emit("[*] checklist:")
        for line in monitor.checklist_lines():
            emit(line)
    except Exception:
        for script in scripts:
            try:
                script.unload()
            except Exception:
                pass
        session.detach()
        close_output()
        raise

    def handler(signum, frame):
        raise KeyboardInterrupt

    signal.signal(signal.SIGINT, handler)
    signal.signal(signal.SIGTERM, handler)

    deadline = time.monotonic() + args.seconds
    next_hud = 0.0
    try:
        while time.monotonic() < deadline:
            monitor.poll_stall()
            for event in monitor.drain_events():
                emit(event)
            if use_hud and time.monotonic() >= next_hud:
                width = max(40, shutil.get_terminal_size((160, 24)).columns - 1)
                print("\r" + monitor.hud()[:width] + "\033[K", end="", flush=True)
                next_hud = time.monotonic() + 0.1
            time.sleep(0.05)
    except KeyboardInterrupt:
        emit("[*] 手动停止")
    finally:
        if use_hud:
            print()
        for event in monitor.drain_events():
            emit(event)
        for script in scripts:
            try:
                script.unload()
            except Exception:
                pass
        try:
            session.detach()
        except Exception:
            pass
        close_output()
        emit(f"[✓] 采集结束: {frames[0]} 帧 → {out}")
        emit("[checklist]")
        for line in monitor.checklist_lines():
            emit(line)


if __name__ == "__main__":
    main()
