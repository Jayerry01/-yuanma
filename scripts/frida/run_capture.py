#!/usr/bin/env python3
# 常驻抓数 runner — 附加 Meteor.exe 并加载指定 Frida JS（默认 weapon_speed_table.js）
# 用法: python3 run_capture.py [js_filename]
import argparse
import os
import signal
import frida

HERE = os.path.dirname(os.path.abspath(__file__))


def on_message(msg, data):
    t = msg.get("type")
    if t == "log":
        print(msg.get("payload", ""), flush=True)
    elif t == "send":
        print("[send] " + str(msg.get("payload")), flush=True)
    elif t == "error":
        print("[script-error] " + str(msg.get("stack") or msg.get("description") or msg), flush=True)


def main():
    parser = argparse.ArgumentParser(description="Frida 常驻捕获脚本")
    parser.add_argument("script", nargs="?", default="weapon_speed_table.js", help="scripts/frida/ 下的 JS 文件名")
    args = parser.parse_args()

    js_path = os.path.join(HERE, args.script)
    with open(js_path, "r", encoding="utf-8") as fh:
        js = fh.read()

    session = frida.attach("Meteor.exe")
    script = session.create_script(js)
    script.on("message", on_message)
    script.load()
    print(f"[*] python runner attached & loaded ({args.script}) — capturing...", flush=True)

    signal.signal(signal.SIGINT, lambda *_: None)
    signal.signal(signal.SIGTERM, lambda *_: None)
    signal.pause()


if __name__ == "__main__":
    main()
