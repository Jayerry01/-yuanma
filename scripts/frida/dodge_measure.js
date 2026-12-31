// B 动态交叉验证: 闪避位移实测 v3
// v2 的 3 个 bug 已修:
//  1) 0x1a 查询在 MoveState==6 期间从不触发(走 0x4cde90→0x4ce850 根运动) →
//     改挂主更新 0x4cc130, 每帧必触发
//  2) 速度偏移: 0x4cc130 写 model+0x82c/830/834, model=char-0x65c;
//     相对 ctrl 是 +0x8c/90/94 (字节偏移)
//  3) 0x4cc572 是 fstp dword — IEEE-754 float, 用 readFloat 而非 readS32
// 用法: frida -p <pid> -l dodge_measure.js

function rd32(p) { try { return p.readS32(); } catch (e) { return null; } }
function rdf(p) { try { return p.readFloat(); } catch (e) { return null; } }
function t() { return (Date.now() / 1000).toFixed(2); }

const lastT = new Map();     // ctrl -> 上次帧时间
const acc = new Map();       // ctrl -> { f, x, y, z, t0, wid }

Interceptor.attach(ptr('0x4cc130'), {
    onEnter() {
        this.ctrl = this.context.ecx;
    },
    onLeave() {
        const ctrl = this.ctrl;
        if (!ctrl || ctrl.isNull()) return;
        const key = ctrl.toString();
        const now = Date.now();
        const dt = lastT.has(key) ? (now - lastT.get(key)) / 1000 : 0;
        lastT.set(key, now);
        if (dt <= 0 || dt > 0.2) return;

        const st = rd32(ctrl.add(0xdc));
        const wObj = rd32(ctrl.add(0x348));
        const wid = (wObj && wObj > 0x1000) ? rd32(ptr(wObj).add(0x14)) : -1;

        if (st === 6) {
            let a = acc.get(key);
            if (!a) {
                a = { f: 0, x: 0, y: 0, z: 0, t0: now, wid: wid };
                acc.set(key, a);
                console.log('[dodge] start  t=' + t() + '  weapon_id=' + wid);
            }
            const vx = rdf(ctrl.add(0x8c));
            const vy = rdf(ctrl.add(0x90));
            const vz = rdf(ctrl.add(0x94));
            if (vx !== null) { a.f++; a.x += vx * dt; a.y += vy * dt; a.z += vz * dt; }
        } else {
            const a = acc.get(key);
            if (a) {
                const horiz = Math.sqrt(a.x * a.x + a.y * a.y);
                console.log('[dodge] END    frames=' + a.f +
                            '  dur=' + ((now - a.t0) / 1000).toFixed(2) + 's' +
                            '  dx=' + a.x.toFixed(1) + ' dy=' + a.y.toFixed(1) + ' dz=' + a.z.toFixed(1) +
                            '  |水平|=' + horiz.toFixed(1) +
                            '  weapon_id=' + a.wid);
                acc.delete(key);
            }
        }
    }
});
console.log('[*] dodge meter v3 ready — 双击方向闪避 / 防御+方向翻滚, 与 §6.1 BANIM 静态表交叉验算');
