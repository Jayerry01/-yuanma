// Phase 2 v3: 单帧完整状态 JSONL 录制器（Golden Trace）
// v3 修复（对照核查 4 bug）:
//  1) 0x5499a0 的 dt 是函数内部写入 *out —— onEnter 只存指针, onLeave 再读
//     （v2 在 onEnter 读永远得到 0.0）
//  2) model->vt+4 一帧内被调 3~4 次（004cb5f0 输入采样 / 004cc130 L68 / 0x4cd3b0|0x4cd200 /
//     004cc130 L191）—— 用 this.returnAddress ∈ [0x4cc130, 0x4cc5c6) 只认主更新本体直调,
//     并按 args[1] 是否为 NULL 精确区分 L68(pos_before+rot) 与 L191(pos_after);
//     临时字段放 this, 不污染 JSONL
//  3) rdp() 返回的 NativePointer(0x0) 在 JS 中为 truthy —— 对返回值再判 isNull
//  4) input_fwd/side 同时记录 before(onEnter, 上帧残留) 与 after(onLeave, 本帧采样后),
//     与 pos_before→pos_after 严格对齐
//
// 10 秒烟雾测试标准: dt∈[0.015,0.033] 无 null;
//   (pos_after-pos_before)/dt 与 vel_obs 三轴误差 <1e-2; pose/rot 随动作变化

'use strict';
let frameNo = 0;
let inMainTick = false;
let dtCaptured = false;
let frameDt = 0.0;
let curCtrl = null;
let curModel = null;
let modelVt4Hooked = false;

const TICK_START = ptr('0x4cc130');
const TICK_END   = ptr('0x4cc5c6');   // L191 调用点之后的第一个地址（核查报告给出）

function rd32(p) { try { return p.readS32(); } catch (e) { return null; } }
function rdf(p)  { try { return p.readFloat(); } catch (e) { return null; } }
function rdp(p)  {
    try {
        if (!p || p.isNull()) return null;
        const v = p.readPointer();
        return v.isNull() ? null : v;   // 修复: NativePointer(0x0) 在 JS 中为 truthy
    } catch (e) { return null; }
}
function rf3(p)  { try { return [p.readFloat(), p.add(4).readFloat(), p.add(8).readFloat()]; } catch (e) { return null; } }
function rquat(p){ try { return [p.readFloat(), p.add(4).readFloat(), p.add(8).readFloat(), p.add(12).readFloat()]; } catch (e) { return null; } }

// ---- (1) 引擎 QPC dt: FUN_005499a0(out) —— out 是出参, onLeave 才读 ----
Interceptor.attach(ptr('0x5499a0'), {
    onEnter(args) {
        if (!inMainTick || dtCaptured) { this.out = null; return; }
        this.out = args[0];               // 只存指针; dt 由函数内部写入
    },
    onLeave() {
        if (!this.out) return;
        try {
            frameDt = this.out.readDouble();
            dtCaptured = true;
        } catch (e) { }
    }
});

// ---- (2) model->vt+4 被动 hook: returnAddress 过滤 + args[1] 区分前后 ----
function hookModelVt4(model) {
    if (modelVt4Hooked || !model) return;
    const vt = rdp(model);
    const target = vt ? rdp(vt.add(4)) : null;
    if (!target) return;
    modelVt4Hooked = true;
    Interceptor.attach(target, {
        onEnter(args) {
            this.rec = null;
            this.posPtr = null;
            this.rotPtr = null;
            this.isBefore = false;
            if (!inMainTick || !curModel || !this.context.ecx.equals(curModel)) return;
            const ret = this.returnAddress;
            if (ret.compare(TICK_START) < 0 || ret.compare(TICK_END) >= 0) return;  // 只认主更新本体直调
            const rec = recs.get(curCtrl.toString());
            if (!rec) return;
            this.rec = rec;
            this.posPtr = args[0];
            this.rotPtr = args[1];
            this.isBefore = !args[1].isNull();   // L68(outPos,outRot,?)=true; L191(outPos,0,0)=false
        },
        onLeave() {
            if (!this.rec) return;
            const pos = rf3(this.posPtr);
            if (this.isBefore) {
                this.rec.pos_before = pos;
                this.rec.rot_raw = (this.rotPtr && !this.rotPtr.isNull()) ? rquat(this.rotPtr) : null;
            } else {
                this.rec.pos_after = pos;
            }
        }
    });
    console.log('[*] model vt+4 passive hook @ ' + target);
}

