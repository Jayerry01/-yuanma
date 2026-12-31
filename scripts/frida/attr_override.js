// A: attr5 强制循环 100→120→90→150（每档 8 秒）—— 跑动体验速度变化
// 原理: 0x4bb800 onLeave 把 cmd==0x1a 的返回值替换成当前档位（仅玩家 charId==1）
const seq = [100, 120, 90, 150];
const names = { 100: '林系 100%', 120: '风系 120%', 90: '火/山系 90%', 150: '猫足 150%' };
let cur = null, tSwitch = 0, idx = 0;

function rd32(p) { try { return p.readS32(); } catch (e) { return null; } }

Interceptor.attach(ptr('0x4bb800'), {
    onEnter(args) {
        this.hit = (args[0].toInt32() === 0x1a);
        if (this.hit) {
            const chr = this.context.ecx;
            this.player = (rd32(chr.add(0x254)) === 1);   // 只对玩家生效
            const now = Date.now();
            if (this.player && now - tSwitch > 8000) {    // 每 8 秒换档
                tSwitch = now;
                cur = seq[idx++ % seq.length];
                console.log('[override] attr5 -> ' + cur + ' (' + names[cur] + ')  地面v_max=' + (cur * 1.8).toFixed(0));
            }
        }
    },
    onLeave(ret) {
        if (this.hit && this.player && cur !== null) {
            ret.replace(ptr(cur));
        }
    }
});
console.log('[*] attr override ready — 跑动感受: 慢(120档前的100) → 快 → 慢 → 最快, 共 32 秒');
