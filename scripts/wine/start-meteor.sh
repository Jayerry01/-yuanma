#!/bin/bash
# 《流星蝴蝶剑 9.07》Linux 32 位 Wine 逆向调试启动脚本模板
# 用法:
#   export METEOR_GAME_DIR="/path/to/your/meteor907"
#   export METEOR_SERIAL="<YOUR_SERIAL>"
#   export METEOR_SHAREKEY="<YOUR_SHAREKEY>"
#   ./scripts/wine/start-meteor.sh [Meteor.exe 参数...]
#
# 诊断启动问题:
#   WINEDEBUG=+relay,+loaddll ./scripts/wine/start-meteor.sh 2>&1 | tee wine_boot.log

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
GAME_DIR="${METEOR_GAME_DIR:-$PWD/meteor907}"
PREFIX="${METEOR_WINE_PREFIX:-$HOME/.local/share/meteor907-wine}"

if [ ! -f "$GAME_DIR/Meteor.exe" ]; then
    echo "[!] 未找到 $GAME_DIR/Meteor.exe" >&2
    echo "    请设置 METEOR_GAME_DIR 指向您合法持有的 9.07 游戏目录" >&2
    exit 1
fi

export WINEPREFIX="$PREFIX"
export WINEARCH=win32
export WINEDEBUG="${WINEDEBUG:--all}"
export LANG="${LANG:-zh_CN.UTF-8}"
# 禁用 mono/gecko 弹窗与 winemenubuilder 噪音
export WINEDLLOVERRIDES="${WINEDLLOVERRIDES:-mscoree,mshtml=;winemenubuilder.exe=d}"
export WINEESYNC=1
export DXVK_LOG_LEVEL=none
export DXVK_STATE_CACHE_PATH="$PREFIX"
export DXVK_CONFIG_FILE="${DXVK_CONFIG_FILE:-$SCRIPT_DIR/dxvk.conf}"
export mesa_glthread=true
export vblank_mode=1

# 首次运行：初始化纯 32 位 prefix
if [ ! -s "$PREFIX/system.reg" ]; then
    mkdir -p "$PREFIX"
    echo "[*] 首次运行，初始化 32 位 Wine prefix..."
    wine wineboot -i
fi

# 游戏目录软链接进 C: 盘（避免使用 D:/E: 自定义盘符被 Wine mountmgr 挂载事件覆写）
LINK="$PREFIX/drive_c/meteor"
if [ ! -e "$LINK" ]; then
    ln -s "$GAME_DIR" "$LINK"
fi

# 写入安装路径注册表
wine reg add "HKLM\\SOFTWARE\\InterServ\\Meteor" /ve /t REG_SZ /d "C:\\meteor\\" /f >/dev/null 2>&1

# 若通过环境变量传入用户自备的 Serial / Sharekey，则幂等写入（否则若缺键值，游戏读完 config.ini 会静默退出）
if [ -n "${METEOR_SERIAL:-}" ]; then
    wine reg add "HKLM\\SOFTWARE\\InterServ\\Meteor" /v Serial /t REG_SZ /d "$METEOR_SERIAL" /f >/dev/null 2>&1
fi
if [ -n "${METEOR_SHAREKEY:-}" ]; then
    wine reg add "HKLM\\SOFTWARE\\InterServ\\Meteor" /v Sharekey /t REG_SZ /d "$METEOR_SHAREKEY" /f >/dev/null 2>&1
fi

if [ -z "${METEOR_SERIAL:-}" ] || [ -z "${METEOR_SHAREKEY:-}" ]; then
    if ! grep -q '"Serial"' "$PREFIX/system.reg" 2>/dev/null; then
        echo "[!] 提示: 未检测到 Serial 注册表项且未设置 METEOR_SERIAL / METEOR_SHAREKEY。" >&2
        echo "    9.07 若缺少 HKLM\\SOFTWARE\\InterServ\\Meteor 下的 Serial/Sharekey 可能静默退出。" >&2
    fi
fi

cd "$GAME_DIR"
exec wine Meteor.exe "$@"
