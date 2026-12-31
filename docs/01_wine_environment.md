# 阶段一：Linux 下 32 位 Wine + DXVK 运行与调试环境搭建

在 Linux 宿主机上直接对《流星蝴蝶剑 9.07》（32 位 Windows PE 程序 `Meteor.exe`）进行静态与动态逆向分析时，首要目标是建立一个**隔离、可重复、支持动态调试器附加**的运行环境。原生 Wine 能够将 32 位 PE 映像直接映射在进程虚拟地址空间（如 `0x400000`）上，使 Linux 侧的 Frida 与 GDB 可以直接按 PE 虚拟地址附加调试，无需运行额外的 Windows 虚拟机调试服务端。

---

## 1. 隔离 Prefix 与目录映射原则

- **纯 32 位 Prefix**：使用独立目录并显式指定 `WINEARCH=win32`，避免污染宿主机默认 `~/.wine`。
- **禁止使用自定义虚拟盘符（`D:` / `E:`）**：Wine 的 `mountmgr` 会按宿主机磁盘挂载事件（例如 `/boot/efi`）重写非 `C:` 盘符映射，导致游戏或注册表中的安装路径失效。最稳妥的方案是将游戏目录软链接到 `$WINEPREFIX/drive_c/meteor`（对应 Windows 内的 `C:\meteor\`）。
- **直连主程序**：绕过图形壳启动器，直接执行 `Meteor.exe`，确保进程树简洁、便于 Frida/GDB 精确附加。

对应启动脚本模板见 [scripts/wine/start-meteor.sh](../scripts/wine/start-meteor.sh)。

---

## 2. 四项关键运行环境差异与解法

将 9.07 目录放入裸 Wine Prefix 时，直接启动会出现静音退出或黑屏/崩溃，实际由四项环境差异引起：

| # | 现象与根因 | 已验证的解决方法 |
|---|---|---|
| 1 | **盘符与路径漂移**：注册表安装路径指错盘 | 统一软链接到 `drive_c/meteor`，将注册表默认值设为 `C:\meteor\` |
| 2 | **`msvcp60.dll` 导出缺失**：部分光影增强版中的 `Meteor.exe` 静态导入 `ddfix.dll`，后者依赖 `msvcp60.dll`；若从新版 Windows 误拷贝 9KB 左右的 `api-set` 转发壳会直接报错退出 | 移除外部假壳，直接使用 Wine 内置 `msvcp60` 实现（不覆盖该 DLL） |
| 3 | **片头 Indeo 视频解码缺失**：开场动画使用 Indeo 编码（`IV50` / `IV32`），Linux GStreamer / Wine 默认缺编解码器 | 从合法持有的 Windows 环境提取真实的 `ir50_32.dll` / `ir32_32.dll` 本体（而非极小的 api-set 存根）放入 prefix `system32`，并注册 `vidc.IV50` / `vidc.IV32` |
| 4 | **注册表键缺失导致静默退出（Exit Code 0）**：`Meteor.exe` 读取 `config.ini` 后会检查 `HKLM\SOFTWARE\InterServ\Meteor` 下的安装路径、`Serial` 与 `Sharekey`，任一缺失即无报错直接退出 | 通过环境变量 `METEOR_SERIAL`、`METEOR_SHAREKEY` 传入用户自备的合法注册表值并写入 `HKLM\SOFTWARE\InterServ\Meteor` |

> 安全提示：本仓库脚本不包含任何具体的 `Serial` 或 `Sharekey` 字符串，运行前请由使用者从自己合法拥有的正版安装环境提供。

---

## 3. 图形后端与帧率控制机制（DXVK & `ddfix`）

9.07 增强版在启用 `ddfix` 时的渲染链路为：

```text
Meteor.exe (Direct3D 8) ─▶ ddfix ─▶ Direct3D 9 ─▶ WineD3D (OpenGL) 或 DXVK (Vulkan)
```

- **切换 DXVK**：将 32 位 DXVK 的 `d3d8.dll` 与 `d3d9.dll` 放入游戏目录，并在 `WINEDLLOVERRIDES` 中启用 `d3d8,d3d9=n,b`，可获得更高且更稳定的帧率。
- **帧率限制的关键陷阱**：在 `ddfix` 透传模式下，游戏调用的是 D3D8 接口；如果只在 `dxvk.conf` 中设置 `d3d9.maxFrameRate`，**对实际帧率完全不生效**。必须同时配置 `d3d8.maxFrameRate`、`d3d9.maxFrameRate` 与 `dxgi.maxFrameRate`。参考配置见 [scripts/wine/dxvk.conf](../scripts/wine/dxvk.conf)。

---

## 4. Wine 诊断与内核调试权限准备

1. **API 级启动诊断**：遇到静默退出时，不要长期保留 `WINEDEBUG=-all`（会吞掉所有错误线索），可临时改用 `WINEDEBUG=+relay,+loaddll` 追踪最后一次有效 API 调用并按线程号过滤；确认环境正常后再恢复 `-all`（进关卡开 `+relay` 会产生 GB 级日志并严重拖慢帧率）。常见加载错误码：`0xc0000135` 表示缺 DLL，`0xc0000139` 表示 DLL 导出符号不匹配。
2. **抑制后台噪音弹窗**：设置 `WINEDLLOVERRIDES="mscoree,mshtml=;winemenubuilder.exe=d"` 以屏蔽 Mono/Gecko 安装提示和桌面菜单扫描。
3. **允许动态附加调试（`ptrace_scope`）**：Linux 默认 `kernel.yama.ptrace_scope = 1` 会阻止 Frida / GDB 附加非子进程。采集前需临时放开（系统重启后恢复默认值）：

```bash
sudo sysctl -w kernel.yama.ptrace_scope=0
```
