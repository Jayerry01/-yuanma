# 流星9.07 GDB 静默抓数 — Frida 注入 Wine32 失败时的备选
#
# 用法（原生 gdb 直接附着 Wine 进程, 免开服务端）:
#   gdb -q -p $(pgrep -f Meteor.exe | head -1) -x gdb_speed_watch.gdb
#
# 原理: Wine 把 PE 映射在 guest VA 上, Linux gdb 直接对进程下硬件断点即可命中
#       0x4bbf6b / 0x4cdd1e。两个断点均 silent + 自动 continue, 全程不冻帧。
#
# 注: 若 gdb 附着被拒, 先放开:
#   sudo sysctl -w kernel.yama.ptrace_scope=0

set pagination off
set confirm off

set $last_speed = -1
set $last_lock = -1

# 1) 5 号属性返回点: 0x4bbf6b = case 0x1a 的 ret 0xc, EAX = 属性值
break *0x4bbf6b
commands
silent
if $eax != $last_speed
printf "[speed] attr5=%d\n", $eax
set $last_speed = $eax
end
continue
end

# 2) 操作锁返回点: 0x4cdd1e = 0x4cdd10 (weapon->vt+0x3c) 的 ret 前, EAX = 锁值
break *0x4cdd1e
commands
silent
if $eax != $last_lock
printf "[lock] lock=%d\n", $eax
set $last_lock = $eax
end
continue
end

continue
