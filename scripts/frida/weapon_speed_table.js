// 流星蝴蝶剑 9.07 — 全武器 5 号移速属性 + 操作锁窗口抓取 (v2)
// 用法: frida -p <Meteor.exe 的 pid> -l weapon_speed_table.js
//
// v2 修正:
//  1) 速度改挂 0x4bb800(事件总线入口) onEnter 过滤 cmd==0x1a + onLeave 读 retval
//     —— 0x4bbf6b 是函数尾段(ret 0xc), 指令级中间 hook 不可靠
//  2) 操作锁 0x4cdd10: onEnter 暂存 this.ctrl(ECX 会被 4cdd13 的
//     mov 0x348(%eax),%ecx 覆盖, 且 caller-saved), onLeave 只用暂存值
//  3) 全部按对象地址分桶缓存 — 图里有 NPC 也不会交替刷屏
//  4) 若注入 Wine32 失败 → 见 dyn/gdb_speed_watch.gdb 备选

function rd32(p) { try { return p.readS32(); } catch (e) { return null; } }
function t() { return (Date.now() / 1000).toFixed(3); }

// ---------- 1) 5 号属性: 事件总线 0x4bb800 入口 ----------
// thiscall: ECX=char 对象, args[0]=命令码。case 0x1a 返回 attr5。
const lastSpeedByChar = new Map();   // key: char ptr -> last attr5
let pending = {};                    // thread-depth 简化: 一次性标记

Interceptor.attach(ptr('0x4bb800'), {
    onEnter(args) {
        this.hit = (args[0].toInt32() === 0x1a);
        if (this.hit) {
            this.chr = this.context.ecx;
            this.charId = rd32(this.chr.add(0x254));   // 角色 id (+0x95*4)
        }
    },
    onLeave(ret) {
        if (!this.hit) return;
        const v = ret.toInt32();
        const key = this.chr.toString();
        if (lastSpeedByChar.get(key) !== v) {
            lastSpeedByChar.set(key, v);
            const who = this.charId !== null ? ('id=' + this.charId) : key;
            console.log('[speed]  ' + t() + '  char(' + who + ')  attr5=' + v +
                        '  factor=' + (v * 0.01).toFixed(2) +
                        '  地面v_max=' + (v * 1.8).toFixed(0) +
                        ' accel=' + (v * 10).toFixed(0));
        }
    }
});

// ---------- 2) 操作锁 0x4cdd10: 武器 vt+0x3c ----------
const lastLockByCtrl = new Map();    // key: ctrl ptr -> last retval
const lastWeaponByCtrl = new Map();  // key: ctrl ptr -> weapon obj

Interceptor.attach(ptr('0x4cdd10'), {
    onEnter() {
        this.ctrl = this.context.ecx;              // ← 暂存! onLeave 里 ECX 已被覆盖
        const w = rd32(this.ctrl.add(0x348));
        if (w !== null && w !== 0) {
            const key = this.ctrl.toString();
            if (lastWeaponByCtrl.get(key) !== w) {
                lastWeaponByCtrl.set(key, w);
                console.log('[weapon] ' + t() + '  ctrl=' + key +
                            '  weapon_obj=' + ptr(w).toString() + '  ←—— 切武器');
            }
        }
    },
    onLeave(ret) {
        const v = ret.toInt32();
        const key = this.ctrl.toString();
        if (lastLockByCtrl.get(key) !== v) {
            lastLockByCtrl.set(key, v);
            console.log('[lock]   ' + t() + '  ctrl=' + key +
                        '  lock=' + v + (v === 0 ? ' (解锁: 可跳/可闪)' : ' (锁死: 出招中)') +
                        '  moveState=' + rd32(this.ctrl.add(0xdc)));
        }
    }
});

console.log('[*] hooks ready — 进游戏切武器/出招, 值变化时自动记录 (NPC 与玩家分桶, 不互刷)');
