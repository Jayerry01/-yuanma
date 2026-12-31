// 武器池内存 dump + 换武器时打印武器对象头 0x60 字节
// 目的: 找出各武器对象的差异字段(速度/id/pose 表指针)

function rd32(p) { try { return p.readS32(); } catch (e) { return null; } }
function t() { return (Date.now() / 1000).toFixed(1); }

// 启动即 dump 武器池区间 (0x666300-0x666700, 覆盖已见 4 个对象)
setTimeout(function () {
    console.log('===== WEAPON POOL DUMP 0x666300..0x666700 =====');
    console.log(hexdump(ptr('0x666300'), { length: 0x400, header: true, ansi: false }));
    console.log('===== END POOL DUMP =====');
}, 800);

// 换武器时: 打印新武器对象头 (含 vtable 指针, 用于识别武器类)
const lastWeaponByCtrl = new Map();
Interceptor.attach(ptr('0x4cdd10'), {
    onEnter() {
        this.ctrl = this.context.ecx;
        const w = rd32(this.ctrl.add(0x348));
        if (w !== null && w !== 0) {
            const key = this.ctrl.toString();
            if (lastWeaponByCtrl.get(key) !== w) {
                lastWeaponByCtrl.set(key, w);
                console.log('[switch] ' + t() + '  weapon=' + ptr(w).toString());
                try {
                    console.log(hexdump(ptr(w), { length: 0x60, header: false, ansi: false }));
                } catch (e) {
                    console.log('[switch] hexdump failed: ' + e);
                }
            }
        }
    }
});

// attr5 监听保留 (再次确认是否恒定)
const lastSpeedByChar = new Map();
Interceptor.attach(ptr('0x4bb800'), {
    onEnter(args) { this.hit = (args[0].toInt32() === 0x1a); if (this.hit) this.chr = this.context.ecx; },
    onLeave(ret) {
        if (!this.hit) return;
        const v = ret.toInt32();
        const key = this.chr.toString();
        if (lastSpeedByChar.get(key) !== v) {
            lastSpeedByChar.set(key, v);
            console.log('[speed]  ' + t() + '  char=' + key.slice(-6) + ' attr5=' + v);
        }
    }
});

console.log('[*] weapon-dump hooks ready');
