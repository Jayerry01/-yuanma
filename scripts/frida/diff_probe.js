// diff_probe.js — 静止/走动内存差分: 定位 PoseID 等动画状态字段的真实偏移
// 策略: 每个角色 idleStreak>90帧(≈1.7s) 时拍快照(过期自动重拍);
//       之后检测到走动(speed>20) 且距快照>25 帧 → 差分 char+0x0..0x900,
//       报告变化区间 + 重点候选字段(0x5dc/0x5e0/0x640/0xf8/0x108/0x604)的前后值。
// 多次报告(冷却 3s), 最多 8 次。

function rdp(p){ try { if(!p||p.isNull()) return null; const v=p.readPointer(); return v.isNull()?null:v; } catch(e){ return null; } }
function rdf(p){ try { return p.readFloat(); } catch(e){ return null; } }
function rd32(p){ try { return p.readS32(); } catch(e){ return null; } }

const lastT = new Map();
const snap = new Map();      // char -> Uint8Array
const snapFrame = new Map();
const idleStreak = new Map();
const lastReport = new Map();
let reports = 0;
let probeFrames = 0;

function probe(ch, snapBuf, curBuf, tag) {
    const diffs = [];
    for (let off = 0; off < 0x900; off += 4) {
        let ch4 = false;
        for (let b = 0; b < 4; b++) if (snapBuf[off + b] !== curBuf[off + b]) { ch4 = true; break; }
        if (ch4) diffs.push(off);
    }
    const ranges = [];
    let s = -1, p = -2;
    for (const d of diffs) {
        if (d === p + 4) p = d;
        else { if (s >= 0) ranges.push([s, p]); s = d; p = d; }
    }
    if (s >= 0) ranges.push([s, p]);
    console.log('[diff@' + tag + '] 变化dword: ' + diffs.length + ' 区间: ' + ranges.length);
    const vi = (buf, off) => new DataView(buf.buffer, buf.byteOffset + off).getInt32(0, true);
    const vf = (buf, off) => new DataView(buf.buffer, buf.byteOffset + off).getFloat32(0, true);
    for (const r of ranges.slice(0, 24)) {
        console.log('  +0x' + r[0].toString(16) + '..0x' + r[1].toString(16) +
                    '  idle_i=' + vi(snapBuf, r[0]) + ' now_i=' + vi(curBuf, r[0]) +
                    ' now_f=' + vf(curBuf, r[0]).toFixed(3));
    }
    // 重点候选字段前后值
    for (const off of [0x5dc, 0x5e0, 0x640, 0x638]) {
        if (snapBuf[off] !== curBuf[off] || snapBuf[off+1] !== curBuf[off+1] ||
            snapBuf[off+2] !== curBuf[off+2] || snapBuf[off+3] !== curBuf[off+3]) {
            console.log('  ★ 候选 +0x' + off.toString(16) + ': idle=' + vi(snapBuf, off) + ' → walk=' + vi(curBuf, off));
        }
    }
    for (const off of [0xf8, 0x108, 0x604]) {
        const a = vf(snapBuf, off), b = vf(curBuf, off);
        if (Math.abs(a - b) > 0.001) {
            console.log('  ★ 候选(f32) +0x' + off.toString(16) + ': idle=' + a.toFixed(3) + ' → walk=' + b.toFixed(3));
        }
    }
}

Interceptor.attach(ptr('0x4cc130'), {
    onEnter() {
        if (reports >= 8) return;
        probeFrames++;
        const ctrl = this.context.ecx;
        const ch = rdp(ctrl.add(0x10));
        if (!ch) return;
        const key = ch.toString();
        const now = Date.now();
        const dt = lastT.has(key) ? (now - lastT.get(key)) / 1000 : 0;
        lastT.set(key, now);
        if (dt <= 0 || dt > 0.25) return;

        const a = rdf(ctrl.add(0x8c)) || 0, b = rdf(ctrl.add(0x90)) || 0;
        const speed = Math.sqrt(a * a + b * b);
        const streak = (idleStreak.get(key) || 0);
        if (speed < 1.0) {
            idleStreak.set(key, streak + 1);
            if (streak + 1 > 90) {
                const old = snap.get(key);
                if (!old || probeFrames - (snapFrame.get(key) || 0) > 1500) {
                    snap.set(key, new Uint8Array(ch.readByteArray(0x900)));
                    snapFrame.set(key, probeFrames);
                    console.log('[snap] ' + key.slice(-4) + ' 静止快照');
                }
            }
        } else {
            idleStreak.set(key, 0);
            const sBuf = snap.get(key);
            if (sBuf && speed > 20) {
                const lr = lastReport.get(key) || 0;
                if (now - lr > 3000) {
                    lastReport.set(key, now);
                    reports++;
                    probe(ch, sBuf, new Uint8Array(ch.readByteArray(0x900)), key.slice(-4) + '#' + reports);
                }
            }
        }
    }
});

console.log('[*] diff probe v2 ready (多报告, 冷却3s, 上限8次)');
