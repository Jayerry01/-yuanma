#!/usr/bin/env python3
"""
乾坤刀三形态实时采集器：等待或附加运行中的 Meteor.exe，将形态/挂点/招式转换
写入 traces/kunlun_stances.jsonl，并实时在终端打印关键事件。

用法：
  1) 放开 ptrace（一次性）：sudo sysctl -w kernel.yama.ptrace_scope=0
  2) 启动采集：python3 scripts/frida/capture_kunlun.py
  3) 启动原版游戏（如 scripts/wine/start-meteor.sh），选乾坤刀打完三形态，Ctrl-C 结束。
"""
import argparse
import json
import os
import signal
import sys
import time
import frida

DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(os.path.dirname(DIR))
JS_PATH = os.path.join(DIR, "kunlun_capture.js")
DEFAULT_OUT = os.path.join(REPO_ROOT, "traces", "kunlun_stances.jsonl")

stop_flag = False


def handle_sig(signum, frame):
    global stop_flag
    stop_flag = True


def attach_when_ready():
    print("[*] 等待 Meteor.exe 启动...", flush=True)
    while not stop_flag:
        try:
            return frida.attach("Meteor.exe")
        except frida.ProcessNotFoundError:
            time.sleep(0.5)
        except frida.PermissionDeniedError:
            print(
                "[!] 权限不足（ptrace_scope=1）。请先执行：\n"
                "    sudo sysctl -w kernel.yama.ptrace_scope=0\n"
                "    或使用 sudo 运行本脚本",
                flush=True,
            )
            sys.exit(1)
    return None


def main():
    parser = argparse.ArgumentParser(description="乾坤刀三形态 Frida 实时采集")
    parser.add_argument("--out", default=DEFAULT_OUT, help="输出 JSONL 路径")
    args = parser.parse_args()

    signal.signal(signal.SIGINT, handle_sig)
    signal.signal(signal.SIGTERM, handle_sig)

    session = attach_when_ready()
    if session is None:
        return

    with open(JS_PATH, "r", encoding="utf-8") as fh:
        js = fh.read()

    out_path = os.path.abspath(os.path.expanduser(args.out))
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    out = open(out_path, "w", encoding="utf-8")
    count = 0

    def on_message(msg, data):
        nonlocal count
        mtype = msg.get("type")
        if mtype == "send":
            payload = msg.get("payload")
            out.write(json.dumps(payload, ensure_ascii=False) + "\n")
            out.flush()
            count += 1
            ev = payload.get("ev", "?")
            if ev in ("load_model", "set_stance_4dc720", "register_form_4dc830", "switch_form_4dc750"):
                print(f"[{count:04d}] {ev}: {json.dumps(payload, ensure_ascii=False)}", flush=True)
            elif ev == "tick_change":
                print(
                    f"[{count:04d}] tick pose={payload.get('pose_id')} f={payload.get('anim_frame')} "
                    f"ms={payload.get('move_state')} stance(c={payload.get('stance_char_8b4')},m={payload.get('stance_model_8b4')})",
                    flush=True,
                )
        elif mtype == "log":
            print(msg.get("payload", ""), flush=True)
        elif mtype == "error":
            print("[script-error]", msg.get("stack") or msg.get("description") or msg, flush=True)

    script = session.create_script(js)
    script.on("message", on_message)
    script.load()
    print(f"[*] 已附加 Meteor.exe！输出写入 {out_path}（玩完按 Ctrl-C 结束）", flush=True)

    try:
        while not stop_flag:
            time.sleep(0.2)
    finally:
        try:
            script.unload()
            session.detach()
        except Exception:
            pass
        out.close()
        print(f"\n[*] 采集完成：共 {count} 条事件 → {out_path}", flush=True)


if __name__ == "__main__":
    main()
