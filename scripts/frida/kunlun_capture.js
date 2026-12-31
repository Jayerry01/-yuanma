'use strict';

// 乾坤刀三形态（持刀 / 持枪 / 拔刀）实时真值采集脚本
// 目标：实证 Meteor.exe 9.07 中：
//   1) 0x568f80: cmodel\W9_*r/l/a/b.gmb 加载地址 → 文件名映射
//   2) 0x4dc830(form, meshPtr): 形态 1 (+0x824) / 形态 2 (+0x828) 各自绑定的是 W9_*a 还是 W9_*b
//   3) 0x4dc750(form): 切换视觉挂点（0=d_wpnR+d_wpnL；1=d_wpnL<-+0x824, d_wpnR<-NULL；2=d_wpnL<-+0x828, d_wpnR<-NULL）
//   4) 0x4dc720(stance): 写入 +0x8b4 姿态号（0/1/2）
//   5) 0x4cc130: 仅当 weapon/pose/stance/form/挂点变化时输出一条精简事件，零帧率负担

const meshNames = new Map(); // ptrStr -> path (e.g. "cmodel\\W9_0a.gmb")
const lastByCtrl = new Map();
let frameNo = 0;

function nowSec() { return +(Date.now() / 1000).toFixed(3); }
function rd32(p) { try { return p && !p.isNull() ? p.readS32() : null; } catch (e) { return null; } }
function rdf(p)  { try { return p && !p.isNull() ? +p.readFloat().toFixed(2) : null; } catch (e) { return null; } }
function rdp(p)  {
    try {
        if (!p || p.isNull()) return null;
        const v = p.readPointer();
        return v.isNull() ? null : v;
    } catch (e) { return null; }
}
function rstr(p) { try { return p && !p.isNull() ? p.readCString() : null; } catch (e) { return null; } }
function meshTag(p) {
    if (!p || p.isNull()) return null;
    const k = p.toString();
    return meshNames.get(k) || k;
}

// 1) GModel::Load(path, flag) @ 0x568f80 — 记录每个武器模型指针对应的真实文件名
Interceptor.attach(ptr('0x568f80'), {
    onEnter(args) {
        this.obj = this.context.ecx;
        this.path = rstr(args[0]);
    },
    onLeave(ret) {
        if (!this.path || !this.obj || this.obj.isNull()) return;
        const lower = this.path.toLowerCase();
        if (lower.indexOf('cmodel') >= 0 || lower.indexOf('w9_') >= 0 || lower.indexOf('w8_') >= 0 || lower.indexOf('w10_') >= 0) {
            const k = this.obj.toString();
            meshNames.set(k, this.path);
            send({
                ev: 'load_model',
                t: nowSec(),
                frame: frameNo,
                obj: k,
                path: this.path,
                ok: ret.toInt32() !== 0
            });
        }
    }
});

// 2) 姿态状态写入 0x4dc720(int stance) -> this+0x8b4
Interceptor.attach(ptr('0x4dc720'), {
    onEnter(args) {
        this.self = this.context.ecx;
        this.prev = rd32(this.self.add(0x8b4));
        this.next = args[0].toInt32();
    },
    onLeave(ret) {
        if (ret.toInt32() === 0 && this.prev === this.next) return;
        send({
            ev: 'set_stance_4dc720',
            t: nowSec(),
            frame: frameNo,
            self: this.self.toString(),
            prev: this.prev,
            next: this.next,
            changed: ret.toInt32() !== 0,
            pose_id: rd32(this.self.add(0x5e0)),
            anim_frame: rdf(this.self.add(0xf8)),
            ret_addr: this.returnAddress.toString()
        });
    }
});

// 3) 注册并切形态模型 0x4dc830(int form, void* meshPtr)
Interceptor.attach(ptr('0x4dc830'), {
    onEnter(args) {
        const self = this.context.ecx;
        const form = args[0].toInt32();
        const mesh = args[1];
        send({
            ev: 'register_form_4dc830',
            t: nowSec(),
            frame: frameNo,
            self: self.toString(),
            form: form,
            mesh: meshTag(mesh),
            mesh_ptr: mesh.toString(),
            stance_8b4: rd32(self.add(0x8b4)),
            pose_id: rd32(self.add(0x5e0)),
            anim_frame: rdf(self.add(0xf8)),
            ret_addr: this.returnAddress.toString()
        });
    }
});

// 4) 切换武器左右手挂点视觉 0x4dc750(int form)
Interceptor.attach(ptr('0x4dc750'), {
    onEnter(args) {
        this.self = this.context.ecx;
        this.form = args[0].toInt32();
    },
    onLeave(ret) {
        const s = this.self;
        const mR = rdp(s.add(0x820));
        const mL = rdp(s.add(0x81c));
        const mA = rdp(s.add(0x824));
        const mB = rdp(s.add(0x828));
        send({
            ev: 'switch_form_4dc750',
            t: nowSec(),
            frame: frameNo,
            self: s.toString(),
            form: this.form,
            ok: ret.toInt32() !== 0,
            stance_8b4: rd32(s.add(0x8b4)),
            pose_id: rd32(s.add(0x5e0)),
            anim_frame: rdf(s.add(0xf8)),
            slot_R_820: meshTag(mR),
            slot_L_81c: meshTag(mL),
            slot_1_824: meshTag(mA),
            slot_2_828: meshTag(mB),
            ret_addr: this.returnAddress.toString()
        });
    }
});

// 5) 主更新 0x4cc130 — 仅在 weapon/pose/stance/move_state/槽位指针变化时记录快照
Interceptor.attach(ptr('0x4cc130'), {
    onEnter() {
        const ctrl = this.context.ecx;
        if (!ctrl || ctrl.isNull()) return;
        frameNo++;
        const model = rdp(ctrl.add(0x10));
        if (!model) return;
        const charBase = model.sub(0x65c);
        const wObj = rdp(ctrl.add(0x348));
        const weaponId = wObj ? rd32(wObj.add(0x14)) : null;

        // 读取 charBase 与 model 两侧可能的姿态/形态偏移，现场验证 ecx 属于哪一侧
        const poseId = rd32(charBase.add(0x5e0));
        const animFrame = rdf(charBase.add(0xf8));
        const moveState = rd32(ctrl.add(0xdc));
        const stanceChar = rd32(charBase.add(0x8b4));
        const stanceModel = rd32(model.add(0x8b4));

        // 仅聚焦持乾坤刀(weaponId===9)或切换武器瞬间
        const key = ctrl.toString();
        const prev = lastByCtrl.get(key);
        const sig = `${weaponId}|${poseId}|${moveState}|${stanceChar}|${stanceModel}`;
        if (prev === sig) return;
        lastByCtrl.set(key, sig);

        if (weaponId === 9 || (prev && prev.startsWith('9|'))) {
            send({
                ev: 'tick_change',
                t: nowSec(),
                frame: frameNo,
                ctrl: key.slice(-6),
                char_base: charBase.toString(),
                model: model.toString(),
                weapon_id: weaponId,
                move_state: moveState,
                pose_id: poseId,
                anim_frame: animFrame,
                stance_char_8b4: stanceChar,
                stance_model_8b4: stanceModel,
                char_820: meshTag(rdp(charBase.add(0x820))),
                char_81c: meshTag(rdp(charBase.add(0x81c))),
                char_824: meshTag(rdp(charBase.add(0x824))),
                char_828: meshTag(rdp(charBase.add(0x828)))
            });
        }
    }
});

console.log('[*] kunlun_capture.js hooks ready (0x568f80 / 0x4dc720 / 0x4dc830 / 0x4dc750 / 0x4cc130)');