// ---- (3) 主更新 0x4cc130 ----
const recs = new Map();   // ctrl -> 本帧记录

Interceptor.attach(ptr('0x4cc130'), {
    onEnter() {
        const ctrl = this.context.ecx;
        if (ctrl.isNull()) return;
        inMainTick = true;
        dtCaptured = false;
        curCtrl = ctrl;
        frameNo++;
        const key = ctrl.toString();
        const model = rdp(ctrl.add(0x10));           // model = char+0x65c
        curModel = model;
        if (model) hookModelVt4(model);

        const charBase = model ? model.sub(0x65c) : null;
        const wObj = rdp(ctrl.add(0x348));

        const rec = {
            frame: frameNo,
            ctrl: key.slice(-6),
            dt: null,
            char_id: charBase ? rd32(charBase.add(0x254)) : null,
            weapon_id: wObj ? rd32(wObj.add(0x14)) : null,
            move_state_before: rd32(ctrl.add(0xdc)),
            vel_int_before: rf3(ctrl.add(0x390)),
            input_before: [rd32(ctrl.add(0x60)), rd32(ctrl.add(0x64))],   // 本帧采样前的残留(=上帧)
            model: model ? model.toString() : null
        };
        recs.set(key, rec);
    },
    onLeave() {
        if (!inMainTick) return;
        inMainTick = false;
        const key = curCtrl ? curCtrl.toString() : null;
        const rec = key ? recs.get(key) : null;
        if (!rec) { dtCaptured = false; curCtrl = null; curModel = null; return; }
        const ctrl = curCtrl;

        const model = curModel;
        const charBase = model ? model.sub(0x65c) : null;
        // 9.07 实测动画状态在 charBase(=model-0x65c) 上:
        //   +0x5e0 PoseID +0x638 动作记录指针 +0x640 播放状态
        //   +0xf8 帧号(f32) +0x108 步进(f32) +0x604 已播时间(f32)
        rec.dt = dtCaptured ? frameDt : null;
        rec.move_state = rd32(ctrl.add(0xdc));
        rec.on_ground = rd32(ctrl.add(0x360));
        rec.standable = rd32(ctrl.add(0x35c));
        rec.vel_int_after = rf3(ctrl.add(0x390));
        rec.vel_obs = rf3(ctrl.add(0x8c));
        rec.wall_normal = rf3(ctrl.add(0x39c));
        rec.coll_flags = rd32(ctrl.add(0x3c8));
        rec.input_after = [rd32(ctrl.add(0x60)), rd32(ctrl.add(0x64))];  // 本帧采样后
        rec.anim_probe = {                                   // 原始字段
            c_5dc: charBase ? rd32(charBase.add(0x5dc)) : null,
            c_5e0: charBase ? rd32(charBase.add(0x5e0)) : null,
            c_640: charBase ? rd32(charBase.add(0x640)) : null,
            f_f8:  charBase ? rdf(charBase.add(0xf8)) : null,
            f_108: charBase ? rdf(charBase.add(0x108)) : null,
            f_604: charBase ? rdf(charBase.add(0x604)) : null,
            c_638: charBase ? rd32(charBase.add(0x638)) : null
        };
        rec.anim = {
            pose_id: charBase ? rd32(charBase.add(0x5e0)) : null,
            pose_record: charBase ? rd32(charBase.add(0x638)) : null,
            play_state: charBase ? rd32(charBase.add(0x640)) : null,
            frame: charBase ? rdf(charBase.add(0xf8)) : null,
            step: charBase ? rdf(charBase.add(0x108)) : null,
            elapsed: charBase ? rdf(charBase.add(0x604)) : null
        };
        if (rec.pos_after === undefined) rec.pos_after = null;
        if (rec.pos_before === undefined) rec.pos_before = null;
        if (rec.rot_raw === undefined) rec.rot_raw = null;

        send(rec);
        recs.delete(key);
        dtCaptured = false;
        curCtrl = null;
        curModel = null;
    }
});

console.log('[*] golden trace v3 ready — send(rec) → trace.jsonl');
