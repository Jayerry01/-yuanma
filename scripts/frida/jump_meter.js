// C v2: 跳跃测高 — 无 id 过滤（记录所有角色的状态变化+起跳）
// K = dt 倍率（模拟"更粗步长"）: 积分用 sim_dt = real_dt × K
// 理论 apex: 小跳 45.1 / 大跳 79.7
const K = 1;

function rd32(p) { try { return p.readS32(); } catch (e) { return null; } }
function rdf(p) { try { return p.readFloat(); } catch (e) { return null; } }
function t() { return (Date.now() / 1000).toFixed(1); }

const lastT = new Map();
const jump = new Map();
const lastState = new Map();
let fcount = 0, fReport = Date.now();

Interceptor.attach(ptr('0x4cc130'), {
    onEnter() { this.ctrl = this.context.ecx; },
    onLeave() {
        const ctrl = this.ctrl;
        if (!ctrl || ctrl.isNull()) return;
        const key = ctrl.toString();
        const now = Date.now();
        const realDt = lastT.has(key) ? (now - lastT.get(key)) / 1000 : 0;
        lastT.set(key, now);
        if (realDt <= 0 || realDt > 0.25) return;
        const simDt = realDt * K;

        fcount++;
        if (now - fReport >= 5000) {
            console.log('[fps] 逻辑帧率 ≈ ' + (fcount * 1000 / (now - fReport)).toFixed(0) +
                        (K !== 1 ? '  (dt×' + K + ' 慢动作模式)' : ''));
            fcount = 0; fReport = now;
        }

        const st = rd32(ctrl.add(0xdc));
        const vz = rdf(ctrl.add(0x94));
        if (st === null || vz === null) return;

        // 武器 id 提前声明（v2 曾把 const wid 放进状态块, 起跳帧块外引用抛异常,
        // 吞掉首帧积分 → 大跳测出 67 而非 73.5）
        const wObj = rd32(ctrl.add(0x348));
        const wid = (wObj && wObj > 0x1000) ? rd32(ptr(wObj).add(0x14)) : -1;

        // 状态变化日志（所有角色，用于识别玩家）
        if (lastState.get(key) !== st) {
            lastState.set(key, st);
            console.log('[state] ' + t() + ' ctrl=' + key.slice(-4) + ' weapon_id=' + wid +
                        ' MoveState ' + '=> ' + st);
        }

        if (st === 0 && vz > 0) {
            let j = jump.get(key);
            if (!j) {
                j = { h: 0, f: 0, apex: false, vz0: vz };
                jump.set(key, j);
                console.log('[jump] 起跳  t=' + t() + '  vz0=' + vz.toFixed(0) +
                            ' (' + (Math.abs(vz - 282) < 5 ? '小跳' : (Math.abs(vz - 375) < 5 ? '大跳' : '其他')) +
                            ')  weapon_id=' + wid);
            }
            j.h += vz * simDt;
            j.f++;
        } else if (st === 0 && vz <= 0) {
            const j = jump.get(key);
            if (j && !j.apex && j.h > 1) {
                console.log('[jump] ★ 到顶  高度=' + j.h.toFixed(1) + ' units  上升帧=' + j.f +
                            '  (K=' + K + '  理论: 小跳≈45.1 / 大跳≈79.7)');
                j.apex = true;
            }
        } else if (st === 1) {
            jump.delete(key);
        }
    }
});
console.log('[*] jump meter v2 ready (K=' + K + ')');
